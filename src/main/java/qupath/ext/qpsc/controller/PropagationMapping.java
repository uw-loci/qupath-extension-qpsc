package qupath.ext.qpsc.controller;

import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.controller.workflow.AnnotationHelper;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.roi.interfaces.ROI;

/**
 * The pixel mapping between one sub-acquisition and its unflipped, unrotated base image.
 *
 * <p>Forward propagation, back propagation and the SIFT refinement all use the same
 * {@link #subToBase()} transform (or its inverse), so the two directions cannot disagree.
 *
 * <p>A sub-acquisition is acquired from a <em>working image</em>: the base itself, or a
 * companion of it whose pixels are the base rotated by a quarter turn and then mirrored
 * (a "(rotated N) (Camera View)" entry). The rotation and mirror are read from that
 * entry's metadata and applied as one step, {@link #baseToWorking}.
 *
 * <p>Three sources are tried in order:
 * <ol>
 *   <li>the source rectangle stamped on the sub-acquisition;</li>
 *   <li>the tile detections the acquisition left on the working image;</li>
 *   <li>the slide alignment and the sub-acquisition's recorded stage position.</li>
 * </ol>
 * The first two do not depend on the stage frame, so they stay right after the slide is
 * realigned or moved to another holder.
 */
public final class PropagationMapping {

    private static final Logger logger = LoggerFactory.getLogger(PropagationMapping.class);

    /** Largest relative difference allowed between the tile rectangle's size and the sub-image's size. */
    static final double TILE_RECT_SIZE_TOLERANCE = 0.05;

    private static final int MAX_PARENT_DEPTH = 6;

    /** Where a mapping came from. */
    public enum Source {
        STAMPED_RECT("stamped source rectangle"),
        TILE_DETECTIONS("tile detections"),
        ALIGNMENT("slide alignment");

        private final String label;

        Source(String label) {
            this.label = label;
        }

        /** Short text for status lines. */
        public String label() {
            return label;
        }
    }

    private final AffineTransform subToBase;
    private final Source source;
    private final String detail;

    private PropagationMapping(AffineTransform subToBase, Source source, String detail) {
        this.subToBase = subToBase;
        this.source = source;
        this.detail = detail;
    }

    /** Sub-image pixels to base pixels. */
    public AffineTransform subToBase() {
        return new AffineTransform(subToBase);
    }

    /** Base pixels to sub-image pixels. */
    public AffineTransform baseToSub() {
        try {
            return subToBase.createInverse();
        } catch (NoninvertibleTransformException e) {
            throw new IllegalStateException("Sub-image to base mapping cannot be inverted", e);
        }
    }

    public Source source() {
        return source;
    }

    /** One line describing the inputs, for the log. */
    public String detail() {
        return detail;
    }

    // ------------------------------------------------------------------
    // Pure geometry
    // ------------------------------------------------------------------

    /**
     * Base pixels to the pixels of a working image built from it.
     *
     * @param rotationDeg quarter rotation baked into the working image (0, 90, 180, 270)
     * @param flipX mirror applied after the rotation, X axis
     * @param flipY mirror applied after the rotation, Y axis
     * @param baseW base width in pixels
     * @param baseH base height in pixels
     */
    public static AffineTransform baseToWorking(int rotationDeg, boolean flipX, boolean flipY, int baseW, int baseH) {
        int rot = ((rotationDeg % 360) + 360) % 360;
        boolean swap = rot == 90 || rot == 270;
        int wr = swap ? baseH : baseW;
        int hr = swap ? baseW : baseH;
        return AnnotationHelper.originalToFinalTransform(rot, wr, hr, flipX, flipY);
    }

    /**
     * Sub-image pixels to base pixels, given the rectangle the sub-image covers on its
     * working image. The sub-image has the working image's orientation.
     *
     * @param workingRect [x, y, w, h] in working-image pixels
     * @param workingToBase working-image pixels to base pixels
     */
    public static AffineTransform fromWorkingRect(
            double[] workingRect, AffineTransform workingToBase, int subW, int subH) {
        AffineTransform subToWorking =
                new AffineTransform(workingRect[2] / subW, 0, 0, workingRect[3] / subH, workingRect[0], workingRect[1]);
        AffineTransform t = new AffineTransform(workingToBase);
        t.concatenate(subToWorking);
        return t;
    }

    /**
     * Sub-image pixels to base pixels from a stamped source rectangle.
     *
     * @param baseRect [x, y, w, h] in base pixels
     * @param rotationDeg rotation of the working image the stamp was taken from
     * @param flipX mirror of that working image, X axis
     * @param flipY mirror of that working image, Y axis
     */
    public static AffineTransform fromStamp(
            double[] baseRect,
            int rotationDeg,
            boolean flipX,
            boolean flipY,
            int baseW,
            int baseH,
            int subW,
            int subH) {
        AffineTransform b2w = baseToWorking(rotationDeg, flipX, flipY, baseW, baseH);
        double[] workingRect = boundsOf(b2w, baseRect);
        return fromWorkingRect(workingRect, invert(b2w), subW, subH);
    }

    /**
     * Sub-image pixels to base pixels through the stage.
     *
     * @param subToStage sub-image pixels to stage microns
     * @param workingToStage the slide alignment: working-image pixels to stage microns
     * @param baseToWorking base pixels to the working image the alignment was built on
     */
    public static AffineTransform viaStage(
            AffineTransform subToStage, AffineTransform workingToStage, AffineTransform baseToWorking) {
        AffineTransform t = invert(baseToWorking);
        t.concatenate(invert(workingToStage));
        t.concatenate(subToStage);
        return t;
    }

    /**
     * Axis-aligned bounds of a rectangle after a transform.
     *
     * @param rect [x, y, w, h]
     * @return [x, y, w, h]
     */
    public static double[] boundsOf(AffineTransform t, double[] rect) {
        double[] in = {
            rect[0],
            rect[1],
            rect[0] + rect[2],
            rect[1],
            rect[0] + rect[2],
            rect[1] + rect[3],
            rect[0],
            rect[1] + rect[3]
        };
        double[] out = new double[8];
        t.transform(in, 0, out, 0, 4);
        double minX = Math.min(Math.min(out[0], out[2]), Math.min(out[4], out[6]));
        double maxX = Math.max(Math.max(out[0], out[2]), Math.max(out[4], out[6]));
        double minY = Math.min(Math.min(out[1], out[3]), Math.min(out[5], out[7]));
        double maxY = Math.max(Math.max(out[1], out[3]), Math.max(out[5], out[7]));
        return new double[] {minX, minY, maxX - minX, maxY - minY};
    }

    /**
     * The linear part of a transform, without its translation. Use it to carry a
     * displacement from one pixel frame to another.
     */
    public static AffineTransform linearPart(AffineTransform t) {
        return new AffineTransform(t.getScaleX(), t.getShearY(), t.getShearX(), t.getScaleY(), 0, 0);
    }

    /**
     * Re-orient an image by the quarter turn and mirrors in a transform's linear part, so
     * that its axes match the transform's target frame. Scale is ignored.
     *
     * @param image the image in the source frame
     * @param sourceToTarget transform from the image's pixel frame to the wanted frame
     * @return a new image, or {@code image} itself when no re-orientation is needed
     */
    public static BufferedImage orient(BufferedImage image, AffineTransform sourceToTarget) {
        double m00 = sourceToTarget.getScaleX();
        double m01 = sourceToTarget.getShearX();
        double m10 = sourceToTarget.getShearY();
        double m11 = sourceToTarget.getScaleY();
        boolean transpose = Math.abs(m01) > Math.abs(m00);
        boolean flipX = transpose ? m01 < 0 : m00 < 0;
        boolean flipY = transpose ? m10 < 0 : m11 < 0;
        if (!transpose && !flipX && !flipY) return image;

        int w = image.getWidth();
        int h = image.getHeight();
        int outW = transpose ? h : w;
        int outH = transpose ? w : h;
        java.awt.image.Raster src = image.getRaster();
        java.awt.image.WritableRaster dst = src.createCompatibleWritableRaster(outW, outH);
        Object px = null;
        for (int y = 0; y < outH; y++) {
            for (int x = 0; x < outW; x++) {
                // Target x runs along source y when transposed, and the reverse.
                int along = flipX ? outW - 1 - x : x;
                int across = flipY ? outH - 1 - y : y;
                int sx = transpose ? across : along;
                int sy = transpose ? along : across;
                px = src.getDataElements(sx, sy, px);
                dst.setDataElements(x, y, px);
            }
        }
        return new BufferedImage(image.getColorModel(), dst, image.isAlphaPremultiplied(), null);
    }

    private static AffineTransform invert(AffineTransform t) {
        try {
            return t.createInverse();
        } catch (NoninvertibleTransformException e) {
            throw new IllegalStateException("Transform cannot be inverted: " + t, e);
        }
    }

    // ------------------------------------------------------------------
    // Resolution against a project
    // ------------------------------------------------------------------

    /** Size and pixel size of an image. */
    public record ImageFacts(int width, int height, double pixelSizeUm) {

        /** Reads the facts and closes the server it opened. */
        public static ImageFacts read(ProjectImageEntry<BufferedImage> entry) throws Exception {
            ImageData<BufferedImage> data = entry.readImageData();
            try {
                var server = data.getServer();
                return new ImageFacts(
                        server.getWidth(),
                        server.getHeight(),
                        server.getPixelCalibration().getAveragedPixelSizeMicrons());
            } finally {
                close(data);
            }
        }
    }

    /**
     * Close the image reader an {@code ImageData} holds, and every reader it wraps.
     * {@code readImageData()} opens one each time, and on Windows an open reader keeps the
     * image file locked.
     */
    public static void close(ImageData<BufferedImage> data) {
        if (data != null) QPProjectFunctions.closeServerChain(data.getServer());
    }

    /**
     * One base image and what is needed to map its sub-acquisitions. Holds caches, so
     * build one per group and per run.
     */
    public static final class Context {
        private final Project<BufferedImage> project;
        private final String baseName;
        private final ImageFacts base;
        private final Set<String> baseVariantIds = new HashSet<>();
        private final Map<String, ProjectImageEntry<BufferedImage>> byId = new HashMap<>();
        private final Map<String, List<PathObject>> tileCache = new HashMap<>();
        private final Map<String, ImageFacts> factsCache = new HashMap<>();
        private final Map<String, AffineTransformManager.SlideAlignmentResult> alignmentCache = new HashMap<>();

        /**
         * @param baseName the group's base image name, without extension
         * @param base size of the unflipped, unrotated base image
         * @param baseVariants the base and its rotated or mirrored companions
         */
        public Context(
                Project<BufferedImage> project,
                String baseName,
                ImageFacts base,
                List<ProjectImageEntry<BufferedImage>> baseVariants) {
            this.project = project;
            this.baseName = baseName;
            this.base = base;
            for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
                byId.put(e.getID(), e);
            }
            for (ProjectImageEntry<BufferedImage> e : baseVariants) {
                baseVariantIds.add(e.getID());
            }
        }

        public ImageFacts base() {
            return base;
        }

        public String baseName() {
            return baseName;
        }

        ProjectImageEntry<BufferedImage> parentOf(ProjectImageEntry<BufferedImage> entry) {
            String id = ImageMetadataManager.getOriginalImageId(entry);
            return (id == null || id.isEmpty()) ? null : byId.get(id);
        }

        boolean isBaseVariant(ProjectImageEntry<BufferedImage> entry) {
            return entry != null && baseVariantIds.contains(entry.getID());
        }

        ImageFacts facts(ProjectImageEntry<BufferedImage> entry) throws Exception {
            ImageFacts f = factsCache.get(entry.getID());
            if (f == null) {
                f = ImageFacts.read(entry);
                factsCache.put(entry.getID(), f);
            }
            return f;
        }

        /** Tile detections on an entry, read once. */
        List<PathObject> tilesOn(ProjectImageEntry<BufferedImage> entry) {
            return tileCache.computeIfAbsent(entry.getID(), id -> {
                List<PathObject> tiles = new ArrayList<>();
                try {
                    ImageData<BufferedImage> data = entry.readImageData();
                    try {
                        for (PathObject obj : data.getHierarchy().getDetectionObjects()) {
                            if (obj.getName() == null || obj.getROI() == null) continue;
                            if (!obj.getMeasurements().containsKey("TileNumber")) continue;
                            tiles.add(obj);
                        }
                    } finally {
                        close(data);
                    }
                } catch (Exception e) {
                    logger.warn("Could not read tile detections on '{}': {}", entry.getImageName(), e.getMessage());
                }
                return tiles;
            });
        }

        /**
         * The slide alignment for the microscope a sub-acquisition was acquired on, or the
         * active microscope's when that is not recorded.
         */
        AffineTransformManager.SlideAlignmentResult alignmentFor(String scope) {
            String key = scope == null ? "" : scope;
            if (alignmentCache.containsKey(key)) return alignmentCache.get(key);
            AffineTransformManager.SlideAlignmentResult r = null;
            try {
                String active = activeScope();
                if (scope != null && !scope.isEmpty() && active != null && !scope.equals(active)) {
                    r = AffineTransformManager.loadSlideAlignmentWithFrameForScope(project, baseName, scope);
                    if (r == null) {
                        logger.warn(
                                "No alignment for '{}' on microscope '{}'; using the active microscope's ('{}'). "
                                        + "The result is wrong if the two stages differ.",
                                baseName,
                                scope,
                                active);
                    }
                }
                if (r == null) r = AffineTransformManager.loadSlideAlignmentWithFrame(project, baseName);
                if (r == null) r = AffineTransformManager.loadDerivedAlignmentWithFrame(project, baseName);
            } catch (Exception e) {
                logger.warn("Could not load the alignment of '{}': {}", baseName, e.getMessage());
            }
            alignmentCache.put(key, r);
            return r;
        }

        private static String activeScope() {
            try {
                MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
                return mgr == null ? null : mgr.getMicroscopeName();
            } catch (Exception e) {
                return null;
            }
        }
    }

    /**
     * Resolve the mapping for one sub-acquisition.
     *
     * @throws ForwardPropagationWorkflow.MissingSourceConfigException when only the alignment
     *         route is left and the acquiring microscope's config is needed for the field of view
     * @throws IllegalStateException when no route gives a mapping
     */
    public static PropagationMapping resolve(Context ctx, ProjectImageEntry<BufferedImage> sub) throws Exception {
        return resolve(ctx, sub, 0);
    }

    private static PropagationMapping resolve(Context ctx, ProjectImageEntry<BufferedImage> sub, int depth)
            throws Exception {
        if (depth > MAX_PARENT_DEPTH) {
            throw new IllegalStateException("Parent chain of '" + sub.getImageName() + "' is too deep or circular");
        }
        ImageFacts subFacts = ctx.facts(sub);
        int baseW = ctx.base.width();
        int baseH = ctx.base.height();
        ProjectImageEntry<BufferedImage> parent = ctx.parentOf(sub);

        // Working image -> base. A parent that is itself a sub-acquisition is mapped through
        // its own parent chain.
        AffineTransform workingToBase = null;
        int frameRot = 0;
        boolean[] frameFlip = {false, false};
        boolean parentIsVariant = ctx.isBaseVariant(parent);
        if (parentIsVariant) {
            frameRot = ImageMetadataManager.getRotationDeg(parent);
            frameFlip = ImageMetadataManager.bakedParity(parent);
            workingToBase = invert(baseToWorking(frameRot, frameFlip[0], frameFlip[1], baseW, baseH));
        } else if (parent != null) {
            try {
                workingToBase = resolve(ctx, parent, depth + 1).subToBase;
            } catch (Exception e) {
                logger.info(
                        "Parent '{}' of '{}' could not be mapped to the base: {}",
                        parent.getImageName(),
                        sub.getImageName(),
                        e.getMessage());
            }
        }

        // 1. Stamped rectangle. A stamp taken in another orientation than the parent's is stale.
        double[] stamp = ImageMetadataManager.getSourceRoiPx(sub);
        if (stamp != null) {
            int stampRot = ImageMetadataManager.getSourceRoiRotationDeg(sub);
            boolean[] stampFlip = ImageMetadataManager.getSourceRoiFlip(sub);
            if (!parentIsVariant || stampRot == frameRot) {
                AffineTransform t = fromStamp(
                        stamp, stampRot, stampFlip[0], stampFlip[1], baseW, baseH, subFacts.width(), subFacts.height());
                return new PropagationMapping(
                        t,
                        Source.STAMPED_RECT,
                        String.format(
                                "base rect=(%.1f, %.1f, %.1fx%.1f) rotation=%d flip=(%s, %s)",
                                stamp[0], stamp[1], stamp[2], stamp[3], stampRot, stampFlip[0], stampFlip[1]));
            }
            logger.info(
                    "Stamped rectangle on '{}' was taken at rotation {} but its parent '{}' is at {}; ignoring it.",
                    sub.getImageName(),
                    stampRot,
                    parent.getImageName(),
                    frameRot);
        }

        // 2. Tile detections on the parent.
        if (parent != null && workingToBase != null) {
            double[] rect = tileRect(ctx, parent, sub, subFacts);
            if (rect != null) {
                AffineTransform t = fromWorkingRect(rect, workingToBase, subFacts.width(), subFacts.height());
                if (parentIsVariant) {
                    double[] baseRect = boundsOf(workingToBase, rect);
                    ImageMetadataManager.setSourceRoiPx(
                            sub,
                            baseRect[0],
                            baseRect[1],
                            baseRect[2],
                            baseRect[3],
                            frameFlip[0],
                            frameFlip[1],
                            frameRot);
                }
                return new PropagationMapping(
                        t,
                        Source.TILE_DETECTIONS,
                        String.format(
                                "parent='%s' rect=(%.1f, %.1f, %.1fx%.1f) rotation=%d flip=(%s, %s)",
                                parent.getImageName(),
                                rect[0],
                                rect[1],
                                rect[2],
                                rect[3],
                                frameRot,
                                frameFlip[0],
                                frameFlip[1]));
            }
        }

        // 3. Slide alignment and the recorded stage position.
        String scope = ImageMetadataManager.getAcquiredOnMicroscope(sub);
        AffineTransformManager.SlideAlignmentResult alignment = ctx.alignmentFor(scope);
        if (alignment == null || alignment.getTransform() == null) {
            throw new IllegalStateException(
                    "no stamped rectangle, no tile detections on the parent image and no slide alignment");
        }
        // The frame the alignment was built on: the working image this chain leads to. A
        // sub-frame alignment is already in the base's own pixels. Without a parent, the
        // mirror recorded in the alignment file is all that is known.
        ProjectImageEntry<BufferedImage> frameEntry = parent;
        for (int i = 0; i < MAX_PARENT_DEPTH && frameEntry != null && !ctx.isBaseVariant(frameEntry); i++) {
            frameEntry = ctx.parentOf(frameEntry);
        }
        AlignmentFrame frame = alignmentFrame(
                alignment,
                ctx.isBaseVariant(frameEntry),
                ImageMetadataManager.getRotationDeg(frameEntry),
                ImageMetadataManager.bakedParity(frameEntry),
                frameEntry == null ? null : frameEntry.getImageName());
        int rot = frame.rotationDeg();
        boolean[] flip = {frame.flipX(), frame.flipY()};
        String frameSource = frame.source();
        if (Double.isNaN(subFacts.pixelSizeUm()) || subFacts.pixelSizeUm() <= 0) {
            throw new IllegalStateException("Sub-image has no valid pixel size");
        }
        AffineTransform subToStage = subToStage(sub, subFacts);
        AffineTransform t =
                viaStage(subToStage, alignment.getTransform(), baseToWorking(rot, flip[0], flip[1], baseW, baseH));

        double[] onBase = boundsOf(t, new double[] {0, 0, subFacts.width(), subFacts.height()});
        boolean overlaps =
                onBase[0] < baseW && onBase[0] + onBase[2] > 0 && onBase[1] < baseH && onBase[1] + onBase[3] > 0;
        if (!overlaps) {
            logger.warn(
                    "'{}' lands outside its base image through the slide alignment (base px {}, {}). "
                            + "The slide was probably realigned or moved since this image was acquired.",
                    sub.getImageName(),
                    String.format("%.0f", onBase[0]),
                    String.format("%.0f", onBase[1]));
        }
        return new PropagationMapping(
                t,
                Source.ALIGNMENT,
                String.format(
                        "frame from %s: rotation=%d flip=(%s, %s); microscope=%s",
                        frameSource, rot, flip[0], flip[1], scope));
    }

    /**
     * The orientation of the image a slide alignment was built on, relative to the base.
     *
     * @param source where it came from, for the log
     */
    record AlignmentFrame(int rotationDeg, boolean flipX, boolean flipY, String source) {}

    /**
     * Chooses the frame of a slide alignment: none for a sub-frame alignment (already in the
     * base's own pixels), else the entry the alignment file records, else (older files) the
     * working image the sub-acquisition's parent chain leads to, else the mirror the file records.
     *
     * @param parentIsVariant whether the parent chain ends at the base or one of its companions
     * @param parentRotationDeg that entry's rotation; ignored unless {@code parentIsVariant}
     * @param parentParity that entry's baked mirror; ignored unless {@code parentIsVariant}
     * @param parentName that entry's name, for the log
     */
    static AlignmentFrame alignmentFrame(
            AffineTransformManager.SlideAlignmentResult alignment,
            boolean parentIsVariant,
            int parentRotationDeg,
            boolean[] parentParity,
            String parentName) {
        if (AffineTransformManager.PIXEL_FRAME_SUB.equals(alignment.getPixelFrame())) {
            return new AlignmentFrame(0, false, false, "sub-frame alignment");
        }
        AffineTransformManager.WorkingEntry recorded = alignment.getWorkingEntry();
        if (recorded != null) {
            return new AlignmentFrame(
                    recorded.rotationDeg(),
                    recorded.flipX(),
                    recorded.flipY(),
                    "the entry the alignment file records ('" + recorded.name() + "')");
        }
        if (parentIsVariant) {
            return new AlignmentFrame(
                    parentRotationDeg, parentParity[0], parentParity[1], "parent '" + parentName + "'");
        }
        if (alignment.hasFlipFrame()) {
            return new AlignmentFrame(
                    0,
                    Boolean.TRUE.equals(alignment.getFlipMacroX()),
                    Boolean.TRUE.equals(alignment.getFlipMacroY()),
                    "alignment file");
        }
        return new AlignmentFrame(0, false, false, "none recorded");
    }

    /**
     * The rectangle a sub-acquisition's tiles cover on its parent, or null when there are
     * no tiles or they do not match the sub-image's size.
     */
    private static double[] tileRect(
            Context ctx,
            ProjectImageEntry<BufferedImage> parent,
            ProjectImageEntry<BufferedImage> sub,
            ImageFacts subFacts)
            throws Exception {
        String annotationName = sub.getMetadata().get(ImageMetadataManager.ANNOTATION_NAME);
        if (annotationName == null || annotationName.isEmpty()) return null;
        String suffix = "_" + annotationName;
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        int n = 0;
        for (PathObject tile : ctx.tilesOn(parent)) {
            if (!tile.getName().endsWith(suffix)) continue;
            ROI r = tile.getROI();
            minX = Math.min(minX, r.getBoundsX());
            minY = Math.min(minY, r.getBoundsY());
            maxX = Math.max(maxX, r.getBoundsX() + r.getBoundsWidth());
            maxY = Math.max(maxY, r.getBoundsY() + r.getBoundsHeight());
            n++;
        }
        if (n == 0) return null;
        double[] rect = {minX, minY, maxX - minX, maxY - minY};

        // Tiles deleted after the acquisition leave a rectangle smaller than the image.
        double parentPx = ctx.facts(parent).pixelSizeUm();
        double subPx = subFacts.pixelSizeUm();
        if (parentPx > 0 && subPx > 0) {
            double wUm = rect[2] * parentPx;
            double hUm = rect[3] * parentPx;
            double subWUm = subFacts.width() * subPx;
            double subHUm = subFacts.height() * subPx;
            if (!sameSize(wUm, hUm, subWUm, subHUm)) {
                logger.warn(
                        "Tile detections for '{}' on '{}' cover {} x {} um but the image is {} x {} um; "
                                + "not using them.",
                        annotationName,
                        parent.getImageName(),
                        String.format("%.0f", wUm),
                        String.format("%.0f", hUm),
                        String.format("%.0f", subWUm),
                        String.format("%.0f", subHUm));
                return null;
            }
        }
        return rect;
    }

    /** Whether a tile rectangle and a sub-image have the same physical size, within tolerance. */
    static boolean sameSize(double rectWUm, double rectHUm, double imageWUm, double imageHUm) {
        return Math.abs(rectWUm - imageWUm) <= TILE_RECT_SIZE_TOLERANCE * imageWUm
                && Math.abs(rectHUm - imageHUm) <= TILE_RECT_SIZE_TOLERANCE * imageHUm;
    }

    /**
     * Sub-image pixels to stage microns: from the stage bounds stamped at stitching when
     * present (they include the stitcher's mirror), else from the recorded offset and half
     * a field of view.
     */
    static AffineTransform subToStage(ProjectImageEntry<BufferedImage> sub, ImageFacts facts) throws Exception {
        AffineTransform fromBounds =
                ImageMetadataManager.buildBoundingBoxPixelToStageTransform(sub, facts.width(), facts.height());
        if (fromBounds != null) return fromBounds;

        double[] fov = ForwardPropagationWorkflow.resolveFovForEntry(sub);
        if (fov == null) {
            String subSource = sub.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
            String active = Context.activeScope();
            if (subSource != null && !subSource.isEmpty() && active != null && !subSource.equals(active)) {
                throw new ForwardPropagationWorkflow.MissingSourceConfigException(
                        sub.getImageName(), subSource, "config_" + subSource + ".yml");
            }
            throw new IllegalStateException("Cannot determine the field of view for sub-image '"
                    + sub.getImageName()
                    + "'. Add 'fov_x_um' / 'fov_y_um' metadata or make sure the active microscope "
                    + "config has the objective and detector of this acquisition.");
        }
        double[] xyOffset = ImageMetadataManager.getXYOffset(sub);
        return new AffineTransform(
                facts.pixelSizeUm(), 0, 0, facts.pixelSizeUm(), xyOffset[0] - fov[0] / 2.0, xyOffset[1] - fov[1] / 2.0);
    }
}
