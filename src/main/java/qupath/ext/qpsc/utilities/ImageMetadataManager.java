package qupath.ext.qpsc.utilities;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.geometry.FlipResolver;
import qupath.ext.qpsc.geometry.LightPathModel;
import qupath.ext.qpsc.geometry.lightpath.LightPathSnapshot;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.lib.common.GeneralTools;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.scripting.QP;

/**
 * ImageMetadataManager
 *
 * <p>Manages metadata for images in multi-sample projects:
 *   - Image collection grouping
 *   - Position offsets
 *   - Flip status tracking
 *   - Sample name management
 *
 * <p>This enables support for multiple samples per project with proper
 * metadata tracking and validation.
 *
 * @author Mike Nelson
 * @since 1.0
 */
public class ImageMetadataManager {
    private static final Logger logger = LoggerFactory.getLogger(ImageMetadataManager.class);

    // Metadata keys - using underscores for consistency with QuPath conventions
    public static final String IMAGE_COLLECTION = "image_collection";
    public static final String XY_OFFSET_X = "xy_offset_x_microns";
    public static final String XY_OFFSET_Y = "xy_offset_y_microns";
    public static final String Z_OFFSET = "z_offset_microns";

    // Optical flip status (flip_x/flip_y) was REMOVED: it was a lossy single-bit
    // proxy for the orientation stack. Per-entry orientation now lives in the
    // light-path metadata block below (LP_* + bakedParity). See ORIENTATION_STACK.md.
    public static final String SAMPLE_NAME = "sample_name";
    public static final String ORIGINAL_IMAGE_ID = "original_image_id";

    // Additional metadata keys for image identification
    public static final String MODALITY = "modality";
    public static final String OBJECTIVE = "objective";
    public static final String ANGLE = "angle";
    public static final String ANNOTATION_NAME = "annotation_name";
    public static final String IMAGE_INDEX = "image_index";
    public static final String BASE_IMAGE = "base_image";

    // Detector that captured this image (per-detector flip, WB lookup, etc.)
    public static final String DETECTOR_ID = "detector_id";

    // Source microscope/scanner that produced this image (e.g. "PPM", "OWS3",
    // "CAMM", "Ocus40"). Required for cross-system alignment workflows: an
    // Ocus40 macro image used as the alignment source must record "Ocus40",
    // and the resulting acquired tiles on PPM must record "PPM" -- otherwise
    // pick-on-one / image-on-another is ambiguous. Source-of-truth is
    // {@code MicroscopeConfigManager.getMicroscopeName()} for acquisitions
    // and the user's MicroscopeSelectionDialog choice for imported macros.
    public static final String SOURCE_MICROSCOPE = "source_microscope";

    // The microscope that PHYSICALLY CAPTURED this image (as distinct from
    // {@link #SOURCE_MICROSCOPE}, which on a sub-image is inherited from the
    // parent macro and names the scanner that produced the original WSI).
    // Used by the Existing Image workflow to gate sub-image acquisitions when
    // a user opens a sub-image on a microscope different from the one that
    // acquired it -- xy_offset is in the acquiring scope's stage frame and
    // is not meaningful on any other scope. Source-of-truth is
    // {@code MicroscopeConfigManager.getMicroscopeName()} at stitch-import
    // time. Macro entries do not carry this field (they were not acquired
    // by any QPSC microscope). Used by the
    // cross-scope-sub-image hard-cancel gate.
    public static final String ACQUIRED_ON_MICROSCOPE = "acquired_on_microscope";

    // White balance mode the acquisition ran with (protocol name: off, camera_awb, simple,
    // per_angle), read from its acquisition command at stitch-import time. Absent when the
    // command did not record one. Informational only; nothing gates on it.
    public static final String WHITE_BALANCE = "white_balance";
    /** Background profile the tiles were flat-field corrected with (informational). */
    public static final String BACKGROUND_PROFILE = "background_profile";

    /** Folder of the BaSiC flat-field profiles an image was corrected with. */
    public static final String FLATFIELD_PROFILE = "flatfield_profile";

    /** LC-PolScope background drift correction the image was acquired with, e.g. "OFF". */
    public static final String BACKGROUND_DRIFT_CORRECTION = "background_drift_correction";

    // Camera field of view at acquisition time (microns). Needed for
    // coordinate propagation when the microscope is not connected.
    public static final String FOV_X_UM = "fov_x_um";
    public static final String FOV_Y_UM = "fov_y_um";

    // Ground-truth source rectangle on the unflipped base entry, in
    // base-pixel coordinates, recorded at acquisition time. Knowing this
    // lets back-propagation place objects exactly inside the region the
    // user originally drew, without depending on alignment / flip /
    // half-FOV math being internally consistent.
    public static final String SOURCE_ROI_X_PX = "source_roi_x_px";
    public static final String SOURCE_ROI_Y_PX = "source_roi_y_px";
    public static final String SOURCE_ROI_W_PX = "source_roi_w_px";
    public static final String SOURCE_ROI_H_PX = "source_roi_h_px";

    // Optional axis-flip flags on the source ROI: if set, the sub_px X (or Y)
    // axis is reversed inside the recorded rectangle. Used when the
    // rectangle was derived from tile detections living on a flipped sibling
    // entry -- the bbox is stored in unflipped-base coords (so it lines up
    // with the entry being written), but the sub-image's pixel layout is
    // mirrored along that axis relative to the rectangle.
    public static final String SOURCE_ROI_FLIP_X = "source_roi_flip_x";
    public static final String SOURCE_ROI_FLIP_Y = "source_roi_flip_y";
    /** Quarter rotation (0/90/180/270) of the frame the source rectangle's flip flags apply in. */
    public static final String SOURCE_ROI_ROTATION_DEG = "source_roi_rotation_deg";

    // Stage bounds of a BoundingBox-acquired stitched image (microns), recorded
    // by StitchingHelper.autoRegisterBoundsTransformIfAvailable. These describe
    // the actual extent of the IMAGE on disk (annotation bounds plus the half-FOV
    // tile-grid overshoot on each side), and are the canonical, self-contained
    // record of where the image lives in stage coordinates. They live on the
    // entry alongside the auto-registered alignment JSON so that Live Viewer
    // Move-to-Centroid works even if the JSON lookup fails (cross-scope guard,
    // restructured directory, legacy file without microscope field, etc.).
    public static final String STAGE_BOUNDS_X1_UM = "stage_bounds_x1_um";
    public static final String STAGE_BOUNDS_Y1_UM = "stage_bounds_y1_um";
    public static final String STAGE_BOUNDS_X2_UM = "stage_bounds_x2_um";
    public static final String STAGE_BOUNDS_Y2_UM = "stage_bounds_y2_um";

    // Stitcher flip flags applied to the pyramid when it was built. Recorded
    // alongside STAGE_BOUNDS_* so the Move-to-Centroid path can rebuild the
    // pixel->stage transform from scratch.
    public static final String STITCHER_FLIP_X = "stitcher_flip_x";
    public static final String STITCHER_FLIP_Y = "stitcher_flip_y";

    // Where this slide's CENTRE actually sits in stage coordinates, measured
    // rather than assumed. Stamped when a per-slide alignment is saved, from that
    // alignment's own transform and the macro it was built against.
    //
    // Exists because a slide sits where it was dropped, not where its holder slot
    // nominally is: the measured landing error on the first alignment point of a
    // multi-slide run was a median 613 um (worst 1507). Anything drawing slides from
    // slot geometry alone is therefore "close but not quite", and never improves as a
    // run collects alignment data.
    //
    // Deliberately two stage-um SCALARS rather than a transform. The frames are
    // unambiguous at the moment of stamping -- the save site holds both the transform
    // and the macro it maps -- so the reasoning happens once, there, and consumers
    // need no frame knowledge at all. The macro CENTRE specifically because it is
    // flip-invariant: (W/2, H/2) is the same point in flipped and unflipped macro
    // space, so this number cannot be corrupted by a flip disagreement.
    public static final String SLIDE_CENTER_STAGE_X_UM = "slide_center_stage_x_um";
    public static final String SLIDE_CENTER_STAGE_Y_UM = "slide_center_stage_y_um";

    // ------------------------------------------------------------------
    // Light-path metadata (the full orientation stack, per entry).
    // Replaces the lossy FLIP_X/FLIP_Y parity bit. Each entry records the
    // factors that were in effect when its pixels were produced, plus the
    // DERIVED net parity baked into those pixels (LP_BAKED_PARITY_*), which is
    // the single value downstream consumers (SIFT, transform frame, back-prop)
    // actually need. slide_insertion is PER-ENTRY here (the physical placement
    // of this slide), distinct from the global per-scope default in
    // LightPathModel's YAML. See ORIENTATION_STACK.md / COORDINATE_TRANSFORMS.md.
    public static final String LP_SCOPE_TYPE = "lp_scope_type";
    public static final String LP_SLIDE_INSERTION = "lp_slide_insertion";
    public static final String LP_OPTICAL_FLIP = "lp_optical_flip";
    public static final String LP_CAMERA_ORIENTATION = "lp_camera_orientation";
    public static final String LP_STAGE_POLARITY = "lp_stage_polarity";
    public static final String LP_MACRO_FLIP_X = "lp_macro_flip_x";
    public static final String LP_MACRO_FLIP_Y = "lp_macro_flip_y";
    public static final String LP_BAKED_PARITY_X = "lp_baked_parity_x";
    public static final String LP_BAKED_PARITY_Y = "lp_baked_parity_y";
    // Quarter-rotation (0/90/180/270) baked into a rotated companion's pixels,
    // relative to the source macro (multi-slide holder mounting). This is the
    // metadata source of truth for the rotation angle -- code reads it here, NOT
    // by parsing the "(rotated N)" token in the entry name (which is retained for
    // user reference only). 0/absent = no rotation.
    public static final String LP_ROTATION_DEG = "lp_rotation_deg";

    // Marks the on-demand corrected companion entry (the "(Camera View)" entry).
    // Set explicitly at creation; never inferred from the entry name.
    public static final String CAMERA_VIEW = "camera_view";

    private static final java.util.regex.Pattern CAMERA_VIEW_ENDING =
            java.util.regex.Pattern.compile("\\s*\\((?:[^()]*\\s)?Camera View\\)$");

    /**
     * The ending of a corrected companion's name: {@code "(PPM Camera View)"}, naming the
     * microscope whose camera it is turned to match, or {@code "(Camera View)"} when the
     * microscope's name is unknown. The flip axes are in metadata, not in the name.
     *
     * @param microscope the microscope name, or null
     */
    public static String cameraViewSuffix(String microscope) {
        return microscope == null || microscope.isBlank() ? "(Camera View)" : "(" + microscope.trim() + " Camera View)";
    }

    /** Whether {@code name} ends with a Camera View ending, with or without a microscope name. */
    public static boolean hasCameraViewSuffix(String name) {
        return name != null && CAMERA_VIEW_ENDING.matcher(name).find();
    }

    /** {@code name} without its Camera View ending (unchanged when it has none). */
    public static String stripCameraViewSuffix(String name) {
        return name == null ? null : CAMERA_VIEW_ENDING.matcher(name).replaceFirst("");
    }

    /**
     * {@code name} with its Camera View ending (if any) replaced by the one for
     * {@code microscope}: the companion name for a base entry, or a reused companion renamed
     * for the microscope now using it.
     */
    public static String cameraViewName(String name, String microscope) {
        return stripCameraViewSuffix(name) + " " + cameraViewSuffix(microscope);
    }

    /** The active microscope's configured name for a Camera View ending, or null when unknown. */
    public static String activeMicroscopeName() {
        try {
            var mgr = qupath.ext.qpsc.config.MicroscopeConfigManager.getInstanceIfAvailable();
            String name = mgr == null ? null : mgr.getMicroscopeName();
            return name == null || name.isBlank() || "Unknown".equals(name) ? null : name;
        } catch (RuntimeException e) {
            logger.debug("No microscope name for the Camera View ending: {}", e.getMessage());
            return null;
        }
    }

    // PPM analysis metadata
    public static final String PPM_CALIBRATION = "ppm_calibration";

    // Multi-slide carrier metadata. Set by the experimental MS-Existing Image
    // workflow when assigning project entries to carrier slot positions; absent
    // for normal single-slide projects.
    public static final String SLIDE_POSITION = "slide_position";
    public static final String SLIDE_CARRIER = "slide_carrier";
    public static final String MS_RUN_ID = "ms_run_id";
    /** Epoch millis at which the slide assignment was stamped; see {@link #getSlideAssignedAt}. */
    public static final String MS_ASSIGNED_AT = "ms_assigned_at";

    /**
     * The collection of another entry that has this entry's {@code base_image}, when that base
     * image was set on the entry before it was stamped and is not the entry's own name: the
     * outputs of one stage-bounds acquisition (angles, channels, derived images) share a base
     * image and so one collection.
     *
     * @return the shared collection number, or null when the entry starts a collection
     */
    static String collectionSharedThroughBaseImage(Project<?> project, ProjectImageEntry<?> entry) {
        if (project == null || entry == null) {
            return null;
        }
        String base = entry.getMetadata().get(BASE_IMAGE);
        if (base == null || base.isEmpty() || base.equals(GeneralTools.stripExtension(entry.getImageName()))) {
            return null;
        }
        for (ProjectImageEntry<?> other : project.getImageList()) {
            if (other == entry || !base.equals(other.getMetadata().get(BASE_IMAGE))) {
                continue;
            }
            String collection = other.getMetadata().get(IMAGE_COLLECTION);
            if (collection != null && !collection.isEmpty()) {
                return collection;
            }
        }
        return null;
    }

    /**
     * Gets the next available image collection number for a project.
     * Scans all existing images to find the highest collection number and returns that + 1.
     *
     * @param project The QuPath project
     * @return The next available collection number (minimum 1)
     */
    public static int getNextImageCollectionNumber(Project<?> project) {
        if (project == null) {
            logger.warn("Project is null, returning collection number 1");
            return 1;
        }

        int maxCollection = 0;

        for (ProjectImageEntry<?> entry : project.getImageList()) {
            Map<String, String> metadata = entry.getMetadata();
            String collectionStr = metadata.get(IMAGE_COLLECTION);
            if (collectionStr != null) {
                try {
                    int collection = Integer.parseInt(collectionStr);
                    maxCollection = Math.max(maxCollection, collection);
                } catch (NumberFormatException e) {
                    logger.warn(
                            "Invalid image_collection value '{}' for entry: {}", collectionStr, entry.getImageName());
                }
            }
        }

        int nextCollection = maxCollection + 1;
        logger.debug("Next image collection number: {}", nextCollection);
        return nextCollection;
    }

    /**
     * Applies comprehensive metadata to a new image entry including all identification fields
     * and the detector that captured the image.
     *
     * @param project The project the entry belongs to; the collection number is taken from
     *     it, never from the GUI's current project (a stitch import may land while the
     *     operator has moved on)
     * @param entry The image entry to apply metadata to
     * @param parentEntry Optional parent entry for collection inheritance
     * @param xOffset X offset from slide corner in microns
     * @param yOffset Y offset from slide corner in microns
     * @param flipX Whether the image has been flipped horizontally
     * @param flipY Whether the image has been flipped vertically
     * @param sampleName The sample name
     * @param modality The imaging modality (e.g., "ppm", "bf")
     * @param objective The objective/magnification (e.g., "20x", "10x")
     * @param angle The angle for multi-angle acquisitions (null if not applicable)
     * @param annotationName The annotation name (null if not applicable)
     * @param imageIndex The image index number
     * @param detectorId The detector that captured this image (null if unknown).
     *                   Stored for per-detector flip lookup in future workflows.
     * @param sourceMicroscope The microscope/scanner that produced this image
     *                   (e.g. "PPM", "OWS3", "Ocus40"). Stored for cross-system
     *                   alignment and downstream pick-on-one/image-on-another
     *                   workflows. {@code null} skips the field.
     */
    public static void applyImageMetadata(
            Project<?> project,
            ProjectImageEntry<?> entry,
            ProjectImageEntry<?> parentEntry,
            double xOffset,
            double yOffset,
            boolean flipX,
            boolean flipY,
            String sampleName,
            String modality,
            String objective,
            String angle,
            String annotationName,
            Integer imageIndex,
            String detectorId,
            String sourceMicroscope) {
        if (entry == null) {
            logger.error("Cannot apply metadata to null entry");
            return;
        }

        Map<String, String> metadata = entry.getMetadata();

        // Determine collection number
        String collectionNumber;
        if (parentEntry != null && parentEntry.getMetadata().get(IMAGE_COLLECTION) != null) {
            // Inherit from parent
            collectionNumber = parentEntry.getMetadata().get(IMAGE_COLLECTION);
            logger.info("Inheriting image_collection {} from parent: {}", collectionNumber, parentEntry.getImageName());
        } else {
            String shared = collectionSharedThroughBaseImage(project, entry);
            if (shared != null) {
                collectionNumber = shared;
                logger.info(
                        "Sharing image_collection {} with the other images of base_image '{}'",
                        collectionNumber,
                        metadata.get(BASE_IMAGE));
            } else {
                // Get next available number from the entry's own project
                collectionNumber = String.valueOf(getNextImageCollectionNumber(project));
                logger.info("Assigning new image_collection: {}", collectionNumber);
            }
        }

        // Determine base_image - inherit from parent chain or set from own name
        String baseImage = null;
        if (parentEntry != null) {
            // First try to inherit from parent's base_image (follows the chain)
            baseImage = parentEntry.getMetadata().get(BASE_IMAGE);
            if (baseImage != null && !baseImage.isEmpty()) {
                logger.info("Inheriting base_image '{}' from parent: {}", baseImage, parentEntry.getImageName());
            } else {
                // Parent doesn't have base_image - use parent's image name as base
                baseImage = GeneralTools.stripExtension(parentEntry.getImageName());
                logger.info("Setting base_image to parent's name: {}", baseImage);
            }
        } else {
            // No parent - check if entry already has base_image set
            baseImage = metadata.get(BASE_IMAGE);
            if (baseImage == null || baseImage.isEmpty()) {
                // Set to this image's own name (stripped of extension)
                baseImage = GeneralTools.stripExtension(entry.getImageName());
                logger.info("Setting base_image to own name: {}", baseImage);
            }
        }

        // Apply all metadata
        metadata.put(IMAGE_COLLECTION, collectionNumber);
        metadata.put(XY_OFFSET_X, String.valueOf(xOffset));
        metadata.put(XY_OFFSET_Y, String.valueOf(yOffset));
        metadata.put(Z_OFFSET, String.valueOf(0.0)); // Z offset stored for voxel support
        // Orientation is not stored as a lossy flip_x/flip_y bit here; the
        // "(Camera View)" companion records the full light path via setLightPath.
        // The flipX/flipY params are retained (vestigial) on this signature only to
        // avoid a wide call-site change; they are intentionally unused.

        if (baseImage != null && !baseImage.isEmpty()) {
            metadata.put(BASE_IMAGE, baseImage);
        }

        if (sampleName != null && !sampleName.isEmpty()) {
            metadata.put(SAMPLE_NAME, sampleName);
        }

        if (modality != null && !modality.isEmpty()) {
            metadata.put(MODALITY, modality);
        }

        if (objective != null && !objective.isEmpty()) {
            metadata.put(OBJECTIVE, objective);
        }

        if (angle != null && !angle.isEmpty()) {
            metadata.put(ANGLE, angle);
        }

        if (annotationName != null && !annotationName.isEmpty()) {
            metadata.put(ANNOTATION_NAME, annotationName);
        }

        if (imageIndex != null) {
            metadata.put(IMAGE_INDEX, String.valueOf(imageIndex));
        }

        if (detectorId != null && !detectorId.isEmpty()) {
            metadata.put(DETECTOR_ID, detectorId);
        }

        if (sourceMicroscope != null && !sourceMicroscope.isEmpty()) {
            metadata.put(SOURCE_MICROSCOPE, sourceMicroscope);
        } else if (parentEntry != null) {
            // If the caller didn't supply a source but the parent image has
            // one, inherit it. Lets a sub-acquisition derived from a parent
            // tile carry the parent's source forward without each call site
            // having to re-resolve it.
            String parentSource = parentEntry.getMetadata().get(SOURCE_MICROSCOPE);
            if (parentSource != null && !parentSource.isEmpty()) {
                metadata.put(SOURCE_MICROSCOPE, parentSource);
            }
        }

        // Store reference to the parent/source image
        if (parentEntry != null) {
            metadata.put(ORIGINAL_IMAGE_ID, parentEntry.getID());
        }

        // Propagate metadata entries that start with the configured prefix from parent
        if (parentEntry != null) {
            propagatePrefixedMetadata(parentEntry, metadata);
        }

        logger.debug(
                "Applied metadata to {}: collection={}, base_image={}, offset=({},{}), flipX={}, flipY={}, sample={}, modality={}, objective={}, angle={}, annotation={}, index={}, detector={}",
                entry.getImageName(),
                collectionNumber,
                baseImage,
                xOffset,
                yOffset,
                flipX,
                flipY,
                sampleName,
                modality,
                objective,
                angle,
                annotationName,
                imageIndex,
                detectorId);
    }

    /**
     * Propagates metadata entries from parent that start with the configured prefix.
     *
     * <p>This allows metadata such as OCR-extracted text fields to be automatically
     * inherited by child images during acquisition workflows. The prefix is configured
     * in Edit > Preferences under "Metadata Propagation Prefix" (default: "OCR").
     *
     * @param parentEntry The parent image entry to copy metadata from
     * @param targetMetadata The target metadata map to copy into
     */
    private static void propagatePrefixedMetadata(
            ProjectImageEntry<?> parentEntry, Map<String, String> targetMetadata) {
        if (parentEntry == null || targetMetadata == null) {
            return;
        }

        String prefix = QPPreferenceDialog.getMetadataPropagationPrefix();
        if (prefix == null || prefix.isEmpty()) {
            logger.debug("Metadata propagation prefix is empty, skipping propagation");
            return;
        }

        Map<String, String> parentMetadata = parentEntry.getMetadata();
        int propagatedCount = 0;

        for (Map.Entry<String, String> entry : parentMetadata.entrySet()) {
            String key = entry.getKey();
            if (key != null && key.startsWith(prefix)) {
                String value = entry.getValue();
                if (value != null && !value.isEmpty()) {
                    targetMetadata.put(key, value);
                    propagatedCount++;
                    logger.debug("Propagated metadata: {} = {}", key, value);
                }
            }
        }

        if (propagatedCount > 0) {
            logger.info(
                    "Propagated {} metadata entries with prefix '{}' from parent: {}",
                    propagatedCount,
                    prefix,
                    parentEntry.getImageName());
        }
    }

    /**
     * Applies metadata to a new image entry based on its parent (if any).
     * If parent exists, inherits the image_collection value.
     * This is a convenience method that calls the full version with null for optional fields.
     *
     * @param entry The image entry to apply metadata to
     * @param parentEntry Optional parent entry for collection inheritance
     * @param xOffset X offset from slide corner in microns
     * @param yOffset Y offset from slide corner in microns
     * @param flipX Whether the image has been flipped horizontally
     * @param flipY Whether the image has been flipped vertically
     * @param sampleName The sample name
     */
    public static void applyImageMetadata(
            Project<?> project,
            ProjectImageEntry<?> entry,
            ProjectImageEntry<?> parentEntry,
            double xOffset,
            double yOffset,
            boolean flipX,
            boolean flipY,
            String sampleName) {
        applyImageMetadata(
                project,
                entry,
                parentEntry,
                xOffset,
                yOffset,
                flipX,
                flipY,
                sampleName,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    /**
     * Validates if an image can be used for acquisition based on flip requirements.
     *
     * @param entry The image entry to validate
     * @return true if valid for acquisition, false otherwise
     */
    public static boolean isValidForAcquisition(ProjectImageEntry<?> entry) {
        if (entry == null) {
            logger.error("Cannot validate null entry");
            return false;
        }

        // Resolve required flip via FlipResolver. Pass null for entry so the resolver does NOT
        // short-circuit to the entry's own metadata (that would make validation tautological);
        // we want the system-expected flip from preset/detector/global pref to compare against.
        boolean requiresFlipX = FlipResolver.resolveFlipX(null, null, null);
        boolean requiresFlipY = FlipResolver.resolveFlipY(null, null, null);

        // If no flipping required, all images are valid
        if (!requiresFlipX && !requiresFlipY) {
            logger.debug("No flip required - image {} is valid", entry.getImageName());
            return true;
        }

        // Check if image is marked as flipped in the required axes
        boolean[] imageParity = bakedParity(entry);
        boolean imageFlipX = imageParity[0];
        boolean imageFlipY = imageParity[1];

        if (requiresFlipX && !imageFlipX) {
            logger.warn("Image {} is not flipped on X but flipX is required in preferences", entry.getImageName());
            return false;
        }

        if (requiresFlipY && !imageFlipY) {
            logger.warn("Image {} is not flipped on Y but flipY is required in preferences", entry.getImageName());
            return false;
        }

        logger.debug(
                "Image {} validation passed (flipX={}, flipY={}, requiresFlipX={}, requiresFlipY={})",
                entry.getImageName(),
                imageFlipX,
                imageFlipY,
                requiresFlipX,
                requiresFlipY);
        return true;
    }

    /**
     * Initializes metadata for all images in a project that don't have it.
     * Ensures all images have proper collection, base_image, and sample metadata.
     *
     * @param project The project to initialize
     */
    public static void initializeProjectMetadata(Project<?> project) {
        if (project == null) {
            logger.warn("Cannot initialize metadata for null project");
            return;
        }

        logger.info(
                "Initializing metadata for project with {} images",
                project.getImageList().size());

        boolean anyChanges = false;

        for (ProjectImageEntry<?> entry : project.getImageList()) {
            Map<String, String> metadata = entry.getMetadata();

            if (metadata.get(IMAGE_COLLECTION) == null) {
                metadata.put(IMAGE_COLLECTION, "1");
                anyChanges = true;
                logger.debug("Initialized image_collection=1 for: {}", entry.getImageName());
            }

            // Initialize base_image if missing - set to image's own name (without extension)
            if (metadata.get(BASE_IMAGE) == null) {
                String baseImage = GeneralTools.stripExtension(entry.getImageName());
                metadata.put(BASE_IMAGE, baseImage);
                anyChanges = true;
                logger.debug("Initialized base_image='{}' for: {}", baseImage, entry.getImageName());
            }

            // Initialize other fields with defaults if missing
            if (metadata.get(XY_OFFSET_X) == null) {
                metadata.put(XY_OFFSET_X, "0.0");
                anyChanges = true;
            }
            if (metadata.get(XY_OFFSET_Y) == null) {
                metadata.put(XY_OFFSET_Y, "0.0");
                anyChanges = true;
            }
        }

        if (anyChanges) {
            try {
                project.syncChanges();
                logger.info("Successfully initialized project metadata");
            } catch (IOException e) {
                logger.error("Failed to sync project after metadata initialization", e);
            }
        }
    }

    /**
     * Gets the image collection number for an entry.
     *
     * @param entry The image entry
     * @return The collection number, or -1 if not set or invalid
     */
    public static int getImageCollection(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return -1;
        }

        String collectionStr = entry.getMetadata().get(IMAGE_COLLECTION);
        if (collectionStr == null) {
            return -1;
        }

        try {
            return Integer.parseInt(collectionStr);
        } catch (NumberFormatException e) {
            logger.warn("Invalid image_collection value: {}", collectionStr);
            return -1;
        }
    }

    /**
     * Gets the XY offset for an image entry.
     *
     * @param entry The image entry
     * @return Array of [x, y] offsets in microns, or [0, 0] if not set
     */
    public static double[] getXYOffset(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return new double[] {0, 0};
        }

        Map<String, String> metadata = entry.getMetadata();
        try {
            double x = Double.parseDouble(metadata.get(XY_OFFSET_X));
            double y = Double.parseDouble(metadata.get(XY_OFFSET_Y));
            return new double[] {x, y};
        } catch (Exception e) {
            logger.debug("Could not parse XY offset for {}: {}", entry.getImageName(), e.getMessage());
            return new double[] {0, 0};
        }
    }

    /**
     * Gets the XYZ offset for an image entry.
     *
     * @param entry The image entry
     * @return Array of [x, y, z] offsets in microns, or [0, 0, 0] if not set
     */
    public static double[] getXYZOffset(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return new double[] {0, 0, 0};
        }

        Map<String, String> metadata = entry.getMetadata();
        try {
            double x = Double.parseDouble(metadata.getOrDefault(XY_OFFSET_X, "0"));
            double y = Double.parseDouble(metadata.getOrDefault(XY_OFFSET_Y, "0"));
            double z = Double.parseDouble(metadata.getOrDefault(Z_OFFSET, "0"));
            return new double[] {x, y, z};
        } catch (Exception e) {
            logger.debug("Could not parse XYZ offset for {}: {}", entry.getImageName(), e.getMessage());
            return new double[] {0, 0, 0};
        }
    }

    /**
     * Stamp a source rectangle with the orientation of the image it was drawn on.
     *
     * <p>The rectangle is in unflipped, unrotated base pixels. The sub-image's own axes are
     * those of the working image it was acquired from, which is the base rotated by
     * {@code rotationDeg} and then mirrored by {@code flipX}/{@code flipY}.
     *
     * @param rotationDeg quarter rotation of the working image (0, 90, 180 or 270)
     * @param flipX mirror applied after the rotation, X axis
     * @param flipY mirror applied after the rotation, Y axis
     */
    public static void setSourceRoiPx(
            ProjectImageEntry<?> entry,
            double x,
            double y,
            double w,
            double h,
            boolean flipX,
            boolean flipY,
            int rotationDeg) {
        if (entry == null) return;
        Map<String, String> meta = entry.getMetadata();
        meta.put(SOURCE_ROI_X_PX, String.valueOf(x));
        meta.put(SOURCE_ROI_Y_PX, String.valueOf(y));
        meta.put(SOURCE_ROI_W_PX, String.valueOf(w));
        meta.put(SOURCE_ROI_H_PX, String.valueOf(h));
        if (flipX) meta.put(SOURCE_ROI_FLIP_X, "1");
        else meta.remove(SOURCE_ROI_FLIP_X);
        if (flipY) meta.put(SOURCE_ROI_FLIP_Y, "1");
        else meta.remove(SOURCE_ROI_FLIP_Y);
        meta.put(SOURCE_ROI_ROTATION_DEG, String.valueOf(((rotationDeg % 360) + 360) % 360));
    }

    /**
     * Rotation stored with the source rectangle.
     *
     * @return 0, 90, 180 or 270; 0 when the stamp has no rotation
     */
    public static int getSourceRoiRotationDeg(ProjectImageEntry<?> entry) {
        if (entry == null) return 0;
        String v = entry.getMetadata().get(SOURCE_ROI_ROTATION_DEG);
        if (v == null) return 0;
        try {
            return ((Integer.parseInt(v.trim()) % 360) + 360) % 360;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Read the optional axis-flip flags stored alongside the source ROI.
     *
     * @return [flipX, flipY], both false when not stamped or absent
     */
    public static boolean[] getSourceRoiFlip(ProjectImageEntry<?> entry) {
        if (entry == null) return new boolean[] {false, false};
        Map<String, String> meta = entry.getMetadata();
        return new boolean[] {"1".equals(meta.get(SOURCE_ROI_FLIP_X)), "1".equals(meta.get(SOURCE_ROI_FLIP_Y))};
    }

    /**
     * Read the source rectangle stamped by {@link #setSourceRoiPx}.
     *
     * @return [x, y, w, h] in base pixels, or null if not stamped (or invalid)
     */
    public static double[] getSourceRoiPx(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        Map<String, String> meta = entry.getMetadata();
        String xs = meta.get(SOURCE_ROI_X_PX);
        String ys = meta.get(SOURCE_ROI_Y_PX);
        String ws = meta.get(SOURCE_ROI_W_PX);
        String hs = meta.get(SOURCE_ROI_H_PX);
        if (xs == null || ys == null || ws == null || hs == null) return null;
        try {
            double w = Double.parseDouble(ws);
            double h = Double.parseDouble(hs);
            if (w <= 0 || h <= 0) return null;
            return new double[] {Double.parseDouble(xs), Double.parseDouble(ys), w, h};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Stamp the BoundingBox stage bounds + stitcher flips on the entry. Records
     * the actual extent of the stitched IMAGE (annotation bounds plus half-FOV
     * overshoot on each side, the same numbers
     * {@code StitchingHelper.autoRegisterBoundsTransformIfAvailable} uses when
     * building the auto-registered alignment). Lets the Live Viewer recompute
     * the pixel->stage transform straight from the entry without depending on
     * the per-slide alignment JSON lookup.
     */
    public static void setBoundingBoxStageBounds(
            ProjectImageEntry<?> entry,
            double x1Um,
            double y1Um,
            double x2Um,
            double y2Um,
            boolean flipX,
            boolean flipY) {
        if (entry == null) return;
        Map<String, String> meta = entry.getMetadata();
        meta.put(STAGE_BOUNDS_X1_UM, String.valueOf(x1Um));
        meta.put(STAGE_BOUNDS_Y1_UM, String.valueOf(y1Um));
        meta.put(STAGE_BOUNDS_X2_UM, String.valueOf(x2Um));
        meta.put(STAGE_BOUNDS_Y2_UM, String.valueOf(y2Um));
        if (flipX) meta.put(STITCHER_FLIP_X, "1");
        else meta.remove(STITCHER_FLIP_X);
        if (flipY) meta.put(STITCHER_FLIP_Y, "1");
        else meta.remove(STITCHER_FLIP_Y);
    }

    /**
     * Read the BoundingBox stage bounds stamped by
     * {@link #setBoundingBoxStageBounds}.
     *
     * @return [x1, y1, x2, y2] in microns, or null if not stamped (or invalid)
     */
    public static double[] getBoundingBoxStageBounds(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        Map<String, String> meta = entry.getMetadata();
        String x1s = meta.get(STAGE_BOUNDS_X1_UM);
        String y1s = meta.get(STAGE_BOUNDS_Y1_UM);
        String x2s = meta.get(STAGE_BOUNDS_X2_UM);
        String y2s = meta.get(STAGE_BOUNDS_Y2_UM);
        if (x1s == null || y1s == null || x2s == null || y2s == null) return null;
        try {
            double x1 = Double.parseDouble(x1s);
            double y1 = Double.parseDouble(y1s);
            double x2 = Double.parseDouble(x2s);
            double y2 = Double.parseDouble(y2s);
            if (x2 <= x1 || y2 <= y1) return null;
            return new double[] {x1, y1, x2, y2};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Record where this slide's macro center actually sits in stage microns.
     *
     * <p>Call this from a per-slide alignment save site, passing that alignment's own
     * transform together with the dimensions of the pixel frame it maps FROM. See
     * {@link #SLIDE_CENTER_STAGE_X_UM} for why the result is stored as two scalars.
     *
     * <p>Getting that frame wrong is the easy mistake here, and it is silent: a slide
     * alignment saved with {@code pixelFrame="macro"} is NOT in the macro thumbnail's
     * frame -- "macro" names the whole-slide ENTRY, and the transform maps that entry's
     * FULL-RESOLUTION pixels. Feeding it thumbnail dimensions yields a plausible-looking
     * stage point that is wrong by the pyramid's downsample factor. Pass the same
     * width/height the transform was fitted against, normally the entry server's.
     *
     * @param entry        the slide's entry
     * @param imageToStage the alignment transform, image pixels to stage microns
     * @param imageWidth   width of the pixel frame that transform maps FROM
     * @param imageHeight  height of that frame
     */
    public static void setSlideCenterStageXY(
            ProjectImageEntry<?> entry, java.awt.geom.AffineTransform imageToStage, int imageWidth, int imageHeight) {
        if (entry == null || imageToStage == null || imageWidth <= 0 || imageHeight <= 0) {
            return;
        }
        java.awt.geom.Point2D centre =
                imageToStage.transform(new java.awt.geom.Point2D.Double(imageWidth / 2.0, imageHeight / 2.0), null);
        Map<String, String> meta = entry.getMetadata();
        meta.put(SLIDE_CENTER_STAGE_X_UM, String.valueOf(centre.getX()));
        meta.put(SLIDE_CENTER_STAGE_Y_UM, String.valueOf(centre.getY()));
    }

    /**
     * Where this slide's macro center sits in stage microns, or null when no alignment
     * has measured it yet.
     *
     * @return {@code [stageXUm, stageYUm]}, or null
     */
    public static double[] getSlideCenterStageXY(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        Map<String, String> meta = entry.getMetadata();
        String xs = meta.get(SLIDE_CENTER_STAGE_X_UM);
        String ys = meta.get(SLIDE_CENTER_STAGE_Y_UM);
        if (xs == null || ys == null) return null;
        try {
            double x = Double.parseDouble(xs);
            double y = Double.parseDouble(ys);
            if (!Double.isFinite(x) || !Double.isFinite(y)) return null;
            return new double[] {x, y};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Read the stitcher flip flags stamped by {@link #setBoundingBoxStageBounds}.
     *
     * @return [flipX, flipY], both false when not stamped
     */
    public static boolean[] getStitcherFlips(ProjectImageEntry<?> entry) {
        if (entry == null) return new boolean[] {false, false};
        Map<String, String> meta = entry.getMetadata();
        return new boolean[] {"1".equals(meta.get(STITCHER_FLIP_X)), "1".equals(meta.get(STITCHER_FLIP_Y))};
    }

    /**
     * Build the pixel-to-stage AffineTransform for a BoundingBox-acquired entry
     * from its stamped per-entry metadata (stage bounds + stitcher flips).
     *
     * <p>This is the same linear map that the Live Viewer's "Go to Centroid"
     * derives from {@link #getBoundingBoxStageBounds} and
     * {@link #getStitcherFlips} -- treating the image's full pixel extent as
     * covering the stamped stage rectangle, with stitcher flips choosing which
     * stage corner the (0,0) pixel maps to. Returns null when the entry has
     * no bounding-box metadata, when widthPx or heightPx is non-positive, or
     * when the stamped bounds are degenerate.
     *
     * <p>Lets the workflow use a slide-derived alignment for QPSC-acquired
     * images even when the per-slide alignment JSON was never written (e.g.
     * acquisitions made before auto-register existed). The transform produced
     * matches the one Go-to-Centroid already uses, so single-tile or no-
     * refinement acquisitions on this entry land where the dot was clicked.
     */
    public static java.awt.geom.AffineTransform buildBoundingBoxPixelToStageTransform(
            ProjectImageEntry<?> entry, int widthPx, int heightPx) {
        if (entry == null || widthPx <= 0 || heightPx <= 0) return null;
        double[] bounds = getBoundingBoxStageBounds(entry);
        if (bounds == null) return null;
        boolean[] flips = getStitcherFlips(entry);
        double imgX1 = bounds[0];
        double imgY1 = bounds[1];
        double imgX2 = bounds[2];
        double imgY2 = bounds[3];
        boolean flipX = flips[0];
        boolean flipY = flips[1];
        double originX = flipX ? imgX2 : imgX1;
        double originY = flipY ? imgY2 : imgY1;
        double scaleX = (flipX ? -1.0 : 1.0) * (imgX2 - imgX1) / widthPx;
        double scaleY = (flipY ? -1.0 : 1.0) * (imgY2 - imgY1) / heightPx;
        // AffineTransform(m00, m10, m01, m11, m02, m12)
        return new java.awt.geom.AffineTransform(scaleX, 0.0, 0.0, scaleY, originX, originY);
    }

    /**
     * Gets the Z offset for an image entry.
     *
     * @param entry The image entry
     * @return Z offset in microns, or 0.0 if not set
     */
    public static double getZOffset(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return 0.0;
        }
        try {
            String val = entry.getMetadata().get(Z_OFFSET);
            return val != null ? Double.parseDouble(val) : 0.0;
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    // isFlippedX/isFlippedY/isFlipped were removed: orientation parity now lives in
    // the light-path metadata. Use bakedParity(entry) for the net parity baked into
    // an entry's pixels.

    // ------------------------------------------------------------------
    // Light-path metadata API (the successor to FLIP_X/FLIP_Y).
    // ------------------------------------------------------------------

    /**
     * Stamp the full light-path snapshot onto an entry. Flags are written as
     * {@code "1"} / removed, matching {@link #setBoundingBoxStageBounds}. Callers
     * are responsible for {@code project.syncChanges()} afterward.
     */
    public static void setLightPath(ProjectImageEntry<?> entry, LightPathSnapshot lp) {
        if (entry == null || lp == null) return;
        Map<String, String> meta = entry.getMetadata();
        putOrRemove(meta, LP_SCOPE_TYPE, lp.scopeType());
        putOrRemove(meta, LP_SLIDE_INSERTION, lp.slideInsertion());
        putOrRemove(meta, LP_OPTICAL_FLIP, lp.opticalFlip());
        putOrRemove(meta, LP_CAMERA_ORIENTATION, lp.cameraOrientation());
        putOrRemove(meta, LP_STAGE_POLARITY, lp.stagePolarity());
        putFlag(meta, LP_MACRO_FLIP_X, lp.macroFlipX());
        putFlag(meta, LP_MACRO_FLIP_Y, lp.macroFlipY());
        putFlag(meta, LP_BAKED_PARITY_X, lp.bakedParityX());
        putFlag(meta, LP_BAKED_PARITY_Y, lp.bakedParityY());
    }

    /**
     * Read the light-path snapshot from an entry. Returns null when the entry has
     * no light-path metadata (an unstamped raw base). Missing string fields come
     * back null; missing flags come back false.
     */
    public static LightPathSnapshot getLightPath(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        Map<String, String> meta = entry.getMetadata();
        if (!meta.containsKey(LP_SCOPE_TYPE)
                && !meta.containsKey(LP_SLIDE_INSERTION)
                && !meta.containsKey(LP_BAKED_PARITY_X)
                && !meta.containsKey(LP_BAKED_PARITY_Y)) {
            return null;
        }
        return new LightPathSnapshot(
                meta.get(LP_SCOPE_TYPE),
                meta.get(LP_SLIDE_INSERTION),
                meta.get(LP_OPTICAL_FLIP),
                meta.get(LP_CAMERA_ORIENTATION),
                meta.get(LP_STAGE_POLARITY),
                meta.get(DETECTOR_ID),
                "1".equals(meta.get(LP_MACRO_FLIP_X)),
                "1".equals(meta.get(LP_MACRO_FLIP_Y)),
                "1".equals(meta.get(LP_BAKED_PARITY_X)),
                "1".equals(meta.get(LP_BAKED_PARITY_Y)));
    }

    /**
     * The net per-axis mirror parity baked into an entry's pixels, relative to the
     * raw source-scanner macro frame. This is the direct replacement for
     * {@link #isFlippedX}/{@link #isFlippedY}: an unstamped raw base returns
     * {@code {false, false}}; the "(Camera View)" companion returns the parity it
     * was baked with.
     *
     * @return {@code {flipX, flipY}}
     */
    public static boolean[] bakedParity(ProjectImageEntry<?> entry) {
        if (entry == null) return new boolean[] {false, false};
        Map<String, String> meta = entry.getMetadata();
        return new boolean[] {"1".equals(meta.get(LP_BAKED_PARITY_X)), "1".equals(meta.get(LP_BAKED_PARITY_Y))};
    }

    /**
     * The per-slide physical placement of this entry's slide: {@code "A"}
     * (label-left / as-scanned, identity) or {@code "B"} (label-right, 180).
     * Defaults to {@code "A"} when unset.
     */
    public static String getSlideInsertion(ProjectImageEntry<?> entry) {
        if (entry == null) return LightPathModel.INSERT_A;
        String v = entry.getMetadata().get(LP_SLIDE_INSERTION);
        return (v == null || v.isBlank()) ? LightPathModel.INSERT_A : v;
    }

    /**
     * Set the per-slide placement. Caller is responsible for
     * {@code project.syncChanges()}.
     */
    public static void setSlideInsertion(ProjectImageEntry<?> entry, String insertion) {
        if (entry == null) return;
        putOrRemove(entry.getMetadata(), LP_SLIDE_INSERTION, insertion);
    }

    /** True if this entry is the on-demand corrected "(Camera View)" companion. */
    public static boolean isCameraView(ProjectImageEntry<?> entry) {
        return entry != null && "1".equals(entry.getMetadata().get(CAMERA_VIEW));
    }

    /** Mark (or unmark) an entry as the "(Camera View)" companion. */
    public static void setCameraView(ProjectImageEntry<?> entry, boolean cameraView) {
        if (entry == null) return;
        putFlag(entry.getMetadata(), CAMERA_VIEW, cameraView);
    }

    /**
     * The quarter-rotation (0/90/180/270) baked into this entry's pixels relative to
     * its source macro. Read from {@link #LP_ROTATION_DEG} metadata -- NOT by parsing
     * the entry name. Returns 0 when unset or unparseable.
     */
    public static int getRotationDeg(ProjectImageEntry<?> entry) {
        if (entry == null) return 0;
        String v = entry.getMetadata().get(LP_ROTATION_DEG);
        if (v == null || v.isBlank()) return 0;
        try {
            return ((Integer.parseInt(v.trim()) % 360) + 360) % 360;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Record the baked quarter-rotation. Caller is responsible for
     * {@code project.syncChanges()}. A value of 0 removes the key.
     */
    public static void setRotationDeg(ProjectImageEntry<?> entry, int deg) {
        if (entry == null) return;
        int norm = ((deg % 360) + 360) % 360;
        Map<String, String> meta = entry.getMetadata();
        if (norm == 0) {
            meta.remove(LP_ROTATION_DEG);
        } else {
            meta.put(LP_ROTATION_DEG, String.valueOf(norm));
        }
    }

    private static void putFlag(Map<String, String> meta, String key, boolean value) {
        if (value) meta.put(key, "1");
        else meta.remove(key);
    }

    private static void putOrRemove(Map<String, String> meta, String key, String value) {
        if (value == null || value.isBlank()) meta.remove(key);
        else meta.put(key, value);
    }

    /**
     * Gets the detector ID that captured this image.
     *
     * @param entry The image entry
     * @return The detector ID (e.g., "LOCI_DETECTOR_JAI_001"), or null if not set
     */
    public static String getDetectorId(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        return entry.getMetadata().get(DETECTOR_ID);
    }

    /**
     * Gets the microscope that physically captured this image, distinct from
     * {@link #getSourceMicroscope}. Returns {@code null} for entries that
     * predate the {@link #ACQUIRED_ON_MICROSCOPE} field (set on every
     * sub-image stitch-import) and for imported macros
     * (which weren't acquired by a QPSC microscope).
     *
     * @param entry The image entry
     * @return The acquiring microscope name (e.g., "PPM", "OWS3"), or null if not set
     */
    public static String getAcquiredOnMicroscope(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        return entry.getMetadata().get(ACQUIRED_ON_MICROSCOPE);
    }

    /**
     * Stamps the acquiring microscope on a sub-image entry. Called from the
     * stitch-import sites in {@code StitchingHelper} after the entry is
     * added to the project; lets the Existing Image workflow refuse
     * cross-scope sub-image acquisition before any stage motion. A null or
     * empty {@code microscopeName} clears the field.
     */
    /**
     * Records the white balance mode an entry was acquired with; null or empty removes the key
     * (a mode that was not recorded is not an error).
     */
    /**
     * Records the background profile an entry's tiles were corrected with (the {@code --bg-profile}
     * of its acquisition); null or empty removes the key (an acquisition without one is not an error).
     */
    public static void setBackgroundProfile(ProjectImageEntry<?> entry, String profileId) {
        if (entry == null) return;
        if (profileId == null || profileId.isEmpty()) {
            entry.getMetadata().remove(BACKGROUND_PROFILE);
            return;
        }
        entry.getMetadata().put(BACKGROUND_PROFILE, profileId);
    }

    /** Records the BaSiC profile folder an image was corrected with; null or empty removes it. */
    public static void setFlatfieldProfile(ProjectImageEntry<?> entry, String folder) {
        if (entry == null) return;
        if (folder == null || folder.isEmpty()) {
            entry.getMetadata().remove(FLATFIELD_PROFILE);
            return;
        }
        entry.getMetadata().put(FLATFIELD_PROFILE, folder);
    }

    /** Records the background drift correction an image was acquired with; null or empty removes it. */
    public static void setBackgroundDriftCorrection(ProjectImageEntry<?> entry, String setting) {
        if (entry == null) return;
        if (setting == null || setting.isEmpty()) {
            entry.getMetadata().remove(BACKGROUND_DRIFT_CORRECTION);
            return;
        }
        entry.getMetadata().put(BACKGROUND_DRIFT_CORRECTION, setting);
    }

    /** The background profile recorded at import, or null. */
    public static String getBackgroundProfile(ProjectImageEntry<?> entry) {
        return entry == null ? null : entry.getMetadata().get(BACKGROUND_PROFILE);
    }

    public static void setWhiteBalance(ProjectImageEntry<?> entry, String wbMode) {
        if (entry == null) return;
        if (wbMode == null || wbMode.isEmpty()) {
            entry.getMetadata().remove(WHITE_BALANCE);
            return;
        }
        entry.getMetadata().put(WHITE_BALANCE, wbMode);
    }

    public static void setAcquiredOnMicroscope(ProjectImageEntry<?> entry, String microscopeName) {
        if (entry == null) return;
        if (microscopeName == null || microscopeName.isEmpty()) {
            entry.getMetadata().remove(ACQUIRED_ON_MICROSCOPE);
            return;
        }
        entry.getMetadata().put(ACQUIRED_ON_MICROSCOPE, microscopeName);
    }

    /**
     * Gets the source microscope/scanner that produced this image. See the
     * {@link #SOURCE_MICROSCOPE} field doc for the distinction from
     * {@link #getAcquiredOnMicroscope}.
     *
     * @param entry The image entry
     * @return The source microscope name, or null if not set
     */
    public static String getSourceMicroscope(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        return entry.getMetadata().get(SOURCE_MICROSCOPE);
    }

    /**
     * Gets the sample name from an image entry.
     *
     * @param entry The image entry
     * @return The sample name, or null if not set
     */
    public static String getSampleName(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return null;
        }

        return entry.getMetadata().get(SAMPLE_NAME);
    }

    /**
     * Gets the original image ID for a flipped duplicate.
     *
     * @param entry The image entry
     * @return The original image ID, or null if not a flipped duplicate
     */
    public static String getOriginalImageId(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return null;
        }

        return entry.getMetadata().get(ORIGINAL_IMAGE_ID);
    }

    /**
     * Whether this entry is a QPSC sub-acquisition: an image acquired from a region of another
     * one, which knows its own stage position (a non-zero xy_offset) and whose base_image names
     * a different image. Such an image is targeted from that position, with no slide alignment.
     */
    public static boolean isSubAcquisition(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return false;
        }
        double[] offset = getXYOffset(entry);
        if (offset[0] == 0 && offset[1] == 0) {
            return false;
        }
        String baseImage = getBaseImage(entry);
        if (baseImage == null || baseImage.isEmpty()) {
            return false;
        }
        return !baseImage.equals(GeneralTools.stripExtension(entry.getImageName()));
    }

    /**
     * Gets the base image name from an image entry.
     *
     * <p>The base image is the original source image from which this image
     * (and any intermediate images) was derived. This value is inherited
     * through the parent chain and remains consistent across all derived
     * images (flipped duplicates, stitched acquisitions, sub-acquisitions).
     *
     * @param entry The image entry
     * @return The base image name, or null if not set
     */
    public static String getBaseImage(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return null;
        }

        return entry.getMetadata().get(BASE_IMAGE);
    }

    /**
     * Returns every base-like sibling of the given base image -- the unflipped
     * original plus any flipped duplicates ({@code (flipped X)}, {@code (flipped Y)},
     * {@code (flipped XY)}). Sub-acquisition entries (acquisition tiles, regions)
     * are filtered out.
     *
     * <p>An entry qualifies as a base-like sibling if either:
     * <ul>
     *   <li>its {@code base_image} metadata equals {@code baseName} AND its
     *       stripped image name equals {@code baseName} OR matches the
     *       {@code <baseName>.<ext>} or {@code <baseName>.<ext> (flipped ...)} pattern;</li>
     *   <li>its stripped image name equals {@code baseName} (legacy entries
     *       lacking {@code base_image} metadata).</li>
     * </ul>
     *
     * @param project the QuPath project; null returns an empty list
     * @param baseName the base image name (without extension) to match against
     * @return list of sibling entries (may be empty); ordering follows project order
     */
    public static List<ProjectImageEntry<BufferedImage>> getSiblingsByBaseImage(
            Project<BufferedImage> project, String baseName) {
        if (project == null || baseName == null || baseName.isEmpty()) {
            return Collections.emptyList();
        }

        List<ProjectImageEntry<BufferedImage>> siblings = new ArrayList<>();
        for (ProjectImageEntry<BufferedImage> entry : project.getImageList()) {
            String imageName = entry.getImageName();
            if (imageName == null) continue;
            String entryStripped = GeneralTools.stripExtension(imageName);
            String rawBase = getBaseImage(entry);

            String effectiveBase = (rawBase != null && !rawBase.isEmpty()) ? rawBase : entryStripped;
            if (!baseName.equals(effectiveBase)) continue;

            // Filter out sub-acquisitions: keep only entries whose stripped name
            // is exactly baseName (the original SVS) or starts with baseName and
            // contains "(flipped" (e.g. "MetroHealth_142.svs (flipped X)" strips
            // to "MetroHealth_142.svs (flipped X)").
            boolean isBaseVariant = entryStripped.equals(baseName)
                    || imageName.startsWith(baseName + ".")
                    || (imageName.startsWith(baseName) && isCameraView(entry));
            if (!isBaseVariant) continue;

            siblings.add(entry);
        }

        if (logger.isInfoEnabled()) {
            String list = siblings.stream()
                    .map(ProjectImageEntry::getImageName)
                    .reduce((a, b) -> a + ", " + b)
                    .orElse("(none)");
            logger.info("getSiblingsByBaseImage('{}'): {} sibling(s) -> {}", baseName, siblings.size(), list);
        }
        return siblings;
    }

    /**
     * Returns the unique base-like sibling of {@code baseName} whose
     * {@code FLIP_X}/{@code FLIP_Y} metadata matches {@code flipX}/{@code flipY}.
     *
     * <p>Falls back to a name-pattern match for legacy entries that lack flip
     * metadata: an entry named {@code "<base>.svs"} is treated as
     * {@code (false, false)}; {@code "<base>.svs (flipped X)"} as
     * {@code (true, false)}; etc.
     *
     * @param project the QuPath project
     * @param baseName the base image name (without extension)
     * @param flipX desired flip-X state
     * @param flipY desired flip-Y state
     * @return matching entry, or null if none exists
     */
    public static ProjectImageEntry<BufferedImage> findSiblingWithFlip(
            Project<BufferedImage> project, String baseName, boolean flipX, boolean flipY) {
        for (ProjectImageEntry<BufferedImage> entry : getSiblingsByBaseImage(project, baseName)) {
            // A base carries no baked flip; the "(Camera View)" companion records its
            // parity in bakedParity (LP_BAKED_PARITY_*).
            boolean[] p = isCameraView(entry) ? bakedParity(entry) : new boolean[] {false, false};
            if (p[0] == flipX && p[1] == flipY) {
                return entry;
            }
        }
        return null;
    }

    /**
     * Checks if an entry belongs to a specific image collection.
     *
     * @param entry The image entry to check
     * @param collectionNumber The collection number to compare against
     * @return true if the entry belongs to the specified collection
     */
    public static boolean isInCollection(ProjectImageEntry<?> entry, int collectionNumber) {
        return getImageCollection(entry) == collectionNumber;
    }

    /**
     * Gets all metadata as an unmodifiable map.
     *
     * @param entry The image entry
     * @return Unmodifiable map of all metadata, or empty map if entry is null
     */
    public static Map<String, String> getAllMetadata(ProjectImageEntry<?> entry) {
        if (entry == null) {
            return Collections.emptyMap();
        }

        return Collections.unmodifiableMap(entry.getMetadata());
    }

    /**
     * Updates a single metadata value.
     *
     * @param entry The image entry to update
     * @param key The metadata key
     * @param value The value to set
     * @param syncProject Whether to sync project changes immediately
     */
    public static void updateMetadataValue(ProjectImageEntry<?> entry, String key, String value, boolean syncProject) {
        if (entry == null || key == null) {
            logger.warn("Cannot update metadata with null entry or key");
            return;
        }

        entry.getMetadata().put(key, value);
        logger.debug("Updated metadata for {}: {} = {}", entry.getImageName(), key, value);

        if (syncProject) {
            Project<?> project = QP.getProject();
            if (project != null) {
                try {
                    project.syncChanges();
                } catch (IOException e) {
                    logger.error("Failed to sync project after metadata update", e);
                }
            }
        }
    }

    /**
     * Gets the PPM calibration path stored in this image's metadata.
     *
     * @param entry The image entry
     * @return The calibration file path, or null if not set
     */
    public static String getPPMCalibration(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        String path = entry.getMetadata().get(PPM_CALIBRATION);
        return (path != null && !path.isEmpty()) ? path : null;
    }

    /**
     * Sets the PPM calibration path on an image entry.
     *
     * @param entry The image entry
     * @param calibrationPath Absolute path to the .npz calibration file
     * @param syncProject Whether to sync project changes immediately
     */
    public static void setPPMCalibration(ProjectImageEntry<?> entry, String calibrationPath, boolean syncProject) {
        updateMetadataValue(entry, PPM_CALIBRATION, calibrationPath, syncProject);
    }

    /**
     * Stamps the given calibration path onto all PPM images in the specified
     * collection that do not already have a calibration set.
     *
     * @param project The QuPath project
     * @param collection The image collection number
     * @param calibrationPath The calibration file path to stamp
     * @return Number of images updated
     */
    public static int stampCalibrationOnCollection(Project<?> project, int collection, String calibrationPath) {
        if (project == null || calibrationPath == null || calibrationPath.isEmpty()) {
            return 0;
        }

        int updated = 0;
        for (ProjectImageEntry<?> entry : project.getImageList()) {
            if (getImageCollection(entry) != collection) continue;

            String modality = entry.getMetadata().get(MODALITY);
            if (!qupath.ext.qpsc.modality.ModalityRegistry.getHandler(modality).usesRotationStage()) continue;

            String existing = entry.getMetadata().get(PPM_CALIBRATION);
            if (existing == null || existing.isEmpty()) {
                entry.getMetadata().put(PPM_CALIBRATION, calibrationPath);
                updated++;
            }
        }

        if (updated > 0) {
            try {
                project.syncChanges();
                logger.info("Stamped calibration on {} PPM images in collection {}", updated, collection);
            } catch (IOException e) {
                logger.error("Failed to sync project after stamping calibration", e);
            }
        }

        return updated;
    }

    // ========== Multi-slide carrier metadata ==========

    /**
     * Returns the assigned slide-carrier slot position for the given entry, or
     * {@code -1} when no slide_position metadata is present.
     */
    public static int getSlidePosition(ProjectImageEntry<?> entry) {
        if (entry == null) return -1;
        String raw = entry.getMetadata().get(SLIDE_POSITION);
        if (raw == null || raw.isEmpty()) return -1;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            logger.warn("Invalid slide_position metadata '{}'", raw);
            return -1;
        }
    }

    /**
     * Records the slide carrier slot position, carrier id, and MS run id on the
     * given entry. Caller is responsible for calling {@link Project#syncChanges()}.
     */
    public static void setSlideAssignment(ProjectImageEntry<?> entry, int position, String carrierId, String msRunId) {
        if (entry == null) return;
        Map<String, String> md = entry.getMetadata();
        md.put(SLIDE_POSITION, Integer.toString(position));
        if (carrierId != null && !carrierId.isEmpty()) {
            md.put(SLIDE_CARRIER, carrierId);
        }
        if (msRunId != null && !msRunId.isEmpty()) {
            md.put(MS_RUN_ID, msRunId);
        }
        // When the assignment was made, so a later dialog can tell WHICH carrier was used
        // most recently. ms_run_id cannot answer that -- it is a random UUID, deliberately
        // unordered -- and assignments for different carriers coexist, because clearing on a
        // new run only touches the carrier being re-assigned.
        md.put(MS_ASSIGNED_AT, Long.toString(System.currentTimeMillis()));
    }

    /**
     * When this entry's slide assignment was stamped, in epoch millis, or {@code 0} when it
     * carries no timestamp (assigned before the field existed, or not assigned at all).
     */
    public static long getSlideAssignedAt(ProjectImageEntry<?> entry) {
        if (entry == null) return 0L;
        String raw = entry.getMetadata().get(MS_ASSIGNED_AT);
        if (raw == null || raw.isEmpty()) return 0L;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            logger.warn("Invalid ms_assigned_at metadata '{}'", raw);
            return 0L;
        }
    }

    /** Returns the slide-carrier id this entry was assigned to, or null. */
    public static String getSlideCarrier(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        return entry.getMetadata().get(SLIDE_CARRIER);
    }

    /** Returns the MS run id for this entry, or null. */
    public static String getMsRunId(ProjectImageEntry<?> entry) {
        if (entry == null) return null;
        return entry.getMetadata().get(MS_RUN_ID);
    }

    /**
     * Removes all slide-assignment metadata ({@code slide_position},
     * {@code slide_carrier}, {@code ms_run_id}) from the entry. Used before
     * stamping a new multi-slide run so an entry left over from an earlier run
     * cannot keep a stale {@code slide_position} that would win the assignment
     * dialog's first-match pre-fill over the current run's pick. Caller is
     * responsible for calling {@link Project#syncChanges()}.
     */
    public static void clearSlideAssignment(ProjectImageEntry<?> entry) {
        if (entry == null) return;
        Map<String, String> md = entry.getMetadata();
        md.remove(SLIDE_POSITION);
        md.remove(SLIDE_CARRIER);
        md.remove(MS_RUN_ID);
        md.remove(MS_ASSIGNED_AT);
    }
}
