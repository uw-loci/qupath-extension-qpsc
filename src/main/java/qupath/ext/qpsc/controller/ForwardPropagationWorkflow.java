package qupath.ext.qpsc.controller;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.alignment.PropagationGroupItem;
import qupath.ext.qpsc.ui.alignment.PropagationManagerDialog;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.lib.common.GeneralTools;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjectTools;
import qupath.lib.objects.classes.PathClass;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.roi.interfaces.ROI;

/**
 * Bidirectional propagation manager for transferring annotations and detections
 * between base images and their sub-images.
 *
 * <p>Forward: base image objects -> sub-images (using alignment + offset + pixel size)
 * <p>Back: sub-image objects -> base image (using inverse transform)
 *
 * <p>Both directions use the same alignment transform; forward applies it directly,
 * back applies its inverse.
 */
public class ForwardPropagationWorkflow {

    private static final Logger logger = LoggerFactory.getLogger(ForwardPropagationWorkflow.class);

    /** Direction of propagation. */
    public enum Direction {
        FORWARD,
        BACK
    }

    /**
     * Thrown when back-propagation cannot determine the camera FOV for a
     * sub-acquisition because the scope that captured it has no config file
     * accessible to this QuPath instance. The dialog uses {@link #subName} /
     * {@link #sourceScope} / {@link #expectedConfigFilename} to surface a
     * user-actionable warning naming the file the user needs to add.
     */
    public static class MissingSourceConfigException extends Exception {
        public final String subName;
        public final String sourceScope;
        public final String expectedConfigFilename;

        public MissingSourceConfigException(String subName, String sourceScope, String expectedConfigFilename) {
            super("No config file for source scope '" + sourceScope
                    + "' (expected '" + expectedConfigFilename + "') -- cannot resolve FOV for '"
                    + subName + "'.");
            this.subName = subName;
            this.sourceScope = sourceScope;
            this.expectedConfigFilename = expectedConfigFilename;
        }
    }

    /**
     * Show the propagation manager dialog with Forward as default direction.
     */
    public static void run(QuPathGUI qupath) {
        PropagationManagerDialog.show(qupath, Direction.FORWARD);
    }

    /**
     * Show the propagation manager dialog with Back as default direction.
     */
    public static void runBack(QuPathGUI qupath) {
        PropagationManagerDialog.show(qupath, Direction.BACK);
    }

    /**
     * Build the per-base-image groups consumed by the Propagation Manager.
     *
     * <p>Each {@link PropagationGroupItem} bundles all base-like siblings
     * (unflipped + flipped duplicates) and all sub-acquisitions sharing a
     * single {@code base_image} metadata value. Groups with no sub-acquisitions
     * are omitted -- there is nothing to propagate to or from.
     *
     * @param project the QuPath project; null returns empty
     * @return ordered list of groups in project iteration order; never null
     */
    public static List<PropagationGroupItem> buildGroups(Project<BufferedImage> project) {
        if (project == null) return new ArrayList<>();

        Map<String, List<ProjectImageEntry<BufferedImage>>> baseVariants = new LinkedHashMap<>();
        Map<String, List<ProjectImageEntry<BufferedImage>>> subs = new LinkedHashMap<>();

        for (ProjectImageEntry<BufferedImage> entry : project.getImageList()) {
            String imageName = entry.getImageName();
            if (imageName == null) continue;
            String entryStripped = GeneralTools.stripExtension(imageName);
            String rawBase = ImageMetadataManager.getBaseImage(entry);
            String baseName = (rawBase != null && !rawBase.isEmpty()) ? rawBase : entryStripped;

            boolean isBaseVariant = entryStripped.equals(baseName)
                    || imageName.startsWith(baseName + ".")
                    || (imageName.startsWith(baseName) && ImageMetadataManager.isCameraView(entry));
            if (isBaseVariant) {
                baseVariants.computeIfAbsent(baseName, k -> new ArrayList<>()).add(entry);
            } else {
                subs.computeIfAbsent(baseName, k -> new ArrayList<>()).add(entry);
            }
        }

        List<PropagationGroupItem> result = new ArrayList<>();
        for (Map.Entry<String, List<ProjectImageEntry<BufferedImage>>> e : subs.entrySet()) {
            String baseName = e.getKey();
            List<ProjectImageEntry<BufferedImage>> subList = e.getValue();
            List<ProjectImageEntry<BufferedImage>> siblings = baseVariants.getOrDefault(baseName, new ArrayList<>());
            // Three-tier check (mirrors Show Acquisitions / detectSlideSpecificAlignment):
            //   1. Macro-frame JSON via loadSlideAlignment (hand-saved alignment).
            //   2. Sub-frame derived JSON via loadDerivedAlignment (auto-registered
            //      from a bounded acquisition's stitched output).
            //   3. STAGE_BOUNDS_* stamped on any variant entry (the self-contained
            //      record that survives directory restructures).
            // Without tiers 2 and 3, a stitched base whose alignment lives in
            // alignmentFiles/derived/ or only as entry metadata is wrongly reported
            // as ineligible for propagation, even though Stage Map navigation works.
            boolean alignmentFound = false;
            try {
                if (AffineTransformManager.loadSlideAlignment(project, baseName) != null) {
                    alignmentFound = true;
                }
                if (!alignmentFound && AffineTransformManager.loadDerivedAlignment(project, baseName) != null) {
                    alignmentFound = true;
                }
                if (!alignmentFound) {
                    for (ProjectImageEntry<BufferedImage> variant : siblings) {
                        if (ImageMetadataManager.getBoundingBoxStageBounds(variant) != null) {
                            alignmentFound = true;
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
                alignmentFound = false;
            }
            // A recorded source rectangle places a sub-image without any alignment.
            if (!alignmentFound) {
                for (ProjectImageEntry<BufferedImage> sub : subList) {
                    if (ImageMetadataManager.getSourceRoiPx(sub) != null) {
                        alignmentFound = true;
                        break;
                    }
                }
            }
            result.add(new PropagationGroupItem(baseName, siblings, subList, alignmentFound));
        }
        logger.info("buildGroups: {} group(s) with sub-acquisitions", result.size());
        return result;
    }

    /**
     * Collect the {@link PathClass} values present in the source side of a
     * propagation, plus a flag for whether unclassified objects exist.
     *
     * @param direction propagation direction
     * @param groups groups to scan
     * @param selectedSubs predicate-style filter: only sub-images whose entry is
     *        present in this set are considered for BACK; ignored for FORWARD
     * @return [classes, hasUnclassified]
     */
    public static ClassScan collectClasses(
            Direction direction,
            List<PropagationGroupItem> groups,
            Set<ProjectImageEntry<BufferedImage>> selectedSubs) {
        Set<PathClass> classes = new TreeSet<>();
        boolean hasUnclassified = false;
        for (PropagationGroupItem grp : groups) {
            List<ProjectImageEntry<BufferedImage>> entries =
                    (direction == Direction.FORWARD) ? grp.getSiblings() : grp.getSubAcquisitions();
            for (ProjectImageEntry<BufferedImage> entry : entries) {
                if (direction == Direction.BACK && selectedSubs != null && !selectedSubs.contains(entry)) continue;
                try {
                    var data = entry.readImageData();
                    try {
                        for (PathObject obj : data.getHierarchy().getAllObjects(false)) {
                            if (obj.isRootObject() || obj.getROI() == null) continue;
                            if (obj.getPathClass() == null) hasUnclassified = true;
                            else classes.add(obj.getPathClass());
                        }
                    } finally {
                        PropagationMapping.close(data);
                    }
                } catch (Exception ex) {
                    logger.debug("collectClasses: could not read {}: {}", entry.getImageName(), ex.getMessage());
                }
            }
        }
        return new ClassScan(classes, hasUnclassified);
    }

    /** Result tuple for {@link #collectClasses}. */
    public static final class ClassScan {
        public final Set<PathClass> classes;
        public final boolean hasUnclassified;

        ClassScan(Set<PathClass> classes, boolean hasUnclassified) {
            this.classes = classes;
            this.hasUnclassified = hasUnclassified;
        }
    }

    /**
     * Show the propagation manager dialog.
     */
    public static void showManager(QuPathGUI qupath, Direction defaultDirection) {
        // The dialog itself lives in ui.PropagationManagerDialog; this simply delegates.
        PropagationManagerDialog.show(qupath, defaultDirection);
    }

    // ------------------------------------------------------------------
    // Core propagation logic
    // ------------------------------------------------------------------

    /** Load and filter objects from an image entry. */
    public static List<PathObject> loadFilteredObjects(
            ProjectImageEntry<BufferedImage> entry, Set<PathClass> selectedClasses, boolean includeUnclassified)
            throws Exception {

        ImageData<BufferedImage> data = entry.readImageData();
        try {
            return data.getHierarchy().getAllObjects(false).stream()
                    .filter(o -> !o.isRootObject()
                            && o.getROI() != null
                            && !o.getROI().isEmpty())
                    .filter(o -> {
                        PathClass pc = o.getPathClass();
                        if (pc == null) return includeUnclassified;
                        return selectedClasses.contains(pc);
                    })
                    .collect(Collectors.toList());
        } finally {
            PropagationMapping.close(data);
        }
    }

    /**
     * Forward propagation: copy base-image objects onto one sub-acquisition and save it.
     *
     * @param mapping the sub-acquisition's mapping to the unflipped, unrotated base
     * @param sourceObjects objects in base pixels
     * @param excludePartial drop objects that are only partly inside the sub-image instead
     *        of clipping them
     * @return the objects added, in sub-image pixels
     */
    public static List<PathObject> propagateForward(
            PropagationMapping mapping,
            List<PathObject> sourceObjects,
            ProjectImageEntry<BufferedImage> subEntry,
            boolean excludePartial)
            throws Exception {
        ImageData<BufferedImage> subData = subEntry.readImageData();
        try {
            int subWidth = subData.getServer().getWidth();
            int subHeight = subData.getServer().getHeight();
            List<PathObject> propagated =
                    transformAndClip(sourceObjects, mapping.baseToSub(), subWidth, subHeight, excludePartial);
            logger.info(
                    "Forward: '{}' via {} ({}): {} of {} object(s) land on the {}x{} image",
                    subEntry.getImageName(),
                    mapping.source().label(),
                    mapping.detail(),
                    propagated.size(),
                    sourceObjects.size(),
                    subWidth,
                    subHeight);
            if (!propagated.isEmpty()) {
                subData.getHierarchy().addObjects(propagated);
                subEntry.saveImageData(subData);
            }
            return propagated;
        } finally {
            PropagationMapping.close(subData);
        }
    }

    /** Result of one back propagation: the base and every companion that received copies. */
    public static class FanOutResult {
        public final int totalObjects;
        public final int siblingsUpdated;
        public final List<String> perSiblingLog;

        /**
         * The objects just written, by entry: the unflipped base and each companion that
         * received transformed copies. Used by the SIFT refinement to move exactly these.
         */
        public final Map<ProjectImageEntry<BufferedImage>, List<PathObject>> writtenByEntry;

        FanOutResult(
                int totalObjects,
                int siblingsUpdated,
                List<String> perSiblingLog,
                Map<ProjectImageEntry<BufferedImage>, List<PathObject>> writtenByEntry) {
            this.totalObjects = totalObjects;
            this.siblingsUpdated = siblingsUpdated;
            this.perSiblingLog = perSiblingLog;
            this.writtenByEntry = writtenByEntry;
        }
    }

    /**
     * Back propagation: copy sub-acquisition objects onto the unflipped base, then onto each
     * rotated or mirrored companion of that base through the companion's own rotation and
     * mirror.
     *
     * @param base the unflipped, unrotated base entry
     * @param companions the base's companions; entries that are the base itself, or that
     *        have neither rotation nor mirror, are skipped
     * @param baseFacts the base image's size
     * @param mapping the sub-acquisition's mapping to the base
     * @param sourceObjects objects in sub-image pixels
     */
    public static FanOutResult propagateBackFanOut(
            Project<BufferedImage> project,
            ProjectImageEntry<BufferedImage> base,
            List<ProjectImageEntry<BufferedImage>> companions,
            PropagationMapping.ImageFacts baseFacts,
            PropagationMapping mapping,
            List<PathObject> sourceObjects,
            ProjectImageEntry<BufferedImage> subEntry)
            throws Exception {
        List<String> perSiblingLog = new ArrayList<>();
        Map<ProjectImageEntry<BufferedImage>, List<PathObject>> writtenByEntry = new LinkedHashMap<>();
        int baseWidth = baseFacts.width();
        int baseHeight = baseFacts.height();

        AffineTransform subToBase = mapping.subToBase();
        logger.info(
                "Back: '{}' -> '{}' via {} ({}); sub_px -> base_px = {}",
                subEntry.getImageName(),
                base.getImageName(),
                mapping.source().label(),
                mapping.detail(),
                formatAffine(subToBase));
        List<PathObject> written = transformAndClip(sourceObjects, subToBase, baseWidth, baseHeight);
        if (written.isEmpty()) {
            perSiblingLog.add(String.format(
                    "  %s -> %s: 0 objects (no overlap, via %s)",
                    subEntry.getImageName(),
                    base.getImageName(),
                    mapping.source().label()));
            return new FanOutResult(0, 0, perSiblingLog, writtenByEntry);
        }

        ImageData<BufferedImage> baseData = base.readImageData();
        try {
            baseData.getHierarchy().addObjects(written);
            base.saveImageData(baseData);
        } finally {
            PropagationMapping.close(baseData);
        }
        writtenByEntry.put(base, new ArrayList<>(written));
        int siblingsUpdated = 1;
        int totalWritten = written.size();
        perSiblingLog.add(String.format(
                "  %s -> %s: %d objects (via %s)",
                subEntry.getImageName(),
                base.getImageName(),
                written.size(),
                mapping.source().label()));

        for (ProjectImageEntry<BufferedImage> companion : companions) {
            if (companion == null || companion.getID().equals(base.getID())) continue;
            int rot = ImageMetadataManager.getRotationDeg(companion);
            boolean[] parity = ImageMetadataManager.bakedParity(companion);
            if (rot == 0 && !parity[0] && !parity[1]) continue;
            AffineTransform toCompanion =
                    PropagationMapping.baseToWorking(rot, parity[0], parity[1], baseWidth, baseHeight);
            String name = companion.getImageName();
            try {
                List<PathObject> copies = new ArrayList<>(written.size());
                for (PathObject obj : written) {
                    PathObject c = PathObjectTools.transformObject(obj, toCompanion, true, true);
                    if (c != null && c.getROI() != null && !c.getROI().isEmpty()) copies.add(c);
                }
                if (copies.isEmpty()) continue;
                ImageData<BufferedImage> companionData = companion.readImageData();
                try {
                    companionData.getHierarchy().addObjects(copies);
                    companion.saveImageData(companionData);
                } finally {
                    PropagationMapping.close(companionData);
                }
                writtenByEntry.put(companion, copies);
                siblingsUpdated++;
                totalWritten += copies.size();
                perSiblingLog.add(String.format(
                        "  %s -> %s: %d objects (rotation=%d, mirror=(%s, %s))",
                        subEntry.getImageName(), name, copies.size(), rot, parity[0], parity[1]));
            } catch (Exception e) {
                perSiblingLog.add(
                        String.format("  %s -> %s: FAILED (%s)", subEntry.getImageName(), name, e.getMessage()));
                logger.warn("Copy to companion '{}' failed: {}", name, e.getMessage());
            }
        }

        try {
            project.syncChanges();
        } catch (Exception e) {
            logger.debug("project.syncChanges after back propagation: {}", e.getMessage());
        }
        logger.info("Back propagation complete: {} entry(ies) updated, {} object(s)", siblingsUpdated, totalWritten);
        return new FanOutResult(totalWritten, siblingsUpdated, perSiblingLog, writtenByEntry);
    }

    private static String formatAffine(AffineTransform t) {
        return String.format(
                Locale.ROOT,
                "[m00=%.6f m10=%.6f m01=%.6f m11=%.6f tx=%.3f ty=%.3f]",
                t.getScaleX(),
                t.getShearY(),
                t.getShearX(),
                t.getScaleY(),
                t.getTranslateX(),
                t.getTranslateY());
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * Transform objects using an affine transform and clip to image bounds.
     * Public for use by modality extensions (e.g., PPM).
     *
     * <p>Inclusion rules:
     * <ul>
     *   <li>If all 4 bounding box corners are within the image: include as-is</li>
     *   <li>If the annotation is larger than the target image (e.g., whole-tissue annotation):
     *       clip the ROI geometry to the image bounds and include the clipped version</li>
     *   <li>If no overlap with the image: exclude</li>
     * </ul>
     *
     * <p>Note: Clipping currently uses rectangular image bounds. Future enhancement:
     * clip to the actual tile coverage polygon from TileConfiguration.txt.
     */
    public static List<PathObject> transformAndClip(
            List<PathObject> objects, AffineTransform transform, int imgWidth, int imgHeight) {
        return transformAndClip(objects, transform, imgWidth, imgHeight, false);
    }

    /**
     * Overload that can skip the partial-overlap clip branch. When
     * {@code excludePartial} is true, an object is included only if its
     * transformed bounding box lies fully inside the image -- partial-overlap
     * annotations are dropped instead of clipped. Used by the propagation
     * dialog's "Skip partially-contained objects" option so users can limit
     * propagation to the annotations actually targeted by a sub-acquisition.
     */
    public static List<PathObject> transformAndClip(
            List<PathObject> objects, AffineTransform transform, int imgWidth, int imgHeight, boolean excludePartial) {
        List<PathObject> result = new ArrayList<>();

        // Image bounds as a JTS geometry for intersection
        org.locationtech.jts.geom.GeometryFactory gf = new org.locationtech.jts.geom.GeometryFactory();
        org.locationtech.jts.geom.Geometry imageBounds = gf.createPolygon(new org.locationtech.jts.geom.Coordinate[] {
            new org.locationtech.jts.geom.Coordinate(0, 0),
            new org.locationtech.jts.geom.Coordinate(imgWidth, 0),
            new org.locationtech.jts.geom.Coordinate(imgWidth, imgHeight),
            new org.locationtech.jts.geom.Coordinate(0, imgHeight),
            new org.locationtech.jts.geom.Coordinate(0, 0)
        });

        for (PathObject obj : objects) {
            try {
                PathObject transformed = PathObjectTools.transformObject(obj, transform, true, true);
                if (transformed == null || transformed.getROI() == null) continue;

                ROI roi = transformed.getROI();
                double bx = roi.getBoundsX();
                double by = roi.getBoundsY();
                double bw = roi.getBoundsWidth();
                double bh = roi.getBoundsHeight();

                // Check if fully contained: all 4 corners within image
                boolean fullyContained = bx >= 0 && by >= 0 && (bx + bw) <= imgWidth && (by + bh) <= imgHeight;

                if (fullyContained) {
                    result.add(transformed);
                    continue;
                }

                // Caller asked to skip anything that isn't fully inside the target.
                if (excludePartial) {
                    logger.debug(
                            "Skipping partially-contained annotation '{}' (excludePartial=true)",
                            obj.getDisplayedName());
                    continue;
                }

                // Check if there's any overlap with the image bounds
                try {
                    org.locationtech.jts.geom.Geometry roiGeom = roi.getGeometry();
                    if (roiGeom == null || !roiGeom.intersects(imageBounds)) continue;

                    // Clip the ROI to the image bounds
                    org.locationtech.jts.geom.Geometry clipped = roiGeom.intersection(imageBounds);
                    if (clipped.isEmpty()) continue;

                    ROI clippedRoi = qupath.lib.roi.GeometryTools.geometryToROI(clipped, roi.getImagePlane());
                    if (clippedRoi == null || clippedRoi.isEmpty()) continue;

                    // Create a new object with the clipped ROI
                    PathObject clippedObj;
                    if (transformed.isAnnotation()) {
                        clippedObj = qupath.lib.objects.PathObjects.createAnnotationObject(
                                clippedRoi, transformed.getPathClass());
                    } else if (transformed.isDetection()) {
                        clippedObj = qupath.lib.objects.PathObjects.createDetectionObject(
                                clippedRoi, transformed.getPathClass());
                    } else {
                        continue;
                    }
                    // Copy name and measurements
                    if (transformed.getName() != null) clippedObj.setName(transformed.getName());
                    if (transformed.isLocked()) clippedObj.setLocked(true);

                    result.add(clippedObj);
                    logger.debug("Clipped oversized annotation '{}' to image bounds", obj.getDisplayedName());
                } catch (Exception e) {
                    logger.debug("Could not clip annotation '{}': {}", obj.getDisplayedName(), e.getMessage());
                }
            } catch (Exception e) {
                logger.debug("Could not transform object: {}", e.getMessage());
            }
        }
        return result;
    }

    /**
     * Build a sub-image-pixel-to-stage-microns transform, including the half-FOV
     * correction for the tile grid offset. Public for use by modality extensions.
     *
     * @param subPixelSize sub-image pixel size in um/pixel
     * @param xyOffset XY offset from metadata [x, y] in stage microns
     * @return AffineTransform mapping sub-image pixels to stage microns
     */
    public static AffineTransform buildSubToStageTransform(double subPixelSize, double[] xyOffset) {
        return buildSubToStageTransform(subPixelSize, xyOffset, (ProjectImageEntry<BufferedImage>) null);
    }

    /**
     * Overload that resolves FOV from the sub-image entry metadata/config,
     * enabling offline use without a microscope connection.
     */
    public static AffineTransform buildSubToStageTransform(
            double subPixelSize, double[] xyOffset, ProjectImageEntry<BufferedImage> subEntry) {
        double halfFovX = 0;
        double halfFovY = 0;
        double[] fov = resolveFovForEntry(subEntry);
        if (fov != null) {
            halfFovX = fov[0] / 2.0;
            halfFovY = fov[1] / 2.0;
        }
        double correctedX = xyOffset[0] - halfFovX;
        double correctedY = xyOffset[1] - halfFovY;
        return new AffineTransform(subPixelSize, 0, 0, subPixelSize, correctedX, correctedY);
    }

    /**
     * Create a flip transform for the given image dimensions.
     * Public for use by modality extensions (e.g., PPM).
     */
    public static AffineTransform createFlip(boolean flipX, boolean flipY, int width, int height) {
        return qupath.ext.qpsc.geometry.TransformationFunctions.createFlipTransform(flipX, flipY, width, height);
    }

    /**
     * Resolve the camera field of view for a project image entry.
     *
     * <p>Tries three sources in priority order:
     * <ol>
     *   <li>Per-image metadata ({@code fov_x_um}, {@code fov_y_um}) -- always correct</li>
     *   <li>Config file via modality + objective + detector from metadata -- works offline</li>
     *   <li>Live microscope connection -- fallback for legacy images without metadata</li>
     * </ol>
     *
     * @param entry The project image entry (may be null)
     * @return [fovX, fovY] in microns, or null if unavailable
     */
    public static double[] resolveFovForEntry(ProjectImageEntry<BufferedImage> entry) {
        // Source 1: per-image metadata (best -- recorded at acquisition time)
        if (entry != null) {
            Map<String, String> meta = entry.getMetadata();
            String fxStr = meta.get(ImageMetadataManager.FOV_X_UM);
            String fyStr = meta.get(ImageMetadataManager.FOV_Y_UM);
            if (fxStr != null && fyStr != null) {
                try {
                    double fx = Double.parseDouble(fxStr);
                    double fy = Double.parseDouble(fyStr);
                    if (fx > 0 && fy > 0) {
                        logger.debug("FOV from metadata: {}x{} um", fx, fy);
                        return new double[] {fx, fy};
                    }
                } catch (NumberFormatException e) {
                    logger.debug("Invalid FOV metadata: {}, {}", fxStr, fyStr);
                }
            }
        }

        // Source 2: config file (modality + objective + detector from metadata).
        // For cross-scope back-prop, the entry's objective/detector pair will
        // not exist in the active scope's config -- it only exists in the
        // scope that captured the sub. Try the active config first, then
        // fall back to the sub's source-scope config.
        if (entry != null) {
            Map<String, String> meta = entry.getMetadata();
            String modality = meta.get(ImageMetadataManager.MODALITY);
            String objective = meta.get(ImageMetadataManager.OBJECTIVE);
            String detector = meta.get(ImageMetadataManager.DETECTOR_ID);
            String sourceScope = meta.get(ImageMetadataManager.SOURCE_MICROSCOPE);
            if (modality != null && objective != null && detector != null) {
                try {
                    MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
                    if (mgr != null) {
                        double[] fov = mgr.getCameraFOV(modality, objective, detector);
                        if (fov != null && fov[0] > 0 && fov[1] > 0) {
                            logger.info(
                                    "FOV from active config: {}x{} um (modality={}, obj={}, det={})",
                                    fov[0],
                                    fov[1],
                                    modality,
                                    objective,
                                    detector);
                            return fov;
                        }
                    }
                } catch (Exception e) {
                    logger.warn(
                            "Active config could not resolve FOV (modality='{}', objective='{}', "
                                    + "detector='{}'): {}. Falling through to next FOV source.",
                            modality,
                            objective,
                            detector,
                            e.getMessage());
                }
                // Cross-scope fallback: load source-scope's config.
                if (sourceScope != null && !sourceScope.isEmpty()) {
                    try {
                        String activeCfg = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                        if (activeCfg != null && !activeCfg.isEmpty()) {
                            java.io.File configDir = new java.io.File(activeCfg).getParentFile();
                            if (configDir != null && configDir.exists()) {
                                java.io.File scopeCfg = new java.io.File(configDir, "config_" + sourceScope + ".yml");
                                if (scopeCfg.exists()) {
                                    MicroscopeConfigManager detached =
                                            MicroscopeConfigManager.createDetached(scopeCfg.getAbsolutePath());
                                    if (detached != null) {
                                        double[] fov = detached.getCameraFOV(modality, objective, detector);
                                        if (fov != null && fov[0] > 0 && fov[1] > 0) {
                                            logger.info(
                                                    "FOV from source-scope ('{}') config: {}x{} um "
                                                            + "(modality={}, obj={}, det={})",
                                                    sourceScope,
                                                    fov[0],
                                                    fov[1],
                                                    modality,
                                                    objective,
                                                    detector);
                                            return fov;
                                        }
                                    }
                                } else {
                                    logger.warn(
                                            "Source-scope config '{}' not found at {}",
                                            sourceScope,
                                            scopeCfg.getAbsolutePath());
                                }
                            }
                        }
                    } catch (Exception e) {
                        logger.warn("Source-scope ('{}') config FOV lookup failed: {}", sourceScope, e.getMessage());
                    }
                }
            }
        }

        // Cross-scope guard: skip live-microscope-derived sources when the entry
        // was acquired on a different scope from the active one -- live optics
        // would be the wrong scope's.
        if (entry != null) {
            String entryScope = entry.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
            String activeScope = null;
            try {
                MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
                if (mgr != null) activeScope = mgr.getMicroscopeName();
            } catch (Exception ignore) {
            }
            if (entryScope != null && activeScope != null && !entryScope.equals(activeScope)) {
                logger.warn(
                        "Skipping live-microscope FOV fallback: entry source='{}' != active='{}'. "
                                + "FOV would be wrong scope; back-prop offset will be uncorrected.",
                        entryScope,
                        activeScope);
                return null;
            }
        }

        // Source 3: live detector pixel dimensions + entry's recorded pixel size.
        // Detector dimensions in pixels don't change with objective, so even when
        // the user has a different objective mounted now than at acquisition, we
        // can derive the camera's pixel dimensions from the live FOV / live pixel
        // size and combine with the entry's recorded pixel size to compute the
        // correct FOV for this specific entry. This is the right fallback when
        // source 2 (config) fails and the user has a different objective mounted.
        if (entry != null) {
            try {
                MicroscopeController mc = MicroscopeController.getInstance();
                if (mc != null && mc.isConnected()) {
                    double[] liveFov = mc.getCameraFOV();
                    double livePxSize = mc.getSocketClient().getMicroscopePixelSize();
                    double entryPxSize = entry.readImageData()
                            .getServer()
                            .getPixelCalibration()
                            .getAveragedPixelSizeMicrons();
                    if (liveFov != null && liveFov[0] > 0 && liveFov[1] > 0 && livePxSize > 0 && entryPxSize > 0) {
                        double detW = liveFov[0] / livePxSize;
                        double detH = liveFov[1] / livePxSize;
                        double[] fov = {detW * entryPxSize, detH * entryPxSize};
                        logger.info(
                                "FOV from live detector dims + entry pixel size: {}x{} um "
                                        + "(detector {}x{} px, entry pxSize={} um/px)",
                                String.format("%.2f", fov[0]),
                                String.format("%.2f", fov[1]),
                                String.format("%.0f", detW),
                                String.format("%.0f", detH),
                                String.format("%.4f", entryPxSize));
                        return fov;
                    }
                }
            } catch (Exception e) {
                logger.warn("Source 3 (detector dims + entry pxSize) FOV failed: {}", e.getMessage());
            }
        }

        // Source 4 (last resort): raw live FOV. Only safe when the user has the
        // same objective mounted as at acquisition. Sanity-checked against the
        // entry's pixel size; rejected if the mounted objective disagrees.
        try {
            MicroscopeController mc = MicroscopeController.getInstance();
            if (mc != null && mc.isConnected()) {
                double[] fov = mc.getCameraFOV();
                if (fov != null && fov[0] > 0 && fov[1] > 0) {
                    if (entry != null) {
                        try {
                            double entryPxSize = entry.readImageData()
                                    .getServer()
                                    .getPixelCalibration()
                                    .getAveragedPixelSizeMicrons();
                            double livePxSize = mc.getSocketClient().getMicroscopePixelSize();
                            if (entryPxSize > 0 && livePxSize > 0) {
                                double ratio = livePxSize / entryPxSize;
                                if (ratio < 0.9 || ratio > 1.1) {
                                    logger.warn(
                                            "Source 4 raw live FOV rejected: live pixel size {} um/px "
                                                    + "does not match entry '{}' pixel size {} um/px "
                                                    + "(ratio {}). Mount the acquisition objective or "
                                                    + "stamp fov_x_um/fov_y_um metadata on this entry.",
                                            String.format("%.4f", livePxSize),
                                            entry.getImageName(),
                                            String.format("%.4f", entryPxSize),
                                            String.format("%.2f", ratio));
                                    return null;
                                }
                            }
                        } catch (Exception sanityEx) {
                            logger.debug("Live-FOV pixel-size sanity check failed: {}", sanityEx.getMessage());
                        }
                    }
                    logger.info("FOV from live microscope (raw): {}x{} um", fov[0], fov[1]);
                    return fov;
                }
            }
        } catch (Exception e) {
            logger.debug("Could not get FOV from microscope: {}", e.getMessage());
        }

        return null;
    }
}
