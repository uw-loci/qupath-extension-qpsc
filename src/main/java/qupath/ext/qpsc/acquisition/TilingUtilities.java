package qupath.ext.qpsc.acquisition;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.geometry.StagePolarity;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;
import qupath.lib.roi.interfaces.ROI;
import qupath.lib.scripting.QP;

/**
 * Utilities for creating tile configurations for microscope acquisition.
 * <p>
 * This class provides a unified interface for generating tiling patterns for both
 * bounding box-based and annotation-based acquisition workflows. It handles:
 * <ul>
 *   <li>Grid calculation with configurable overlap</li>
 *   <li>Axis inversion for stage coordinate systems</li>
 *   <li>Serpentine/snake patterns for efficient stage movement</li>
 *   <li>QuPath detection object creation for visualization</li>
 *   <li>TileConfiguration.txt generation for downstream processing</li>
 * </ul>
 *
 * @since 0.2.1
 */
public class TilingUtilities {
    private static final Logger logger = LoggerFactory.getLogger(TilingUtilities.class);

    /**
     * A rectangular grid of tiles.
     *
     * @param startX the left edge of the first tile
     * @param startY the top edge of the first tile
     * @param cols   columns of tiles
     * @param rows   rows of tiles
     */
    public record TileGrid(double startX, double startY, int cols, int rows) {}

    /**
     * Main entry point for tile generation.
     * <p>
     * Analyzes the provided {@link TilingRequest} and delegates to the appropriate
     * tiling strategy based on whether a bounding box or annotations are provided.
     *
     * @param request the tiling parameters and region specification
     * @throws IllegalArgumentException if neither bounding box nor annotations are provided
     * @throws IOException if unable to create directories or write configuration files
     */
    public static void createTiles(TilingRequest request) throws IOException {
        logger.info("Starting tile creation for modality: {}", request.getModalityName());

        if (request.hasBoundingBox()) {
            logger.info("Creating tiles for bounding box");
            processBoundingBoxTilingRequest(request);
        } else if (request.hasAnnotations()) {
            logger.info(
                    "Creating tiles for {} annotations",
                    request.getAnnotations().size());
            processAnnotationTilingRequest(request);
        } else {
            throw new IllegalArgumentException("Must provide either bounding box or annotations");
        }

        logger.info("Tile creation completed");
    }

    /**
     * Creates tiles for a single rectangular bounding box region.
     * <p>
     * The tiles are generated in a grid pattern covering the specified bounding box,
     * with the configuration written to {@code outputFolder/bounds/TileConfiguration.txt}.
     *
     * @param request the tiling parameters including the bounding box
     * @throws IOException if unable to create directories or write configuration
     */
    private static void processBoundingBoxTilingRequest(TilingRequest request) throws IOException {
        // Note: axis inversion is NOT applied to the bounding box here.
        // The set of tile positions is geometrically determined by the
        // bounding box alone; only the serpentine iteration order depends
        // on StagePolarity (see processTileGridRequest). Reversing minX/maxX
        // would double-count the inversion and produce incorrect positions.
        TileGrid grid = boundingBoxGrid(
                request.getBoundingBox(),
                request.getFrameWidth(),
                request.getFrameHeight(),
                request.getOverlapPercent());

        // Create output directory and configuration path
        Path boundsDir = Paths.get(request.getOutputFolder(), "bounds");
        Files.createDirectories(boundsDir);
        String configPath = boundsDir.resolve("TileConfiguration.txt").toString();

        logger.info(
                "Creating bounding box tiles: start=({}, {}), {} x {} tiles",
                grid.startX(),
                grid.startY(),
                grid.cols(),
                grid.rows());

        // Generate the tile grid
        processTileGridRequest(grid, request, configPath, null, null);
    }

    /**
     * The tiles for a bounding box, in the box's units.
     *
     * <p>A box that needs more than one tile along an axis is expanded by half a frame on each
     * side of that axis, so the first tile is centered on the box's edge. One that fits inside a
     * frame along an axis needs no margin there: it gets one tile, centered on the box. Otherwise
     * a 1 um x 1 um box would take 2 x 2 tiles.
     *
     * <p>The tiler, the Bounded Acquisition tile count and the MicroManager export all read this,
     * so the count shown before a run is the count acquired.
     *
     * @param box            the region to cover
     * @param frameWidth     camera field width, in the box's units
     * @param frameHeight    camera field height, in the box's units
     * @param overlapPercent tile overlap
     * @return the grid
     */
    public static TileGrid boundingBoxGrid(
            BoundingBox box, double frameWidth, double frameHeight, double overlapPercent) {
        double overlapFraction = overlapPercent / 100.0;
        double width = box.getMaxX() - box.getMinX();
        double height = box.getMaxY() - box.getMinY();
        boolean oneColumn = width <= frameWidth;
        boolean oneRow = height <= frameHeight;
        return new TileGrid(
                oneColumn ? (box.getMinX() + box.getMaxX() - frameWidth) / 2.0 : box.getMinX() - frameWidth / 2.0,
                oneRow ? (box.getMinY() + box.getMaxY() - frameHeight) / 2.0 : box.getMinY() - frameHeight / 2.0,
                oneColumn ? 1 : tilesToCover(width + frameWidth, frameWidth * (1 - overlapFraction)),
                oneRow ? 1 : tilesToCover(height + frameHeight, frameHeight * (1 - overlapFraction)));
    }

    /**
     * The grid an annotation is tiled with: its bounding box, padded by half a frame on every side
     * when {@code addBuffer} (as both acquisition paths do), so edge tiles are centered on the
     * annotation's edge. The tiler then keeps only the tiles that {@link #tileTouches} the shape.
     * Frame sizes are in the ROI's units.
     */
    static TileGrid annotationGrid(
            ROI roi, double frameWidth, double frameHeight, double overlapPercent, boolean addBuffer) {
        double x = roi.getBoundsX();
        double y = roi.getBoundsY();
        double w = roi.getBoundsWidth();
        double h = roi.getBoundsHeight();
        if (addBuffer) {
            x -= frameWidth / 2.0;
            y -= frameHeight / 2.0;
            w += frameWidth;
            h += frameHeight;
        }
        double overlapFraction = overlapPercent / 100.0;
        return new TileGrid(
                x,
                y,
                tilesToCover(w, frameWidth * (1 - overlapFraction)),
                tilesToCover(h, frameHeight * (1 - overlapFraction)));
    }

    /**
     * The tiles for a Points annotation: one frame centered on each point, in the order the points
     * were placed. A Points region is a list of positions to visit, not an area to cover, so its
     * tiles are not stitched.
     */
    public static List<ROI> pointTiles(ROI points, double frameWidth, double frameHeight) {
        List<ROI> tiles = new ArrayList<>();
        for (var p : points.getAllPoints()) {
            tiles.add(ROIs.createRectangleROI(
                    p.getX() - frameWidth / 2.0,
                    p.getY() - frameHeight / 2.0,
                    frameWidth,
                    frameHeight,
                    ImagePlane.getDefaultPlane()));
        }
        return tiles;
    }

    /** Whether an annotation is a list of positions (a Points annotation): one tile per point, no stitching. */
    public static boolean isPositionList(PathObject annotation) {
        return annotation != null
                && annotation.getROI() != null
                && annotation.getROI().isPoint();
    }

    /** Whether the tiler keeps a tile for an annotation: its center is inside, or it overlaps the shape. */
    static boolean tileTouches(ROI annotation, ROI tile) {
        return annotation.contains(tile.getCentroidX(), tile.getCentroidY())
                || annotation.getGeometry().intersects(tile.getGeometry());
    }

    /**
     * How many tiles the tiler makes for one annotation: the buffered grid over its bounding box,
     * keeping only the tiles that touch the shape. Writes nothing. For an irregular annotation this
     * is far below the bounding-box grid (a region covering half its box needs about half the
     * tiles). Frame sizes are in the ROI's units (image pixels for an annotation).
     */
    public static int countAnnotationTiles(ROI roi, double frameWidth, double frameHeight, double overlapPercent) {
        if (roi == null || frameWidth <= 0 || frameHeight <= 0 || overlapPercent >= 100) {
            return 0;
        }
        if (roi.isPoint()) {
            return roi.getNumPoints();
        }
        TileGrid grid = annotationGrid(roi, frameWidth, frameHeight, overlapPercent, true);
        double overlapFraction = overlapPercent / 100.0;
        double xStep = frameWidth * (1 - overlapFraction);
        double yStep = frameHeight * (1 - overlapFraction);
        int count = 0;
        for (int row = 0; row < grid.rows(); row++) {
            double y = grid.startY() + row * yStep;
            for (int col = 0; col < grid.cols(); col++) {
                double x = grid.startX() + col * xStep;
                ROI tile = ROIs.createRectangleROI(x, y, frameWidth, frameHeight, ImagePlane.getDefaultPlane());
                if (tileTouches(roi, tile)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** Tiles at this step that cover this span; an exact fit takes one more for the far edge. */
    private static int tilesToCover(double span, double step) {
        int tiles = (int) Math.ceil(span / step);
        return span % step == 0 ? tiles + 1 : tiles;
    }

    /**
     * Creates tiles for multiple annotation regions.
     * <p>
     * Each annotation gets its own subdirectory with a separate TileConfiguration.txt.
     * Annotations are automatically named based on their centroid coordinates and locked
     * to prevent accidental modification during acquisition.
     *
     * @param request the tiling parameters including the annotation list
     * @throws IOException if unable to create directories or write configurations
     */
    private static void processAnnotationTilingRequest(TilingRequest request) throws IOException {
        // First, name and lock all annotations
        for (PathObject annotation : request.getAnnotations()) {
            String name = String.format(
                    Locale.ROOT, "%d_%d", (int) annotation.getROI().getCentroidX(), (int)
                            annotation.getROI().getCentroidY());
            annotation.setName(name);
            annotation.setLocked(true);
        }

        // Fire hierarchy update to reflect annotation changes
        QP.fireHierarchyUpdate();

        // Create tiles for each annotation
        for (PathObject annotation : request.getAnnotations()) {
            ROI roi = annotation.getROI();
            String annotationName = annotation.getName();

            logger.info(
                    "Processing annotation: {} at bounds ({}, {}, {}, {})",
                    annotationName,
                    roi.getBoundsX(),
                    roi.getBoundsY(),
                    roi.getBoundsWidth(),
                    roi.getBoundsHeight());

            // IMPORTANT: Don't apply axis inversion here - it's handled in createTileGrid
            // The inversion affects the order of tile generation, not the bounds

            // Create annotation-specific directory
            Path annotationDir = Paths.get(request.getOutputFolder(), annotationName);
            Files.createDirectories(annotationDir);

            String configPath = annotationDir.resolve("TileConfiguration.txt").toString();

            if (roi.isPoint()) {
                List<ROI> tiles = pointTiles(roi, request.getFrameWidth(), request.getFrameHeight());
                logger.info(
                        "Points annotation {}: one tile centered on each of {} points", annotationName, tiles.size());
                List<TileSpec> specs = new ArrayList<>();
                for (int i = 0; i < tiles.size(); i++) {
                    specs.add(new TileSpec(tiles.get(i), i, 0));
                }
                writeTiles(specs, 0, request, configPath, annotationName);
                continue;
            }

            // Generate tiles
            TileGrid grid = annotationGrid(
                    roi,
                    request.getFrameWidth(),
                    request.getFrameHeight(),
                    request.getOverlapPercent(),
                    request.isAddBuffer());

            processTileGridRequest(grid, request, configPath, roi, annotationName);
        }
    }

    /**
     * Core tiling algorithm that generates a grid of tiles and writes the configuration.
     * <p>
     * This method implements the actual grid generation logic including:
     * <ul>
     *   <li>Step size calculation based on overlap</li>
     *   <li>Serpentine/snake pattern for efficient stage movement</li>
     *   <li>Optional filtering by ROI intersection</li>
     *   <li>QuPath detection object creation</li>
     *   <li>TileConfiguration.txt generation in ImageJ/Fiji format</li>
     * </ul>
     *
     * @param grid           where the grid starts and how many tiles it has
     * @param request        the tiling parameters
     * @param configPath     the output path for TileConfiguration.txt
     * @param filterROI      optional ROI to filter tiles (only tiles intersecting this ROI are kept)
     * @param annotationName
     * @throws IOException if unable to write the configuration file
     */
    private static void processTileGridRequest(
            TileGrid grid, TilingRequest request, String configPath, ROI filterROI, String annotationName)
            throws IOException {

        // Calculate step sizes based on overlap
        double overlapFraction = request.getOverlapPercent() / 100.0;
        double xStep = request.getFrameWidth() * (1 - overlapFraction);
        double yStep = request.getFrameHeight() * (1 - overlapFraction);

        double startX = grid.startX();
        double startY = grid.startY();
        int nCols = grid.cols();
        int nRows = grid.rows();

        logger.info("Tile grid configuration:");
        logger.info("  First tile corner: ({}, {})", startX, startY);
        logger.info("  Frame size: {} x {} (in input units)", request.getFrameWidth(), request.getFrameHeight());
        logger.info("  Step size: {} x {} ({}% overlap)", xStep, yStep, request.getOverlapPercent());
        logger.info("  Grid: {} columns x {} rows", nCols, nRows);
        logger.info("  Pixel size for coordinate conversion: {} um/px", request.getPixelSizeUm());
        logger.info(
                "  X-axis inverted: {}, Y-axis inverted: {}", request.isStageInvertedX(), request.isStageInvertedY());

        List<TileSpec> tiles = new ArrayList<>();
        int skippedTiles = 0;

        // Generate tiles
        for (int row = 0; row < nRows; row++) {
            // When Y is inverted, we need to process rows in reverse order
            int gridRow = request.isStageInvertedY() ? (nRows - 1 - row) : row;
            double y = startY + gridRow * yStep;

            // Serpentine pattern based on the logical row (not grid row)
            boolean reverseDirection = (row % 2 == 1);

            for (int col = 0; col < nCols; col++) {
                // Apply serpentine pattern
                int serpentineCol = reverseDirection ? (nCols - 1 - col) : col;

                // When X is inverted, we need to process columns in reverse order
                int gridCol = request.isStageInvertedX() ? (nCols - 1 - serpentineCol) : serpentineCol;
                double x = startX + gridCol * xStep;

                // Create tile ROI
                ROI tileROI = ROIs.createRectangleROI(
                        x, y, request.getFrameWidth(), request.getFrameHeight(), ImagePlane.getDefaultPlane());

                // Check if we should include this tile
                boolean includeTile = filterROI == null || tileTouches(filterROI, tileROI);

                if (!includeTile) {
                    skippedTiles++;
                    continue;
                }
                tiles.add(new TileSpec(tileROI, gridRow, gridCol));
            }
        }
        writeTiles(tiles, skippedTiles, request, configPath, annotationName);
    }

    /** One tile to write: its frame and its grid row and column. */
    private record TileSpec(ROI tileROI, int gridRow, int gridCol) {}

    /**
     * Writes TileConfiguration.txt and TileConfiguration_QP.txt for these tiles, numbered in
     * order, and adds them as detections when the request asks for that.
     */
    private static void writeTiles(
            List<TileSpec> tiles, int skippedTiles, TilingRequest request, String configPath, String annotationName)
            throws IOException {
        // NOTE: Both files start with pixel coordinates. TileConfiguration.txt will be transformed
        // to stage coordinates later by TransformationFunctions.transformTileConfiguration()
        List<String> configLinesForTransform = new ArrayList<>(); // For transformation to stage
        List<String> configLinesPixels = new ArrayList<>(); // For QuPath (pixel coordinates)
        configLinesForTransform.add("dim = 2");
        configLinesPixels.add("dim = 2");
        List<PathObject> detectionTiles = new ArrayList<>();
        int tileIndex = 0;
        for (TileSpec spec : tiles) {
            ROI tileROI = spec.tileROI();
            int gridRow = spec.gridRow();
            int gridCol = spec.gridCol();

            // Add to configuration files
            // 1. TileConfiguration.txt - QuPath pixel coordinates (will be transformed to stage later)
            // NOTE: These are in PIXELS, not microns! The transformation to stage coordinates
            // happens later in TransformationFunctions.transformTileConfiguration()
            configLinesForTransform.add(String.format(
                    Locale.ROOT, "%d.tif; ; (%.3f, %.3f)", tileIndex, tileROI.getCentroidX(), tileROI.getCentroidY()));

            // 2. TileConfiguration_QP.txt - QuPath pixel coordinates (for stitching back into QuPath)
            configLinesPixels.add(String.format(
                    Locale.ROOT, "%d.tif; ; (%.3f, %.3f)", tileIndex, tileROI.getCentroidX(), tileROI.getCentroidY()));

            // Create QuPath detection object if requested
            if (request.isCreateDetections()) {
                PathObject tile =
                        PathObjects.createDetectionObject(tileROI, QP.getPathClass(request.getModalityName()));
                // Set name to include both tile number and annotation name
                if (annotationName != null) {
                    tile.setName(String.format(Locale.ROOT, "%d_%s", tileIndex, annotationName));
                } else {
                    tile.setName(String.valueOf(tileIndex));
                }

                tile.getMeasurements().put("TileNumber", tileIndex);
                tile.getMeasurements().put("Row", gridRow);
                tile.getMeasurements().put("Column", gridCol);
                detectionTiles.add(tile);
            }

            tileIndex++;
        }

        logger.info("Generated {} tiles, skipped {} tiles outside ROI", tileIndex, skippedTiles);

        // Write both configuration files
        Path configFilePath = Paths.get(configPath);
        Files.createDirectories(configFilePath.getParent());

        // Write TileConfiguration.txt - QuPath pixel coordinates (will be transformed to stage later)
        Files.write(configFilePath, configLinesForTransform, StandardCharsets.UTF_8);
        logger.info("Wrote tile configuration (pixels, pre-transform) to: {}", configPath);

        // Write TileConfiguration_QP.txt - QuPath pixel coordinates (for stitching)
        Path configFilePathQP = Paths.get(configFilePath.getParent().toString(), "TileConfiguration_QP.txt");
        Files.write(configFilePathQP, configLinesPixels, StandardCharsets.UTF_8);
        logger.info("Wrote QuPath tile configuration to: {}", configFilePathQP);

        // Add detection objects to QuPath hierarchy.
        // Use GUI's ImageData hierarchy (which is stable for the session even if the
        // viewer later switches to a different image). Fall back to QP static context.
        if (!detectionTiles.isEmpty()) {
            QuPathGUI gui = QuPathGUI.getInstance();
            var hierarchy = (gui != null && gui.getImageData() != null)
                    ? gui.getImageData().getHierarchy()
                    : QP.getCurrentHierarchy();
            if (hierarchy != null) {
                hierarchy.addObjects(detectionTiles);
                hierarchy.fireHierarchyChangedEvent(hierarchy.getRootObject());
            }
            logger.info("Added {} detection tiles to QuPath", detectionTiles.size());
        }
    }

    /**
     * Creates tiles for annotations using camera FOV from the microscope server.
     *
     * <p>This method:
     * <ol>
     *   <li>Removes existing tiles for the modality</li>
     *   <li>Gets camera FOV from the microscope server</li>
     *   <li>Converts FOV to QuPath pixels based on image calibration</li>
     *   <li>Creates detection tiles for each annotation</li>
     * </ol>
     *
     * @param annotations List of annotations to tile
     * @param sampleSetup Sample setup information containing modality
     * @param tempTileDirectory Directory for tile configuration files
     * @param modeWithIndex Imaging mode identifier with index (e.g., "bf_10x_1")
     * @throws IOException if communication with server fails or tile creation fails
     * @throws IllegalArgumentException if annotations are empty or invalid
     * @since 0.3.0
     */
    public static void createTilesForAnnotations(
            List<PathObject> annotations, SampleSetupResult sampleSetup, String tempTileDirectory, String modeWithIndex)
            throws IOException {

        if (annotations == null || annotations.isEmpty()) {
            throw new IllegalArgumentException("No annotations provided for tiling");
        }

        logger.info("Creating tiles for {} annotations in modality {}", annotations.size(), modeWithIndex);

        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui.getImageData() == null) {
            throw new IllegalStateException("No image is open in QuPath");
        }

        // Remove existing tiles for this modality
        String modalityBase = sampleSetup.modality().replaceAll("(_\\d+)$", "");
        removeExistingModalityTiles(gui, modalityBase);

        // Get FOV using the explicit hardware configuration from sample setup
        // This ensures we use the correct detector (e.g., JAI vs TELEDYNE) that was selected by the user
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
        double[] fovUm = mgr.getCameraFOV(sampleSetup.modality(), sampleSetup.objective(), sampleSetup.detector());
        double frameWidthUm = fovUm[0];
        double frameHeightUm = fovUm[1];

        logger.info("Camera FOV from config: {} x {} microns", frameWidthUm, frameHeightUm);

        // NOTE: no FOV-swap for rotated (multi-slide holder) acquisition images.
        // The (rotated N)(flipped XY) entry is in CAMERA orientation (camera-X = QuPath-X =
        // stage-X), so the entry->stage transform is DIAGONAL and the camera FOV drives the
        // grid in its native landscape orientation: frameWidth in QuPath-X (-> stage-X),
        // frameHeight in QuPath-Y (-> stage-Y). Swapping them here would need a compensating
        // R270 in the alignment transform: the two would cancel to correct stage STEPS but
        // produce portrait tiles rotated 90 deg from the camera. Tiles are landscape
        // and match the live camera FOV. See COORDINATE_TRANSFORMS.md "Rotated stage inserts".

        // Validate FOV is reasonable (between 0.1mm and 50mm)
        if (frameWidthUm < 100 || frameWidthUm > 50000 || frameHeightUm < 100 || frameHeightUm > 50000) {
            throw new IOException(String.format(
                    "Camera FOV seems unreasonable: %.1f x %.1f um. Expected between 100-50000 um",
                    frameWidthUm, frameHeightUm));
        }

        // Get the actual image pixel size from QuPath
        double imagePixelSize =
                gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();

        // Convert to image pixels for QuPath visualization and tile calculation
        double frameWidthPixels = frameWidthUm / imagePixelSize;
        double frameHeightPixels = frameHeightUm / imagePixelSize;

        // Get tiling parameters from preferences.
        //
        // Stage polarity here is used ONLY to decide the serpentine scan
        // iteration order (i.e. which physical tile becomes "0.tif" vs
        // "N.tif"). It is correctness-neutral for the stitched output
        // because the set of tile positions is geometrically determined
        // by the bounding box alone. Go through the transform rather
        // than reading the booleans directly so the preferred access
        // pattern stays consistent across the codebase.
        double overlapPercent = QPPreferenceDialog.getTileOverlapPercentProperty();
        StagePolarity stagePolarity = StagePolarity.current();
        boolean stageInvertedX = stagePolarity.invertX;
        boolean stageInvertedY = stagePolarity.invertY;

        logger.info(
                "Frame size in QuPath pixels: {} x {} ({}% overlap)",
                frameWidthPixels, frameHeightPixels, overlapPercent);
        logger.info("Pixel size: {} microns/pixel", imagePixelSize);

        // Validate tile counts before creation
        validateAnnotationTileCounts(annotations, frameWidthPixels, frameHeightPixels, overlapPercent);

        // Create new tiles - frameSize is in PIXELS for tile visualization,
        // pixelSizeMicrons is used to convert coordinates to microns for TileConfiguration.txt
        TilingRequest request = new TilingRequest.Builder()
                .outputFolder(tempTileDirectory)
                .modalityName(modeWithIndex)
                .frameSize(frameWidthPixels, frameHeightPixels) // In pixels for tile ROI creation
                .overlapPercent(overlapPercent)
                .annotations(annotations)
                .stageInvertedAxes(stageInvertedX, stageInvertedY)
                .createDetections(true)
                .addBuffer(true)
                .pixelSizeUm(imagePixelSize) // For converting tile coordinates to microns
                .build();

        createTiles(request);
        logger.info("Created tiles for {} annotations", annotations.size());
    }

    /**
     * Creates tiles for the given annotations with explicit stage inversion parameters.
     *
     * <p>This overload is used when the stage inversion status should come from explicit
     * parameters rather than global preferences.</p>
     *
     * @param annotations List of annotations to tile
     * @param sampleSetup Sample setup information containing modality
     * @param tempTileDirectory Directory for tile configuration files
     * @param modeWithIndex Imaging mode identifier with index (e.g., "bf_10x_1")
     * @param stageInvertedX Whether the stage X axis is inverted
     * @param stageInvertedY Whether the stage Y axis is inverted
     * @throws IOException if communication with server fails or tile creation fails
     * @throws IllegalArgumentException if annotations are empty or invalid
     * @since 0.3.0
     */
    public static void createTilesForAnnotations(
            List<PathObject> annotations,
            SampleSetupResult sampleSetup,
            String tempTileDirectory,
            String modeWithIndex,
            boolean stageInvertedX,
            boolean stageInvertedY)
            throws IOException {

        if (annotations == null || annotations.isEmpty()) {
            throw new IllegalArgumentException("No annotations provided for tiling");
        }

        logger.info(
                "Creating tiles for {} annotations in modality {} (stageInvertedX={}, stageInvertedY={})",
                annotations.size(),
                modeWithIndex,
                stageInvertedX,
                stageInvertedY);

        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui.getImageData() == null) {
            throw new IllegalStateException("No image is open in QuPath");
        }

        // Remove existing tiles for this modality
        String modalityBase = sampleSetup.modality().replaceAll("(_\\d+)$", "");
        removeExistingModalityTiles(gui, modalityBase);

        // Get FOV using the explicit hardware configuration from sample setup
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
        double[] fovUm = mgr.getCameraFOV(sampleSetup.modality(), sampleSetup.objective(), sampleSetup.detector());
        double frameWidthUm = fovUm[0];
        double frameHeightUm = fovUm[1];

        logger.info("Camera FOV from config: {} x {} microns", frameWidthUm, frameHeightUm);

        // NOTE: no FOV-swap for rotated (multi-slide holder) acquisition images.
        // The (rotated N)(flipped XY) entry is in CAMERA orientation (camera-X = QuPath-X =
        // stage-X), so the entry->stage transform is DIAGONAL and the camera FOV drives the
        // grid in its native landscape orientation: frameWidth in QuPath-X (-> stage-X),
        // frameHeight in QuPath-Y (-> stage-Y). Swapping them here would need a compensating
        // R270 in the alignment transform: the two would cancel to correct stage STEPS but
        // produce portrait tiles rotated 90 deg from the camera. Tiles are landscape
        // and match the live camera FOV. See COORDINATE_TRANSFORMS.md "Rotated stage inserts".

        // Validate FOV is reasonable (between 0.1mm and 50mm)
        if (frameWidthUm < 100 || frameWidthUm > 50000 || frameHeightUm < 100 || frameHeightUm > 50000) {
            throw new IOException(String.format(
                    "Camera FOV seems unreasonable: %.1f x %.1f um. Expected between 100-50000 um",
                    frameWidthUm, frameHeightUm));
        }

        // Get the actual image pixel size from QuPath
        double imagePixelSize =
                gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();

        // Convert to image pixels for QuPath visualization and tile calculation
        double frameWidthPixels = frameWidthUm / imagePixelSize;
        double frameHeightPixels = frameHeightUm / imagePixelSize;

        // Get overlap from preferences (flip params are explicit)
        double overlapPercent = QPPreferenceDialog.getTileOverlapPercentProperty();

        logger.info(
                "Frame size in QuPath pixels: {} x {} ({}% overlap)",
                frameWidthPixels, frameHeightPixels, overlapPercent);
        logger.info("Pixel size: {} microns/pixel", imagePixelSize);

        // Validate tile counts before creation
        validateAnnotationTileCounts(annotations, frameWidthPixels, frameHeightPixels, overlapPercent);

        // Create new tiles using explicit stage inversion parameters
        TilingRequest request = new TilingRequest.Builder()
                .outputFolder(tempTileDirectory)
                .modalityName(modeWithIndex)
                .frameSize(frameWidthPixels, frameHeightPixels)
                .overlapPercent(overlapPercent)
                .annotations(annotations)
                .stageInvertedAxes(stageInvertedX, stageInvertedY)
                .createDetections(true)
                .addBuffer(true)
                .pixelSizeUm(imagePixelSize)
                .build();

        createTiles(request);
        logger.info("Created tiles for {} annotations with explicit stage inversion settings", annotations.size());
    }

    /**
     * Removes all detection tiles for a given modality.
     *
     * @param gui QuPath GUI instance
     * @param modalityBase Base modality name without index suffix
     */
    private static void removeExistingModalityTiles(QuPathGUI gui, String modalityBase) {
        var hierarchy = gui.getViewer().getHierarchy();
        List<PathObject> tilesToRemove = hierarchy.getDetectionObjects().stream()
                .filter(o ->
                        o.getPathClass() != null && o.getPathClass().toString().contains(modalityBase))
                .toList();

        if (!tilesToRemove.isEmpty()) {
            logger.info("Removing {} existing tiles for modality: {}", tilesToRemove.size(), modalityBase);
            hierarchy.removeObjects(tilesToRemove, true);
            hierarchy.fireHierarchyChangedEvent(gui.getViewer());
        }
    }

    /**
     * Validates that tile counts are reasonable for all annotations.
     *
     * @param annotations Annotations to validate
     * @param frameWidth Frame width in pixels
     * @param frameHeight Frame height in pixels
     * @param overlapPercent Overlap percentage
     * @throws IllegalArgumentException if any annotation would create too many tiles
     */
    private static void validateAnnotationTileCounts(
            List<PathObject> annotations, double frameWidth, double frameHeight, double overlapPercent) {

        final int MAX_TILES_PER_ANNOTATION = 10000;

        for (PathObject ann : annotations) {
            if (isPositionList(ann)) {
                continue; // one tile per point, however far apart the points are
            }
            if (ann.getROI() != null) {
                double annWidth = ann.getROI().getBoundsWidth();
                double annHeight = ann.getROI().getBoundsHeight();

                // Calculate effective frame size considering overlap
                double effectiveFrameWidth = frameWidth * (1 - overlapPercent / 100.0);
                double effectiveFrameHeight = frameHeight * (1 - overlapPercent / 100.0);

                double tilesX = Math.ceil(annWidth / effectiveFrameWidth);
                double tilesY = Math.ceil(annHeight / effectiveFrameHeight);
                double totalTiles = tilesX * tilesY;

                if (totalTiles > MAX_TILES_PER_ANNOTATION) {
                    throw new IllegalArgumentException(String.format(
                            "Annotation '%s' would require %.0f tiles (%.0fx%.0f). Maximum allowed is %d.\n"
                                    + "This usually indicates incorrect pixel size settings.\n"
                                    + "Annotation size: %.0fx%.0f pixels, Frame size: %.0fx%.0f pixels",
                            ann.getName(),
                            totalTiles,
                            tilesX,
                            tilesY,
                            MAX_TILES_PER_ANNOTATION,
                            annWidth,
                            annHeight,
                            frameWidth,
                            frameHeight));
                }

                logger.debug("Annotation '{}' will create {} tiles ({}x{})", ann.getName(), totalTiles, tilesX, tilesY);
            }
        }
    }
}
