package qupath.ext.qpsc.controller;

import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.QPScopeChecks;
import qupath.ext.qpsc.acquisition.TilingUtilities;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.config.YamlMaps;
import qupath.ext.qpsc.controller.workflow.AlignmentHelper;
import qupath.ext.qpsc.controller.workflow.TileProcessingUtilities;
import qupath.ext.qpsc.geometry.FlipResolver;
import qupath.ext.qpsc.geometry.GreenBoxDetector;
import qupath.ext.qpsc.geometry.ImageFlipHelper;
import qupath.ext.qpsc.geometry.MacroImageAnalyzer;
import qupath.ext.qpsc.geometry.MacroImageUtility;
import qupath.ext.qpsc.geometry.StagePolarity;
import qupath.ext.qpsc.geometry.TransformationFunctions;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.*;
import qupath.ext.qpsc.ui.acquisition.SampleSetupController;
import qupath.ext.qpsc.ui.alignment.AffineTransformationController;
import qupath.ext.qpsc.ui.alignment.MacroImageController;
import qupath.ext.qpsc.ui.alignment.MacroOrientationDialog;
import qupath.ext.qpsc.ui.connection.MicroscopeSelectionDialog;
import qupath.ext.qpsc.utilities.*;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.roi.interfaces.ROI;

/**
 * Enhanced workflow for creating and saving microscope alignment transforms.
 * This workflow does NOT perform acquisition - it only creates the transform
 * that can be used later in the Existing Image workflow.
 *
 * The saved transform is a GENERAL macro-to-stage transform that works
 * regardless of where the green box appears in future macro images.
 *
 * <h3>Key Improvements:</h3>
 * <ul>
 *   <li>Early bounds detection before alignment</li>
 *   <li>Complete transform validation (macro -&gt; stage)</li>
 *   <li>Ground truth validation support</li>
 *   <li>Proper scaling based on pixel size only</li>
 * </ul>
 *
 * @since 0.3.0
 * @author Mike Nelson
 */
public class MicroscopeAlignmentWorkflow {
    private static final Logger logger = LoggerFactory.getLogger(MicroscopeAlignmentWorkflow.class);

    // Valid annotation classes for acquisition
    private static final List<String> VALID_ANNOTATION_CLASSES =
            Arrays.asList("Tissue", "Scanned Area", "Bounding Box");

    /**
     * Entry point for the microscope alignment workflow.
     * Creates or refines an affine transform between macro and main images.
     */
    public static void run() {
        logger.info("*******************************************");
        logger.info("Starting Microscope Alignment Workflow...");
        logger.info("********************************************");
        QuPathGUI gui = QuPathGUI.getInstance();

        // Check prerequisites
        if (gui.getImageData() == null) {
            Platform.runLater(() -> UIFunctions.notifyUserOfError(
                    "No image is currently open. Please open an image first.", "No Image"));
            return;
        }

        // The alignment cannot be saved without the data-bounds classifier (the macro -> stage
        // transform is anchored on the scanned data region). Check it before the first step
        // instead of failing at the save, after all the tile work.
        String classifierProblem =
                ImageProcessing.dataBoundsClassifierProblem(QPPreferenceDialog.getDataBoundsClassifierProperty());
        if (classifierProblem != null) {
            Platform.runLater(() -> UIFunctions.notifyUserOfError(
                    classifierProblem
                            + "\n\nMicroscope Alignment needs it to save the alignment, so it has not started.",
                    "Data Bounds Classifier missing"));
            return;
        }

        // First, show microscope selection dialog
        MicroscopeSelectionDialog.showDialog()
                .thenAccept(microscopeSelection -> {
                    if (microscopeSelection == null) {
                        logger.info("User canceled microscope selection");
                        return;
                    }

                    // Check if microscope supports macro images
                    if (!microscopeSelection.hasMacroSupport()) {
                        Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                "The selected microscope '" + microscopeSelection.microscopeName()
                                        + "' does not support macro images.\n\n"
                                        + "Manual alignment is the only option for non-macro image scanners.\n"
                                        + "Please use a different workflow or select a microscope with macro image support.",
                                "No Macro Image Support"));
                        return;
                    }

                    // Store the selected scanner for later use
                    String selectedScanner = microscopeSelection.microscopeName();
                    logger.info("Selected source microscope: {}", selectedScanner);

                    // Check for macro image - first from current image, then trace through project
                    BufferedImage macroImage = MacroImageUtility.retrieveMacroImage(gui);
                    if (macroImage == null && gui.getProject() != null) {
                        logger.info("No macro in current image (may be a flipped/derived entry), "
                                + "tracing through project metadata...");
                        @SuppressWarnings("unchecked")
                        Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                        macroImage = MacroImageUtility.retrieveMacroImageFromProject(gui, project);
                    }
                    if (macroImage == null) {
                        Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                "No macro image found in the current image or its source images. "
                                        + "A macro image is required for alignment workflow.",
                                "No Macro Image"));
                        return;
                    }

                    // Initialize transform manager
                    String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                    AffineTransformManager transformManager =
                            new AffineTransformManager(new File(configPath).getParent());

                    // Get current microscope from config
                    MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
                    String currentMicroscope = mgr.getMicroscopeName();

                    // Pre-fill sample name from current project if one is open
                    String defaultSampleName = null;
                    if (gui.getProject() != null) {
                        File projectDir = gui.getProject().getPath().toFile().getParentFile();
                        if (projectDir != null) {
                            defaultSampleName = projectDir.getName();
                        }
                    }
                    // The orientation dialog is shown LATER in processAlignmentWithProject, after
                    // the project exists, so the user can toggle and see the flipped duplicate
                    // immediately. Until then we use no-flip as a starting assumption -- detection
                    // and project creation work fine on the original image.
                    MacroOrientationDialog.MacroFlip initialFlip = new MacroOrientationDialog.MacroFlip(false, false);
                    SampleSetupController.showDialog(defaultSampleName)
                            .thenCompose(sampleSetup -> {
                                if (sampleSetup == null) {
                                    logger.info("User canceled at sample setup");
                                    return CompletableFuture.<CombinedConfig>completedFuture(null);
                                }

                                // Now show alignment dialog with proper parameters
                                return MacroImageController.showAlignmentDialog(
                                                gui, transformManager, currentMicroscope, selectedScanner)
                                        .thenApply(alignConfig -> {
                                            if (alignConfig == null) {
                                                return null;
                                            }

                                            // Run detection NOW before project creation
                                            MacroImageResults macroImageResults = performDetection(
                                                    gui,
                                                    alignConfig,
                                                    selectedScanner,
                                                    microscopeSelection.configPath(),
                                                    initialFlip);

                                            // Package everything together with the selected scanner
                                            return new CombinedConfig(
                                                    sampleSetup,
                                                    alignConfig,
                                                    macroImageResults,
                                                    selectedScanner,
                                                    microscopeSelection.configPath(),
                                                    initialFlip);
                                        });
                            })
                            .thenAccept(combinedConfig -> {
                                if (combinedConfig == null) {
                                    logger.info("User canceled alignment workflow");
                                    return;
                                }

                                // Process the alignment with project setup
                                processAlignmentWithProject(gui, combinedConfig, transformManager);
                            })
                            .exceptionally(ex -> {
                                // Check if this is a cancellation - if so, handle gracefully
                                if (ex.getCause() instanceof CancellationException) {
                                    logger.info("User canceled the workflow");
                                    return null;
                                }

                                logger.error("Alignment workflow failed", ex);
                                Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                        "Workflow error: " + ex.getMessage(), "Alignment Error"));
                                return null;
                            });
                })
                .exceptionally(ex -> {
                    logger.error("Microscope selection failed", ex);
                    Platform.runLater(() -> UIFunctions.notifyUserOfError(
                            "Failed to select microscope: " + ex.getMessage(), "Selection Error"));
                    return null;
                });
    }

    /**
     * Container for sample setup, alignment config, detection results, and selected scanner.
     */
    private record CombinedConfig(
            SampleSetupResult sampleSetup,
            MacroImageController.AlignmentConfig alignmentConfig,
            MacroImageResults macroImageResults,
            String selectedScanner,
            String selectedScannerConfigPath,
            MacroOrientationDialog.MacroFlip macroFlip) {}

    /**
     * Container for detection results that need to survive project creation.
     */
    private record MacroImageResults(
            GreenBoxDetector.DetectionResult greenBoxResult,
            MacroImageAnalyzer.MacroAnalysisResult tissueResult,
            AffineTransform greenBoxTransform,
            int macroWidth,
            int macroHeight,
            int cropOffsetX,
            int cropOffsetY,
            int originalMacroWidth,
            int originalMacroHeight,
            Rectangle dataBounds,
            BufferedImage processedMacroImag,
            boolean greenBoxDetectedWithFlipX,
            boolean greenBoxDetectedWithFlipY) {}

    /**
     * Holds alignment quality metrics computed from the completed transform and the
     * alignment points collected during the interactive refinement session.
     *
     * @param scaleX           X scale factor of the full-res-to-stage transform
     * @param scaleY           Y scale factor of the full-res-to-stage transform
     * @param expectedScale    expected scale (image pixel size in um)
     * @param scaleXOk         true if scaleX magnitude matches expected within 1%
     * @param scaleYOk         true if scaleY magnitude matches expected within 1%
     * @param scaleXNegative   true if scaleX sign disagrees with the expected sign (given stage X polarity)
     * @param scaleYNegative   true if scaleY sign disagrees with the expected sign (given stage Y polarity)
     * @param maxResidualUm    maximum back-projection residual across all alignment points (um)
     * @param meanResidualUm   mean back-projection residual (um)
     * @param numPoints        number of alignment points used
     * @param hasWarnings      true if any metric failed its check
     */
    private record AlignmentQuality(
            double scaleX,
            double scaleY,
            double expectedScale,
            boolean scaleXOk,
            boolean scaleYOk,
            boolean scaleXNegative,
            boolean scaleYNegative,
            double maxResidualUm,
            double meanResidualUm,
            int numPoints,
            boolean hasWarnings) {}

    /**
     * Evaluates the quality of a completed alignment transform by checking scale factors
     * and computing residual errors from the alignment points.
     *
     * @param transform          the full-res-to-stage affine transform
     * @param expectedPixelSize  the image pixel size in um (expected scale magnitude)
     * @return an {@link AlignmentQuality} record summarizing the validation results
     */
    private static AlignmentQuality evaluateAlignment(AffineTransform transform, double expectedPixelSize) {
        double sx = transform.getScaleX();
        double sy = transform.getScaleY();

        // Scale sign check. The expected signs are those of the initial scaling, which follows
        // the Live Viewer's stage polarity AND camera orientation; flag a sign only if it
        // disagrees with that.
        AffineTransform expected = TransformationFunctions.setupAffineTransformation(
                1.0, qupath.ext.qpsc.geometry.StageImageTransform.current());
        boolean expectNegX = expected.getScaleX() < 0;
        boolean expectNegY = expected.getScaleY() < 0;
        boolean sxNeg = (sx < 0) != expectNegX;
        boolean syNeg = (sy < 0) != expectNegY;

        // Scale magnitude check -- should match pixel size within 1%
        double tolerance = 0.01;
        boolean sxOk = Math.abs((Math.abs(sx) - expectedPixelSize) / expectedPixelSize) <= tolerance;
        boolean syOk = Math.abs((Math.abs(sy) - expectedPixelSize) / expectedPixelSize) <= tolerance;

        // Compute residuals from alignment points
        List<AffineTransformationController.AlignmentPoint> points =
                AffineTransformationController.getAlignmentPoints();
        double maxResidual = 0;
        double sumResidual = 0;
        for (AffineTransformationController.AlignmentPoint pt : points) {
            Point2D predicted = transform.transform(pt.pixelPoint(), null);
            double residual = predicted.distance(pt.stagePoint());
            maxResidual = Math.max(maxResidual, residual);
            sumResidual += residual;
        }
        double meanResidual = points.isEmpty() ? 0 : sumResidual / points.size();

        boolean hasWarnings = sxNeg || syNeg || !sxOk || !syOk;
        // A max residual above 500 um (about 1.5 FOVs at 20x) is also a warning
        if (maxResidual > 500.0) {
            hasWarnings = true;
        }

        return new AlignmentQuality(
                sx,
                sy,
                expectedPixelSize,
                sxOk,
                syOk,
                sxNeg,
                syNeg,
                maxResidual,
                meanResidual,
                points.size(),
                hasWarnings);
    }

    /**
     * Builds a human-readable summary string from alignment quality metrics.
     *
     * @param quality the alignment quality record
     * @return multi-line summary suitable for display in a dialog
     */
    private static String buildQualitySummary(AlignmentQuality quality) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                "Scale X: %.6f (expected: ~%.6f) %s%n",
                quality.scaleX(),
                quality.expectedScale(),
                quality.scaleXNegative() ? "[NEGATIVE]" : (quality.scaleXOk() ? "[OK]" : "[MISMATCH]")));
        sb.append(String.format(
                "Scale Y: %.6f (expected: ~%.6f) %s%n",
                quality.scaleY(),
                quality.expectedScale(),
                quality.scaleYNegative() ? "[NEGATIVE]" : (quality.scaleYOk() ? "[OK]" : "[MISMATCH]")));

        if (quality.numPoints() > 0) {
            String residualStatus;
            if (quality.maxResidualUm() <= 500.0) {
                residualStatus = "[OK - within 1.5 FOV]";
            } else {
                residualStatus = "[HIGH]";
            }
            sb.append(String.format("Max residual: %.1f um %s%n", quality.maxResidualUm(), residualStatus));
            sb.append(String.format("Mean residual: %.1f um%n", quality.meanResidualUm()));
            sb.append(String.format("Alignment points: %d%n", quality.numPoints()));
        } else {
            sb.append(String.format("Alignment points: none collected%n"));
        }

        // Add suggestions if there are warnings
        if (quality.hasWarnings()) {
            sb.append(String.format("%n--- Suggestions ---%n"));
            if (quality.scaleXNegative() || quality.scaleYNegative()) {
                sb.append("- Affine scale sign disagrees with the configured stage polarity.\n");
                sb.append("  This usually means the macro flip checkboxes need to be re-answered\n");
                sb.append("  or the Inverted-X/Y stage preferences are wrong for this microscope.\n");
            }
            if (!quality.scaleXOk() || !quality.scaleYOk()) {
                sb.append("- Scale magnitude does not match the image pixel size.\n");
                sb.append("  This may indicate the wrong image or pixel size setting.\n");
            }
            if (quality.maxResidualUm() > 500.0) {
                sb.append(String.format(
                        "- Max residual (%.1f um) is high. Consider re-running\n", quality.maxResidualUm()));
                sb.append("  the alignment with more careful stage positioning.\n");
            }
        }

        return sb.toString();
    }

    /**
     * Shows a validation dialog on the FX thread summarizing alignment quality.
     * Returns a CompletableFuture that completes with {@code true} if the user
     * accepts the alignment or {@code false} if they cancel.
     *
     * @param quality the computed alignment quality metrics
     * @return CompletableFuture resolving to the user's decision
     */
    private static CompletableFuture<Boolean> showValidationDialog(AlignmentQuality quality) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();

        Platform.runLater(() -> {
            try {
                Alert.AlertType type = quality.hasWarnings() ? Alert.AlertType.WARNING : Alert.AlertType.CONFIRMATION;
                Alert alert = new Alert(type);

                if (quality.hasWarnings()) {
                    alert.setTitle("Alignment Quality Warning");
                    alert.setHeaderText("WARNING: Alignment may be incorrect");
                } else {
                    alert.setTitle("Alignment Quality Summary");
                    alert.setHeaderText("Alignment looks good");
                }

                alert.setContentText(buildQualitySummary(quality));

                // Customize buttons
                ButtonType saveButton = new ButtonType(quality.hasWarnings() ? "Save Anyway" : "Save Alignment");
                ButtonType cancelButton = ButtonType.CANCEL;
                alert.getButtonTypes().setAll(saveButton, cancelButton);

                DialogOwner.own(alert);
                alert.showAndWait()
                        .ifPresentOrElse(
                                response -> result.complete(response == saveButton), () -> result.complete(false));
            } catch (Exception e) {
                logger.error("Error showing validation dialog", e);
                // On error, allow saving to avoid blocking the workflow
                result.complete(true);
            }
        });

        return result;
    }

    /**
     * Performs all detection BEFORE project creation while macro image is still available.
     * ENHANCED: Now also detects data bounds early.
     */
    private static MacroImageResults performDetection(
            QuPathGUI gui,
            MacroImageController.AlignmentConfig config,
            String selectedScanner,
            String selectedScannerConfigPath,
            MacroOrientationDialog.MacroFlip macroFlip) {

        logger.info("Performing detection while macro image is available");

        // Get the original macro image - with project fallback for flipped/derived entries
        BufferedImage originalMacroImage = MacroImageUtility.retrieveMacroImage(gui);
        if (originalMacroImage == null && gui.getProject() != null) {
            logger.info("No macro in current image, tracing through project metadata...");
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
            originalMacroImage = MacroImageUtility.retrieveMacroImageFromProject(gui, project);
        }
        if (originalMacroImage == null) {
            logger.error("No macro image available");
            return null;
        }

        int originalMacroWidth = originalMacroImage.getWidth();
        int originalMacroHeight = originalMacroImage.getHeight();
        logger.info("Original macro dimensions: {}x{}", originalMacroWidth, originalMacroHeight);

        // ENHANCED: Detect data bounds EARLY
        // NOTE: This is just a placeholder - actual detection will happen after project creation
        Rectangle dataBounds = null;
        logger.info("Data bounds detection will occur after image is added to project with flips");

        // Crop the macro image using the SELECTED SCANNER settings
        logger.info("Using scanner '{}' for macro image processing", selectedScanner);

        // Load the scanner configuration directly to avoid singleton caching
        Map<String, Object> scannerConfig = YamlMaps.loadYamlFile(selectedScannerConfigPath);

        // Check if scanner requires cropping
        boolean requiresCropping = false;
        MacroImageUtility.CroppedMacroResult croppedResult;

        // Check if this scanner has macro configuration
        @SuppressWarnings("unchecked")
        Map<String, Object> macroConfig = (Map<String, Object>) scannerConfig.get("macro");
        if (macroConfig != null) {
            Boolean cropRequired = YamlMaps.getYamlBoolean(scannerConfig, "macro", "requires_cropping");
            requiresCropping = cropRequired != null && cropRequired;
        }

        if (requiresCropping) {
            // Get slide bounds from scanner config
            Integer xMin = YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "x_min_px");
            Integer xMax = YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "x_max_px");
            Integer yMin = YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "y_min_px");
            Integer yMax = YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "y_max_px");

            if (xMin != null && xMax != null && yMin != null && yMax != null) {
                croppedResult = MacroImageUtility.cropToSlideArea(originalMacroImage, xMin, xMax, yMin, yMax);
                logger.info(
                        "Cropped macro image using bounds from {}: X[{}-{}], Y[{}-{}]",
                        selectedScanner,
                        xMin,
                        xMax,
                        yMin,
                        yMax);
            } else {
                logger.warn("Scanner '{}' requires cropping but bounds are not properly configured", selectedScanner);
                croppedResult = new MacroImageUtility.CroppedMacroResult(
                        originalMacroImage, originalMacroWidth, originalMacroHeight, 0, 0);
            }
        } else {
            // No cropping needed
            croppedResult = new MacroImageUtility.CroppedMacroResult(
                    originalMacroImage, originalMacroWidth, originalMacroHeight, 0, 0);
            logger.info("Scanner '{}' does not require cropping", selectedScanner);
        }

        BufferedImage croppedMacroImage = croppedResult.getCroppedImage();

        int macroWidth = croppedMacroImage.getWidth();
        int macroHeight = croppedMacroImage.getHeight();
        logger.info(
                "Cropped macro dimensions: {}x{} (offset: {}, {})",
                macroWidth,
                macroHeight,
                croppedResult.getCropOffsetX(),
                croppedResult.getCropOffsetY());

        // Flip comes from the orientation dialog answered at workflow start. If the user is
        // already viewing a flipped entry whose metadata says otherwise, prefer the metadata so
        // the alignment math matches what's actually being displayed.
        boolean flipX = macroFlip != null ? macroFlip.flipX() : false;
        boolean flipY = macroFlip != null ? macroFlip.flipY() : false;
        if (gui.getProject() != null && gui.getImageData() != null) {
            @SuppressWarnings("unchecked")
            Project<BufferedImage> proj = (Project<BufferedImage>) gui.getProject();
            var currentEntry = proj.getEntry(gui.getImageData());
            boolean[] entryParity = ImageMetadataManager.bakedParity(currentEntry);
            if (currentEntry != null && (entryParity[0] || entryParity[1])) {
                flipX = entryParity[0];
                flipY = entryParity[1];
                logger.info("Using flip state from entry metadata: flipX={}, flipY={}", flipX, flipY);
            }
        }
        logger.info("Detection flip settings: flipX={}, flipY={}", flipX, flipY);

        // save a copy of the cropped macro image for future use/realignment
        BufferedImage processedMacroImage = null;
        if (flipX || flipY) {
            processedMacroImage = MacroImageUtility.flipMacroImage(croppedMacroImage, flipX, flipY);
        } else {
            processedMacroImage = croppedMacroImage;
        }

        GreenBoxDetector.DetectionResult greenBoxResult = null;
        AffineTransform greenBoxTransform = null;

        // Try green box detection if enabled
        if (config.useGreenBoxDetection()) {
            try {
                // APPLY FLIPS to match what user saw in preview
                BufferedImage imageForDetection = croppedMacroImage;
                if (flipX || flipY) {
                    imageForDetection = MacroImageUtility.flipMacroImage(croppedMacroImage, flipX, flipY);
                    logger.info("Applied flips for green box detection: X={}, Y={}", flipX, flipY);
                }

                greenBoxResult = GreenBoxDetector.detectGreenBox(imageForDetection, config.greenBoxParams());

                if (greenBoxResult != null && greenBoxResult.getConfidence() > 0.7) {
                    logger.info(
                            "Green box detected in flipped macro with confidence {}", greenBoxResult.getConfidence());

                    // The green box coordinates are now in FLIPPED cropped image space
                    ROI greenBoxFlipped = greenBoxResult.getDetectedBox();
                    logger.info(
                            "Green box in flipped cropped macro: ({}, {}, {}, {})",
                            greenBoxFlipped.getBoundsX(),
                            greenBoxFlipped.getBoundsY(),
                            greenBoxFlipped.getBoundsWidth(),
                            greenBoxFlipped.getBoundsHeight());

                    // Use data bounds if available, otherwise full image dimensions
                    int mainWidth = dataBounds != null
                            ? dataBounds.width
                            : gui.getImageData().getServer().getWidth();
                    int mainHeight = dataBounds != null
                            ? dataBounds.height
                            : gui.getImageData().getServer().getHeight();

                    logger.info("Creating green box transform for main image size: {}x{}", mainWidth, mainHeight);
                    logger.info(
                            "Green box size in macro: {}x{}",
                            greenBoxFlipped.getBoundsWidth(),
                            greenBoxFlipped.getBoundsHeight());

                    // Use the transform function for flipped coordinates
                    greenBoxTransform = TransformationFunctions.calculateMacroFlippedToFullResTransform(
                            greenBoxFlipped, mainWidth, mainHeight);
                }
            } catch (Exception e) {
                logger.error("Error during green box detection", e);
            }
        }

        // Try tissue detection - this might need the original image or can work with cropped
        MacroImageAnalyzer.MacroAnalysisResult tissueResult = null;
        try {
            tissueResult = MacroImageAnalyzer.analyzeMacroImage(
                    gui.getImageData(), config.thresholdMethod(), config.thresholdParams());

            if (tissueResult != null) {
                logger.info(
                        "Tissue analysis found {} regions",
                        tissueResult.getTissueRegions().size());
            }
        } catch (Exception e) {
            logger.error("Error during tissue analysis", e);
        }

        return new MacroImageResults(
                greenBoxResult,
                tissueResult,
                greenBoxTransform,
                macroWidth,
                macroHeight,
                croppedResult.getCropOffsetX(),
                croppedResult.getCropOffsetY(),
                originalMacroWidth,
                originalMacroHeight,
                dataBounds,
                processedMacroImage, // Add this
                flipX,
                flipY);
    }

    /**
     * Processes the alignment after detection is complete.
     * ENHANCED: Uses early-detected bounds for proper alignment.
     */
    private static void processAlignmentWithProject(
            QuPathGUI gui, CombinedConfig combinedConfig, AffineTransformManager transformManager) {

        Platform.runLater(() -> {
            try {
                var sampleSetup = combinedConfig.sampleSetup();
                var alignConfig = combinedConfig.alignmentConfig();
                var detectionResults = combinedConfig.macroImageResults();
                var selectedScanner = combinedConfig.selectedScanner();
                var selectedScannerConfigPath = combinedConfig.selectedScannerConfigPath();

                // Create a mutable holder for detection results that may be updated
                final MacroImageResults[] detectionResultsHolder = {detectionResults};

                // Flip comes from the orientation dialog answered by the user at workflow start.
                boolean flipX = combinedConfig.macroFlip().flipX();
                boolean flipY = combinedConfig.macroFlip().flipY();
                logger.info("Using flip settings from orientation dialog: flipX={}, flipY={}", flipX, flipY);
                // Override with entry metadata if available
                if (gui.getProject() != null && gui.getImageData() != null) {
                    @SuppressWarnings("unchecked")
                    Project<BufferedImage> proj = (Project<BufferedImage>) gui.getProject();
                    var currentEntry = proj.getEntry(gui.getImageData());
                    boolean[] entryParity = ImageMetadataManager.bakedParity(currentEntry);
                    if (currentEntry != null && (entryParity[0] || entryParity[1])) {
                        flipX = entryParity[0];
                        flipY = entryParity[1];
                        logger.info("Using flip state from entry metadata: flipX={}, flipY={}", flipX, flipY);
                    }
                }

                Map<String, Object> projectDetails;

                if (gui.getProject() == null) {
                    // Create new project
                    String imagePath =
                            MinorFunctions.extractFilePath(gui.getImageData().getServerPath());

                    if (imagePath == null) {
                        UIFunctions.notifyUserOfError("Cannot extract image path", "Import Error");
                        return;
                    }

                    Project<BufferedImage> project = QPProjectFunctions.createProject(
                            sampleSetup.projectsFolder().getAbsolutePath(), sampleSetup.sampleName());

                    if (project == null) {
                        UIFunctions.notifyUserOfError("Failed to create project", "Project Error");
                        return;
                    }

                    gui.setProject(project);

                    QPProjectFunctions.addImageToProject(
                            new File(imagePath),
                            project,
                            flipX,
                            flipY,
                            null // No modality info in alignment workflow - use auto-detection
                            );

                    gui.refreshProject();

                    // Find and open the entry
                    var entries = project.getImageList();
                    var newEntry = entries.stream()
                            .filter(e -> e.getImageName().equals(new File(imagePath).getName()))
                            .findFirst()
                            .orElse(null);

                    if (newEntry != null) {
                        // Stamp the source microscope/scanner that produced this
                        // macro image so cross-system alignment workflows can
                        // recover the origin scope. selectedScanner is the user's
                        // explicit choice from MicroscopeSelectionDialog (e.g.
                        // "Ocus40").
                        if (selectedScanner != null && !selectedScanner.isEmpty()) {
                            try {
                                newEntry.getMetadata()
                                        .put(
                                                qupath.ext.qpsc.utilities.ImageMetadataManager.SOURCE_MICROSCOPE,
                                                selectedScanner);
                                project.syncChanges();
                                logger.info("Stamped source_microscope='{}' on alignment macro image", selectedScanner);
                            } catch (Exception metaEx) {
                                logger.warn(
                                        "Could not stamp source_microscope on macro image: {}", metaEx.getMessage());
                            }
                        }
                        gui.openImageEntry(newEntry);
                        logger.info("Reopened image with flips applied");
                    }

                    projectDetails = QPProjectFunctions.getCurrentProjectInformation(
                            sampleSetup.projectsFolder().getAbsolutePath(),
                            sampleSetup.sampleName(),
                            sampleSetup.modality());
                } else {
                    // Use existing project - derive folder and name from the project path
                    // instead of relying on the sample setup dialog values
                    File projectDir = gui.getProject().getPath().toFile().getParentFile();
                    String projectsFolderPath = projectDir.getParent();
                    String sampleName = projectDir.getName();
                    logger.info("Using existing project: name='{}', folder='{}'", sampleName, projectsFolderPath);

                    projectDetails = QPProjectFunctions.getCurrentProjectInformation(
                            projectsFolderPath, sampleName, sampleSetup.modality());
                }

                // Show the non-modal orientation dialog. Toggling a checkbox creates (or finds)
                // the matching flipped duplicate and switches the QuPath viewer to it, so the
                // user can verify against the Live View before clicking OK. The captured answer
                // becomes the workflow's macroFlip and is saved into the preset later.
                @SuppressWarnings("unchecked")
                Project<BufferedImage> projectForFlip = (Project<BufferedImage>) gui.getProject();
                final Map<String, Object> finalProjectDetails = projectDetails;
                final String sampleNameForFlip = sampleSetup.sampleName();

                MacroOrientationDialog.MacroFlip seedFlip = FlipResolver.seedFlipForNewAlignment(
                                transformManager,
                                selectedScanner,
                                MicroscopeConfigManager.getInstance(
                                                QPPreferenceDialog.getMicroscopeConfigFileProperty())
                                        .getString("microscope", "name"))
                        .map(arr -> new MacroOrientationDialog.MacroFlip(arr[0], arr[1]))
                        .orElse(combinedConfig.macroFlip());

                java.util.function.BiFunction<Boolean, Boolean, CompletableFuture<?>> onToggle =
                        (newFlipX, newFlipY) -> {
                            if (projectForFlip == null) {
                                logger.warn("No project available to switch flipped entry on toggle");
                                return CompletableFuture.completedFuture(null);
                            }
                            logger.info("Orientation dialog toggle: flipX={}, flipY={}", newFlipX, newFlipY);
                            return showOrientation(gui, projectForFlip, sampleNameForFlip, newFlipX, newFlipY)
                                    .whenComplete((ok, ex) -> {
                                        if (ex != null) {
                                            logger.error(
                                                    "Failed to switch flipped entry on toggle: {}", ex.getMessage());
                                        } else {
                                            logger.info(
                                                    "validateAndFlipIfNeeded({}, {}) -> {}", newFlipX, newFlipY, ok);
                                        }
                                    });
                        };

                MacroOrientationDialog.show(gui.getStage(), seedFlip, onToggle).thenAccept(finalFlip -> {
                    if (finalFlip == null) {
                        logger.info("User canceled at orientation step");
                        Platform.runLater(() -> {
                            UIFunctions.notifyUserOfError(
                                    "Alignment canceled at orientation step.", "Alignment Canceled");
                        });
                        return;
                    }
                    logger.info("Orientation captured: flipX={}, flipY={}", finalFlip.flipX(), finalFlip.flipY());
                    // Ensure the right entry is open one more time (idempotent if already correct)
                    showOrientation(gui, projectForFlip, sampleNameForFlip, finalFlip.flipX(), finalFlip.flipY())
                            .whenComplete((ok, ex) -> Platform.runLater(() -> continueAlignmentAfterFlip(
                                    gui,
                                    sampleSetup,
                                    alignConfig,
                                    detectionResultsHolder,
                                    selectedScanner,
                                    selectedScannerConfigPath,
                                    finalProjectDetails,
                                    transformManager,
                                    finalFlip)));
                });

            } catch (Exception e) {
                logger.error("Error in alignment workflow", e);
                UIFunctions.notifyUserOfError("Alignment error: " + e.getMessage(), "Alignment Error");
            }
        });
    }

    /**
     * Shows the entry whose flip, relative to the ORIGINAL scan, is {@code (flipX, flipY)}.
     *
     * <p>{@link ImageFlipHelper#validateAndFlipIfNeeded} does nothing when a camera-view entry is
     * already open, and nothing for {@code (false, false)}, so with "(Camera View)" open the
     * orientation dialog could neither switch flips nor return to the original: the answer it
     * recorded could differ from the image on screen. Return to the original first,
     * then apply the flip from there.
     */
    private static CompletableFuture<Boolean> showOrientation(
            QuPathGUI gui, Project<BufferedImage> project, String sampleName, boolean flipX, boolean flipY) {
        ProjectImageEntry<BufferedImage> open =
                gui.getImageData() != null ? project.getEntry(gui.getImageData()) : null;
        CompletableFuture<Boolean> atOriginal = CompletableFuture.completedFuture(true);
        if (open != null && ImageMetadataManager.isCameraView(open)) {
            String baseName = ImageMetadataManager.getBaseImage(open);
            ProjectImageEntry<BufferedImage> original =
                    baseName != null ? ImageMetadataManager.findSiblingWithFlip(project, baseName, false, false) : null;
            // Already showing the right Camera View: nothing to do. Without this, OK would go back
            // to the original and flip again, a needless second load.
            if (original != null
                    && ImageFlipHelper.builtParity(open)
                            .equals(ImageFlipHelper.cameraViewBake(original, flipX, flipY))) {
                logger.info("Orientation: '{}' already shows flip ({}, {})", open.getImageName(), flipX, flipY);
                return CompletableFuture.completedFuture(true);
            }
            if (original != null && original != open) {
                logger.info("Orientation: returning to the original scan '{}' first", original.getImageName());
                atOriginal = ImageFlipHelper.openEntryAndAwaitInstall(gui, original);
            }
        }
        return atOriginal.thenCompose(
                ignored -> ImageFlipHelper.validateAndFlipIfNeeded(gui, project, sampleName, flipX, flipY));
    }

    /**
     * Continues the alignment workflow after the image flip (if any) has completed.
     * This is extracted as a separate method to avoid blocking the FX thread while
     * waiting for the flipped image to load.
     */
    private static void continueAlignmentAfterFlip(
            QuPathGUI gui,
            SampleSetupResult sampleSetup,
            MacroImageController.AlignmentConfig alignConfig,
            MacroImageResults[] detectionResultsHolder,
            String selectedScanner,
            String selectedScannerConfigPath,
            Map<String, Object> projectDetails,
            AffineTransformManager transformManager,
            MacroOrientationDialog.MacroFlip macroFlip) {
        try {
            // Flip comes from the orientation dialog answered at workflow start. If the user is
            // already viewing a flipped entry whose metadata says otherwise, prefer the metadata.
            boolean flipX = macroFlip != null ? macroFlip.flipX() : false;
            boolean flipY = macroFlip != null ? macroFlip.flipY() : false;
            if (gui.getProject() != null && gui.getImageData() != null) {
                @SuppressWarnings("unchecked")
                Project<BufferedImage> proj = (Project<BufferedImage>) gui.getProject();
                var currentEntry = proj.getEntry(gui.getImageData());
                boolean[] entryParity = ImageMetadataManager.bakedParity(currentEntry);
                if (currentEntry != null && (entryParity[0] || entryParity[1])) {
                    flipX = entryParity[0];
                    flipY = entryParity[1];
                    logger.info("Using flip state from entry metadata: flipX={}, flipY={}", flipX, flipY);
                }
            }
            logger.info("continueAlignmentAfterFlip: flipX={}, flipY={}", flipX, flipY);

            // Only run tissue detection if there are no existing annotations
            boolean hasExistingAnnotations =
                    !gui.getViewer().getHierarchy().getAnnotationObjects().isEmpty();
            if (hasExistingAnnotations) {
                logger.info(
                        "Existing annotations found ({} total), skipping tissue detection",
                        gui.getViewer().getHierarchy().getAnnotationObjects().size());
            } else if (!runTissueDetectionScript(gui)) {
                // Image type unset -- actionable message already shown; abort
                // cleanly instead of proceeding to an empty tile-selection step.
                return;
            }

            // Get stage axis inversion settings (not optical flip -- see CLAUDE.md).
            // Read via the composite StagePolarity enum so all call sites agree.
            qupath.ext.qpsc.geometry.StagePolarity stagePolarity = StagePolarity.current();
            boolean stageInvertedX = stagePolarity.invertX;
            boolean stageInvertedY = stagePolarity.invertY;

            // Get macro pixel size using the SELECTED SCANNER config
            double macroPixelSize;
            try {
                // Load the scanner configuration directly
                Map<String, Object> scannerConfig = YamlMaps.loadYamlFile(selectedScannerConfigPath);
                Double pixelSize = YamlMaps.getYamlDouble(scannerConfig, "macro", "pixel_size_um");

                if (pixelSize == null || pixelSize <= 0) {
                    String error = String.format(
                            "Scanner '%s' has no valid macro pixel size configured. "
                                    + "This is required for accurate alignment. "
                                    + "Please add 'macro: pixel_size_um:' to the scanner configuration.",
                            selectedScanner);
                    logger.error(error);
                    UIFunctions.notifyUserOfError(error + "\n\nCannot proceed with alignment.", "Configuration Error");
                    return;
                }

                macroPixelSize = pixelSize;
                logger.info(
                        "Using macro pixel size {} um from scanner '{}' configuration",
                        macroPixelSize,
                        selectedScanner);
            } catch (Exception e) {
                logger.error("Failed to get macro pixel size: {}", e.getMessage());
                UIFunctions.notifyUserOfError(
                        e.getMessage() + "\n\nCannot proceed with alignment.", "Configuration Error");
                return;
            }

            double mainPixelSize =
                    gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();

            // Create tiles for manual alignment
            String tempTileDirectory = (String) projectDetails.get("tempTileDirectory");
            String modeWithIndex = (String) projectDetails.get("imagingModeWithIndex");

            // Create tiles for alignment (in full resolution coordinates).
            // If no annotation matched (or tile creation was canceled/failed),
            // abort here with a single actionable message rather than advancing
            // to tile selection with an empty grid.
            boolean tilesCreated = createAlignmentTiles(
                    gui,
                    sampleSetup,
                    tempTileDirectory,
                    modeWithIndex,
                    stageInvertedX,
                    stageInvertedY,
                    null, // Pass null for bounds
                    selectedScannerConfigPath,
                    macroFlip);
            if (!tilesCreated) {
                logger.warn("Alignment aborted: no alignment tiles were created.");
                removeAlignmentTiles(gui);
                UIFunctions.notifyUserOfError(
                        "Microscope Alignment needs at least one annotation to place reference tiles in.\n\n"
                                + "Draw an annotation around some tissue (any class, or none), then re-run "
                                + "Microscope Alignment.",
                        "Alignment: no annotations");
                return;
            }

            // Build an existing transform estimate for auto-move (if refining an existing transform)
            AffineTransform existingTransformEstimate = null;
            if (alignConfig.useExistingTransform()
                    && alignConfig.selectedTransform() != null
                    && detectionResultsHolder[0].greenBoxTransform() != null) {
                AffineTransform macroToStage = alignConfig.selectedTransform().getTransform();
                AffineTransform macroFlippedToFullRes = detectionResultsHolder[0].greenBoxTransform();
                existingTransformEstimate = TransformationFunctions.buildFullResToStageEstimate(
                        macroToStage, macroFlippedToFullRes, mainPixelSize);
                if (existingTransformEstimate != null) {
                    logger.info("Built fullRes->stage estimate for auto-move during alignment");
                } else {
                    logger.info("Could not build transform estimate, falling back to manual navigation");
                }
            }

            // The scaling transform sign must account for BOTH stage inversion AND
            // optical flip. When the image is flipped in QuPath, the pixel coordinates
            // are reversed relative to physical slide coordinates, which has the same
            // When viewing the FLIPPED image (ensured via ImageFlipHelper earlier),
            // the pixel coordinates are already in the optically correct space.
            // The pixel-to-stage transform only needs stage axis inversion --
            // the optical flip is already "baked in" by the flipped image entry.
            // Do NOT XOR flip with stageInvert here; that double-applies the flip.
            logger.info(
                    "Alignment on flipped image: stageInverted=({}, {}), "
                            + "optical flip already applied via flipped image entry",
                    stageInvertedX,
                    stageInvertedY);

            // Setup manual transform - this returns a full-res->stage transform
            AffineTransformationController.setupAffineTransformationAndValidationGUI(
                            mainPixelSize, existingTransformEstimate)
                    .thenCompose(fullResToStageTransform -> {
                        if (fullResToStageTransform == null) {
                            logger.info("Transform setup canceled");
                            removeAlignmentTiles(gui);
                            return CompletableFuture.completedFuture(null);
                        }

                        logger.info("Alignment transform complete (full-res->stage): {}", fullResToStageTransform);

                        // Evaluate alignment quality before saving
                        AlignmentQuality quality = evaluateAlignment(fullResToStageTransform, mainPixelSize);
                        logger.info(
                                "Alignment quality: scaleX={}, scaleY={}, expected={}, "
                                        + "maxResidual={} um, points={}, warnings={}",
                                String.format("%.6f", quality.scaleX()),
                                String.format("%.6f", quality.scaleY()),
                                String.format("%.6f", quality.expectedScale()),
                                String.format("%.1f", quality.maxResidualUm()),
                                quality.numPoints(),
                                quality.hasWarnings());

                        // Show validation dialog and wait for user decision
                        return showValidationDialog(quality).thenAccept(userAccepted -> {
                            if (!Boolean.TRUE.equals(userAccepted)) {
                                logger.info("User canceled alignment after reviewing quality summary");
                                removeAlignmentTiles(gui);
                                return;
                            }

                            // Set the current transform for immediate use
                            MicroscopeController.getInstance().setCurrentTransform(fullResToStageTransform);

                            // Create and save the general macro->stage transform
                            saveGeneralTransform(
                                    gui,
                                    alignConfig,
                                    fullResToStageTransform,
                                    detectionResultsHolder[0],
                                    macroPixelSize,
                                    transformManager,
                                    selectedScanner,
                                    macroFlip);

                            removeAlignmentTiles(gui);
                        });
                    })
                    .exceptionally(ex -> {
                        logger.error("Error in transform setup", ex);
                        removeAlignmentTiles(gui);
                        Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                "Transform setup failed: " + ex.getMessage(), "Transform Error"));
                        return null;
                    });

        } catch (Exception e) {
            logger.error("Error processing alignment", e);
            UIFunctions.notifyUserOfError("Failed to process alignment: " + e.getMessage(), "Alignment Error");
        }
    }

    /**
     * Creates tiles for alignment based on available annotations.
     * ENHANCED: Now accepts bounds parameter for proper tile placement.
     */
    /**
     * @return {@code true} when alignment tiles were created for at least one
     *         annotation; {@code false} when the image has no area annotation at
     *         all, or tile creation was canceled/failed. Annotations of the
     *         configured collection classes are preferred, then Tissue, then the
     *         other valid classes, then any area annotation. On {@code false} the caller must abort rather
     *         than advance to tile selection with an empty grid.
     */
    private static boolean createAlignmentTiles(
            QuPathGUI gui,
            SampleSetupResult sampleSetup,
            String tempTileDirectory,
            String modeWithIndex,
            boolean stageInvertedX,
            boolean stageInvertedY,
            Rectangle dataBounds,
            String selectedScannerConfigPath,
            MacroOrientationDialog.MacroFlip macroFlip) {

        // Flip comes from the orientation dialog answered at workflow start.
        boolean flipX = macroFlip != null ? macroFlip.flipX() : false;
        boolean flipY = macroFlip != null ? macroFlip.flipY() : false;
        logger.info(
                "Creating alignment tiles: opticalFlip=({}, {}), stageInverted=({}, {})",
                flipX,
                flipY,
                stageInvertedX,
                stageInvertedY);

        // ENHANCED: Use data bounds for tile creation if available
        Rectangle boundsForTiling = dataBounds;
        if (boundsForTiling == null) {
            // Fallback to full image
            boundsForTiling = new Rectangle(
                    0,
                    0,
                    gui.getImageData().getServer().getWidth(),
                    gui.getImageData().getServer().getHeight());
        }
        logger.info(
                "Using data bounds for tiling: x={}, y={}, width={}, height={}",
                boundsForTiling.x,
                boundsForTiling.y,
                boundsForTiling.width,
                boundsForTiling.height);

        var allAnnotations = gui.getViewer().getHierarchy().getAnnotationObjects();

        // Highest-priority filter: the user's currently configured collection
        // classes. This matches what the Existing Image Workflow tiles, so
        // the alignment-time tile grid covers the exact regions the user is
        // about to acquire.
        List<String> collectionClasses = PersistentPreferences.getSelectedAnnotationClasses();
        if (collectionClasses != null && !collectionClasses.isEmpty()) {
            var collectionAnnotations = allAnnotations.stream()
                    .filter(a -> a.getClassification() != null && collectionClasses.contains(a.getClassification()))
                    .toList();
            if (!collectionAnnotations.isEmpty()) {
                logger.info(
                        "Found {} annotation(s) matching configured collection classes {} for tiling",
                        collectionAnnotations.size(),
                        collectionClasses);
                return createTilesForAnnotations(
                        gui,
                        collectionAnnotations,
                        sampleSetup,
                        tempTileDirectory,
                        modeWithIndex,
                        stageInvertedX,
                        stageInvertedY);
            }
            logger.info(
                    "No annotations match configured collection classes {} -- falling back to Tissue / valid classes",
                    collectionClasses);
        }

        // Tissue-specific fallback (legacy alignment-only entry point: user
        // ran microscope alignment without first running an existing-image
        // workflow that sets collection classes).
        var tissueAnnotations = allAnnotations.stream()
                .filter(a -> a.getClassification() != null && "Tissue".equals(a.getClassification()))
                .toList();
        if (!tissueAnnotations.isEmpty()) {
            logger.info("Found {} tissue annotations for tiling", tissueAnnotations.size());
            return createTilesForAnnotations(
                    gui,
                    tissueAnnotations,
                    sampleSetup,
                    tempTileDirectory,
                    modeWithIndex,
                    stageInvertedX,
                    stageInvertedY);
        }

        // Then any valid (Tissue / Scanned Area / Bounding Box) annotation class.
        var annotations = allAnnotations.stream()
                .filter(a -> a.getClassification() != null && VALID_ANNOTATION_CLASSES.contains(a.getClassification()))
                .toList();
        if (!annotations.isEmpty()) {
            logger.info("Found {} annotations for tiling (non-tissue)", annotations.size());
            return createTilesForAnnotations(
                    gui, annotations, sampleSetup, tempTileDirectory, modeWithIndex, stageInvertedX, stageInvertedY);
        }

        // Finally, any area annotation, classified or not. Microscope Alignment only needs
        // somewhere to put reference tiles; requiring a particular class stopped it on slides
        // whose annotations were unclassified or used other names ("Error during Alignment:
        // no annotations"). The class-based passes above still win when they
        // match, so a slide with a Tissue annotation tiles only that.
        var anyArea = allAnnotations.stream()
                .filter(a -> a.getROI() != null && a.getROI().isArea())
                .toList();
        if (!anyArea.isEmpty()) {
            logger.info(
                    "No annotation of a preferred class; tiling all {} area annotation(s) for alignment",
                    anyArea.size());
            return createTilesForAnnotations(
                    gui, anyArea, sampleSetup, tempTileDirectory, modeWithIndex, stageInvertedX, stageInvertedY);
        }

        // No matching annotation of any accepted class. Return false so the caller
        // aborts cleanly and shows a single, actionable message. Deliberately do
        // NOT notify here: an APPLICATION_MODAL error would fire AFTER the workflow
        // had already opened the always-on-top tile-selection stage, so it would sink
        // behind that stage while the caller pressed on with an empty tile grid.
        // Messaging lives at the call site, before any tile-selection window exists.
        logger.warn("The image has no area annotations; alignment tiles not created");
        return false;
    }

    /**
     * @return {@code true} only when detection tiles were actually created;
     *         {@code false} when the operator canceled a validation dialog or
     *         tile creation failed. The caller must not proceed to the
     *         tile-selection step on {@code false}.
     */
    private static boolean createTilesForAnnotations(
            QuPathGUI gui,
            List<PathObject> annotations,
            SampleSetupResult sampleSetup,
            String tempTileDirectory,
            String modeWithIndex,
            boolean stageInvertedX,
            boolean stageInvertedY) {

        // Block alignment-tile creation if MicroManager's pixel size disagrees with the
        // sample-setup objective. Tile FOV is computed from the chosen objective; a mismatch
        // would lay out alignment tiles at the wrong stride.
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
            double configPx = mgr.getPixelSize(sampleSetup.objective(), sampleSetup.detector());
            if (!QPScopeChecks.validateObjectivePixelSize(
                    sampleSetup.objective(), sampleSetup.detector(), sampleSetup.modality(), configPx)) {
                logger.info("Alignment canceled by objective pixel-size mismatch");
                return false;
            }
            if (!QPScopeChecks.validateCameraRoi(sampleSetup.detector())) {
                logger.info("Alignment canceled by camera ROI mismatch");
                return false;
            }
        } catch (Exception ex) {
            logger.warn("Could not validate pixel size before alignment tiling: {}", ex.getMessage());
            // Non-fatal -- proceed with alignment
        }

        try {
            // Delegate to TilingUtilities with explicit stage inversion parameters
            // These control tile positioning in the grid to match stage coordinate system
            TilingUtilities.createTilesForAnnotations(
                    annotations, sampleSetup, tempTileDirectory, modeWithIndex, stageInvertedX, stageInvertedY);

            logger.info(
                    "Created detection tiles for alignment (stageInvertedX={}, stageInvertedY={})",
                    stageInvertedX,
                    stageInvertedY);
            return true;

        } catch (IOException e) {
            logger.error("Failed to create tiles", e);
            UIFunctions.notifyUserOfError("Failed to create tiles: " + e.getMessage(), "Tiling Error");
            return false;
        } catch (IllegalArgumentException e) {
            logger.error("Invalid tile configuration", e);
            UIFunctions.notifyUserOfError("Invalid tile configuration: " + e.getMessage(), "Configuration Error");
            return false;
        }
    }

    /**
     * Removes all detection objects (alignment tiles) from the image hierarchy.
     * Called at the end of the alignment workflow to clean up temporary tiles.
     */
    private static void removeAlignmentTiles(QuPathGUI gui) {
        try {
            var hierarchy = gui.getViewer().getHierarchy();
            var detections = hierarchy.getDetectionObjects();
            if (!detections.isEmpty()) {
                logger.info("Removing {} alignment tiles from hierarchy", detections.size());
                hierarchy.removeObjects(detections, true);
            }
        } catch (Exception e) {
            logger.warn("Failed to remove alignment tiles: {}", e.getMessage());
        }
    }

    /**
     * Saves a general macro-to-stage transform that maps coordinates from the source scanner's
     * macro image to the target microscope's stage coordinates.
     *
     * <p>The transform is created by:</p>
     * <ol>
     *   <li>Finding the green box center in the macro image</li>
     *   <li>Finding the corresponding data region center in the full-resolution image</li>
     *   <li>Using the manual alignment to map that center to stage coordinates</li>
     *   <li>Creating a transform that aligns these centers with the macro pixel size as scale</li>
     * </ol>
     *
     * @param gui The QuPath GUI instance
     * @param config Alignment configuration including transform name and parameters
     * @param fullResToStageTransform The manually-aligned transform from full-res to stage coordinates
     * @param macroImageResults Detection results from the macro image analysis
     * @param macroPixelSize Physical size of macro pixels in micrometers (typically 81.0)
     * @param transformManager Manager for saving transform presets
     * @param selectedScanner Name of the source scanner that created the macro image
     */
    private static void saveGeneralTransform(
            QuPathGUI gui,
            MacroImageController.AlignmentConfig config,
            AffineTransform fullResToStageTransform,
            MacroImageResults macroImageResults,
            double macroPixelSize,
            AffineTransformManager transformManager,
            String selectedScanner,
            MacroOrientationDialog.MacroFlip macroFlip) {

        try {
            // Step 1: Get or detect data bounds (required for accurate alignment).
            //
            // SAFETY: Do NOT fall back to full image dimensions here. The macro->stage transform
            // is built from the green-box center mapped to the data-region center; using the wrong
            // data region produces stage commands that can drive the objective to the slide LABEL
            // or off-slide entirely on a real microscope. Fail loudly so the user is forced to set
            // the tissue-detection script or otherwise produce real bounds.
            Rectangle dataBounds = macroImageResults.dataBounds();
            if (dataBounds == null) {
                String classifierPath = QPPreferenceDialog.getDataBoundsClassifierProperty();
                if (classifierPath != null && !classifierPath.isBlank()) {
                    logger.info("Detecting data bounds via classifier: {}", classifierPath);
                    final String classifierPathFinal = classifierPath;
                    dataBounds = UIFunctions.executeWithProgress(
                            "Processing Image",
                            "Detecting image boundaries...\nAnalyzing image data - this may take a moment for large images.",
                            () -> ImageProcessing.detectImageDataBounds(gui, classifierPathFinal));
                } else {
                    logger.warn("Data Bounds Classifier preference is not set; cannot auto-detect data bounds.");
                }

                if (dataBounds == null) {
                    String problem = ImageProcessing.dataBoundsClassifierProblem(classifierPath);
                    throw new IllegalStateException(
                            problem != null
                                    ? problem
                                    : "The Data Bounds Classifier found no scanned-data region in this image. "
                                            + "Check that it is the right classifier for this scanner.");
                }
            }

            // Data dimensions represent the actual tissue area excluding padding
            int fullResWidth = dataBounds.width;
            int fullResHeight = dataBounds.height;
            logger.info(
                    "Using data bounds: {}x{} at ({}, {})", fullResWidth, fullResHeight, dataBounds.x, dataBounds.y);

            // Step 2: Verify green box detection exists
            if (macroImageResults.greenBoxResult() == null
                    || macroImageResults.greenBoxResult().getDetectedBox() == null) {
                throw new IllegalStateException("Green box detection is required for alignment");
            }

            ROI greenBox = macroImageResults.greenBoxResult().getDetectedBox();

            // Step 3: Log key measurements for debugging
            logger.info("=== TRANSFORM CALCULATION ===");
            logger.info("Macro pixel size: {} um/pixel", macroPixelSize);
            logger.info(
                    "Green box: ({}, {}) size {} x {} pixels",
                    greenBox.getBoundsX(),
                    greenBox.getBoundsY(),
                    greenBox.getBoundsWidth(),
                    greenBox.getBoundsHeight());
            logger.info("Data region: {} x {} pixels", fullResWidth, fullResHeight);

            // Calculate and log the scale relationship
            double fullResPixelSize =
                    gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();
            double pixelScale = macroPixelSize / fullResPixelSize;
            logger.info("Scale relationship: {} macro pixels = 1 full-res pixel", pixelScale);

            // Step 4: Calculate center points
            // Green box center in macro image coordinates.
            //
            // The saved macro->stage transform must operate in the SAME pixel
            // frame the Stage Map renders in -- i.e. the orientation-dialog
            // macroFlip frame. The Stage Map applies macroFlip to the macro
            // before drawing, then runs clicks through this transform to drive
            // the stage. If the transform was built in a different frame, the
            // overlay positions are wrong AND clicks land at wrong stage
            // coords.
            //
            // performDetection runs early (before the orientation dialog), so
            // the green box was detected in whatever frame the open entry
            // happened to be in: (false,false) when the un-flipped entry was
            // open, or the entry's metadata flips when the flipped one was.
            // Reconcile here: if the detection-time flip differs from the
            // final macroFlip, mirror the green-box position into the final
            // frame.
            double greenBoxCenterX = greenBox.getBoundsX() + greenBox.getBoundsWidth() / 2.0;
            double greenBoxCenterY = greenBox.getBoundsY() + greenBox.getBoundsHeight() / 2.0;

            boolean detectedFlipX = macroImageResults.greenBoxDetectedWithFlipX();
            boolean detectedFlipY = macroImageResults.greenBoxDetectedWithFlipY();
            boolean finalFlipX = macroFlip != null && macroFlip.flipX();
            boolean finalFlipY = macroFlip != null && macroFlip.flipY();
            int macroW = macroImageResults.macroWidth();
            int macroH = macroImageResults.macroHeight();
            if (detectedFlipX != finalFlipX) {
                double mirrored = macroW - greenBoxCenterX;
                logger.info(
                        "Green box X frame mismatch: detected with flipX={} but final macroFlip.x={}; mirroring {} -> {}",
                        detectedFlipX,
                        finalFlipX,
                        greenBoxCenterX,
                        mirrored);
                greenBoxCenterX = mirrored;
            }
            if (detectedFlipY != finalFlipY) {
                double mirrored = macroH - greenBoxCenterY;
                logger.info(
                        "Green box Y frame mismatch: detected with flipY={} but final macroFlip.y={}; mirroring {} -> {}",
                        detectedFlipY,
                        finalFlipY,
                        greenBoxCenterY,
                        mirrored);
                greenBoxCenterY = mirrored;
            }

            // Data region center in full-resolution image coordinates
            double fullResCenterX = dataBounds.x + dataBounds.width / 2.0;
            double fullResCenterY = dataBounds.y + dataBounds.height / 2.0;
            logger.info("Green box center: ({}, {})", greenBoxCenterX, greenBoxCenterY);
            logger.info("Data region center: ({}, {})", fullResCenterX, fullResCenterY);

            // Step 5: Transform data center to stage coordinates using manual alignment
            Point2D fullResCenter = new Point2D.Double(fullResCenterX, fullResCenterY);
            Point2D stageCenter = new Point2D.Double();
            fullResToStageTransform.transform(fullResCenter, stageCenter);
            logger.info("Data center maps to stage: ({}, {})", stageCenter.getX(), stageCenter.getY());

            // Step 6: Create the macro-to-stage transform
            // This transform will map macro pixel coordinates directly to stage micrometers
            AffineTransform macroToStageTransform = new AffineTransform();

            // The correct order for the transform:
            // 1. Translate green box center to origin (in pixels)
            // 2. Scale from pixels to micrometers
            // 3. Translate to stage position (in micrometers)

            // The macro->stage scale must agree in sign with the full-res->stage
            // scale: both inputs (flipped macro, flipped full-res) live in the
            // same optically-flipped pixel frame, so the sign that maps "right
            // in the displayed image" to "stage direction" is identical for
            // both. Magnitude differs only by the macro/full-res pixel ratio.
            //
            // Source of truth: pull the sign from fullResToStageTransform. This
            // avoids re-deriving stageInverted/flip XOR rules at this site and
            // stays correct if upstream changes how the full-res scale is built
            // (e.g. when alignment runs on the unflipped vs flipped image).
            // Pre-fix bug: this site hard-coded positive macroPixelSize, so on
            // OWS3 (stage inverted on both axes, alignment on flipped image)
            // full-res scale was -0.250552 but macro scale was +81 -- the same
            // slide point mapped to different stage points depending on which
            // transform you went through, and the Stage Map overlay landed in
            // the wrong place.
            double scaleSignX = Math.signum(fullResToStageTransform.getScaleX());
            double scaleSignY = Math.signum(fullResToStageTransform.getScaleY());
            double sxMacro = (scaleSignX == 0 ? 1.0 : scaleSignX) * macroPixelSize;
            double syMacro = (scaleSignY == 0 ? 1.0 : scaleSignY) * macroPixelSize;
            logger.info("Macro->stage scale signs derived from fullRes->stage: sx={}, sy={}", scaleSignX, scaleSignY);

            // Since AffineTransform methods apply in reverse order, we do:
            // First: translate to stage position
            macroToStageTransform.translate(stageCenter.getX(), stageCenter.getY());
            // Second: scale pixels to micrometers (sign matches fullRes->stage)
            macroToStageTransform.scale(sxMacro, syMacro);
            // Third: move green box center to origin
            macroToStageTransform.translate(-greenBoxCenterX, -greenBoxCenterY);

            logger.info("Transform created:");
            logger.info(
                    "  Green box center ({}, {}) pixels -> Stage center ({}, {}) um",
                    greenBoxCenterX,
                    greenBoxCenterY,
                    stageCenter.getX(),
                    stageCenter.getY());

            // Step 7: Validate the transform
            // Log some key point transformations for debugging
            TransformationFunctions.logTransformDetails("Macro->Stage", macroToStageTransform);

            // Check if transform produces valid stage coordinates
            boolean isValid = TransformationFunctions.validateTransform(
                    macroToStageTransform,
                    macroImageResults.macroWidth(),
                    macroImageResults.macroHeight(),
                    -21000,
                    33000, // Stage X limits in micrometers
                    -9000,
                    11000 // Stage Y limits in micrometers
                    );

            if (!isValid) {
                logger.warn("Transform may produce out-of-bounds stage coordinates");
            }

            // Optional: Validate against ground truth if debug mode and data exists
            if (logger.isDebugEnabled()) {
                validateWithKnownGroundTruth(macroToStageTransform, fullResToStageTransform);
            }

            // Step 8: Save the transform
            String targetMicroscope = MicroscopeConfigManager.getInstance(
                            QPPreferenceDialog.getMicroscopeConfigFileProperty())
                    .getString("microscope", "name");
            String transformName = config.transformName();
            if (transformName == null || transformName.isBlank()) {
                transformName = AffineTransformManager.suggestPresetName(
                        selectedScanner,
                        QPPreferenceDialog.getMicroscopeConfigFileProperty(),
                        targetMicroscope,
                        java.time.LocalDate.now());
            }
            String pairName = transformManager.nameForPair(transformName, selectedScanner, targetMicroscope);
            if (!pairName.equals(transformName)) {
                logger.warn(
                        "Preset name '{}' belongs to another scanner/microscope pair; saving the {} -> {} "
                                + "preset as '{}' so that preset is kept",
                        transformName,
                        selectedScanner,
                        targetMicroscope,
                        pairName);
                transformName = pairName;
            }

            String description = String.format(
                    "Transform from %s macro to stage. Macro: %dx%d, Green box detected, Validation: %s",
                    selectedScanner,
                    macroImageResults.macroWidth(),
                    macroImageResults.macroHeight(),
                    isValid ? "PASSED" : "WARNING");

            // Capture the flip state from the orientation dialog answered at workflow start.
            // Flip is a (sourceScanner, targetMicroscope) pair property -- see FlipResolver.
            Boolean flipMacroXAtSave = macroFlip != null ? macroFlip.flipX() : null;
            Boolean flipMacroYAtSave = macroFlip != null ? macroFlip.flipY() : null;

            // Anchor metadata for transform-frame-immune Stage Map overlay
            // placement. greenBoxCenterX/Y here are post-mirror values, so they live in the orientation-dialog
            // flipped frame (the same frame the user sees when the Stage Map
            // displays the macro). stageCenter is fullResToStage applied to
            // the data-region center -- the alignment build anchor. Persisting
            // these explicitly means the Stage Map can place the overlay by
            // anchoring on the known-correct point and extending at the fixed
            // macroPixelSize, without re-applying the saved macro->stage
            // transform at points that may extrapolate badly.
            logger.info(
                    "Saved preset anchor: macro=({}, {}), stage=({}, {}), macroDims={}x{}, pixelSize={} um/px",
                    String.format("%.2f", greenBoxCenterX),
                    String.format("%.2f", greenBoxCenterY),
                    String.format("%.2f", stageCenter.getX()),
                    String.format("%.2f", stageCenter.getY()),
                    macroImageResults.macroWidth(),
                    macroImageResults.macroHeight(),
                    String.format("%.4f", macroPixelSize));

            AffineTransformManager.TransformPreset preset = new AffineTransformManager.TransformPreset(
                    transformName,
                    targetMicroscope,
                    selectedScanner,
                    macroToStageTransform,
                    description,
                    config.greenBoxParams(),
                    1.0, // zScale default (no Z scaling)
                    0.0, // zOffset default (no Z offset)
                    flipMacroXAtSave,
                    flipMacroYAtSave,
                    selectedScanner,
                    greenBoxCenterX,
                    greenBoxCenterY,
                    stageCenter.getX(),
                    stageCenter.getY(),
                    macroImageResults.macroWidth(),
                    macroImageResults.macroHeight(),
                    macroPixelSize);

            transformManager.savePreset(preset);
            // Persist source scanner so subsequent Stage Map opens default to it.
            if (selectedScanner != null && !selectedScanner.isEmpty()) {
                PersistentPreferences.setSelectedScanner(selectedScanner);
            }
            logger.info("Saved transform: {}", transformName);

            // Step 8.25: ALSO write a per-slide alignment JSON for the open entry.
            // The preset above is keyed (sourceScanner, targetMicroscope) and is the
            // "general" macro->stage transform. ExistingImageWorkflowV2 looks for a
            // per-slide JSON in alignmentFiles/<lookupKey>_<scope>_alignment.json on
            // startup (AlignmentHelper.checkForSlideAlignment) and falls through to
            // ManualAlignmentPath when none exists -- which then re-prompts the user
            // for three click-tile alignments, using the SCANNER's macro pixel size
            // (~81 um/px) instead of the slide's actual calibration, producing the
            // off-by-125x failure mode the orphaned-sibling guard exists to flag.
            //
            // Writing the per-slide JSON here closes that loop. The transform we
            // persist is fullResToStageTransform -- consumes the OPEN ENTRY's
            // pixel coords (matches the contract every other macro-path writer
            // follows: ManualAlignmentPath, ExistingAlignmentPath, and
            // saveRefinedAlignment all write open-entry-pixel->stage transforms
            // under the PIXEL_FRAME_MACRO tag; the tag's job is to exclude
            // PIXEL_FRAME_SUB sub-image transforms, not to assert literal macro
            // scale). flipMacroX/Y come from the open entry's metadata, matching
            // the bake-delta read site in AlignmentHelper.checkForSlideAlignment.
            try {
                if (gui.getProject() != null && gui.getImageData() != null) {
                    @SuppressWarnings("unchecked")
                    Project<java.awt.image.BufferedImage> project =
                            (Project<java.awt.image.BufferedImage>) gui.getProject();
                    String rawImageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
                    String lookupKey = rawImageName != null
                            ? AlignmentHelper.resolveMacroLookupKey(project, gui.getImageData(), rawImageName)
                            : null;
                    if (lookupKey != null) {
                        ProjectImageEntry<java.awt.image.BufferedImage> openEntry =
                                project.getEntry(gui.getImageData());
                        boolean[] openParity = ImageMetadataManager.bakedParity(openEntry);
                        boolean flipMacroX = openEntry != null && openParity[0];
                        boolean flipMacroY = openEntry != null && openParity[1];
                        String modality = PersistentPreferences.getLastModality();
                        String objective = qupath.ext.qpsc.state.ObjectiveState.getInstance()
                                .getObjective();
                        String detector = PersistentPreferences.getLastDetector();
                        AffineTransformManager.saveSlideAlignment(
                                project,
                                lookupKey,
                                modality,
                                fullResToStageTransform,
                                null,
                                flipMacroX,
                                flipMacroY,
                                AffineTransformManager.PIXEL_FRAME_MACRO,
                                objective,
                                detector,
                                null,
                                openEntry);
                        qupath.ext.qpsc.controller.workflow.SlidePlacementRecorder.record(
                                project, lookupKey, gui.getImageData(), fullResToStageTransform);
                        logger.info(
                                "Saved per-slide alignment for '{}' (modality={}, flipMacroX={}, flipMacroY={}, "
                                        + "objective={}, detector={}) -- Existing Image Acquisition will load this "
                                        + "directly without re-prompting for manual alignment",
                                lookupKey,
                                modality,
                                flipMacroX,
                                flipMacroY,
                                objective,
                                detector);
                    } else {
                        logger.warn("Skipping per-slide alignment save -- no image name available");
                    }
                } else {
                    logger.warn("Skipping per-slide alignment save -- no project or open image");
                }
            } catch (Exception slideEx) {
                logger.warn(
                        "Failed to write per-slide alignment alongside preset '{}': {}",
                        transformName,
                        slideEx.getMessage(),
                        slideEx);
            }

            // Step 8.5: Verify the saved preset round-trips correctly. This is the same path
            // the Stage Map will exercise next time it's opened: reload the manager from disk,
            // look up the preset by name, apply the saved macro->stage transform to the
            // captured green-box center, and confirm it produces the captured stage anchor.
            // If any check fails, the alignment is functionally broken at reuse time -- warn
            // the user immediately rather than letting them discover it during acquisition.
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            String verificationFailure = verifySavedPresetRoundTrip(
                    configPath, transformName, preset, greenBoxCenterX, greenBoxCenterY, stageCenter);

            // Step 9: Notify user
            String finalTransformName = transformName;
            String finalVerificationFailure = verificationFailure;
            Platform.runLater(() -> {
                if (finalVerificationFailure != null) {
                    UIFunctions.notifyUserOfError(
                            "Alignment was saved but failed reload-and-reuse verification:\n\n"
                                    + finalVerificationFailure
                                    + "\n\nThe Stage Map and downstream acquisitions may misposition the stage. "
                                    + "Re-run the alignment before acquiring.",
                            "Alignment Verification Failed");
                } else {
                    qupath.fx.dialogs.Dialogs.showInfoNotification(
                            "Transform Saved",
                            String.format("Successfully saved alignment transform: %s (verified)", finalTransformName));
                }
                qupath.ext.qpsc.ui.acquisition.AcquisitionWizardDialog.notifyCalibrationChanged();
            });

        } catch (Exception e) {
            logger.error("Failed to save transform", e);
            Platform.runLater(() -> {
                UIFunctions.notifyUserOfError(
                        "The alignment was not saved.\n\n" + e.getMessage(), "Alignment not saved");
            });
        }
    }

    /**
     * Verifies that a just-saved preset round-trips correctly through disk: reload the manager,
     * look up the preset by name, and confirm that
     * <ol>
     *   <li>the preset is present on disk under the expected name,</li>
     *   <li>the saved {@code AffineTransform} maps the captured green-box center to the
     *       captured stage anchor within {@code 1.0 um},</li>
     *   <li>the anchor metadata (greenBoxDisplayCenter, stageAnchor, macroPixelSizeUm)
     *       deserializes with the same values it was saved with,</li>
     *   <li>flip state and source scanner are preserved.</li>
     * </ol>
     *
     * <p>This catches a class of bug where the save itself appears to succeed (no exception),
     * but the reloaded preset is unusable -- e.g. Gson skipping a non-deserializable field, the
     * transform-frame logic producing a transform that doesn't honor the captured anchor, or
     * the in-memory and on-disk objects diverging. Without this check the user only finds out
     * during the next Stage Map open or acquisition.
     *
     * @param configPath        path to the microscope YAML (its parent dir holds saved_transforms.json)
     * @param transformName     name of the preset just saved
     * @param savedPreset       the in-memory preset object that was passed to savePreset()
     * @param expectedMacroX    the captured green-box X (macro pixels, displayed/flipped frame)
     * @param expectedMacroY    the captured green-box Y
     * @param expectedStage     the captured stage anchor (data-region center in stage um)
     * @return {@code null} if all checks pass, or a human-readable description of the first failure
     */
    private static String verifySavedPresetRoundTrip(
            String configPath,
            String transformName,
            AffineTransformManager.TransformPreset savedPreset,
            double expectedMacroX,
            double expectedMacroY,
            Point2D expectedStage) {
        if (configPath == null || configPath.isBlank()) {
            return "no microscope config path -- cannot reload to verify";
        }
        try {
            AffineTransformManager reloaded = new AffineTransformManager(new File(configPath).getParent());
            AffineTransformManager.TransformPreset onDisk = reloaded.getTransform(transformName);
            if (onDisk == null) {
                return String.format("preset '%s' not found after reload from disk", transformName);
            }

            // Round-trip: apply reloaded transform to the captured green-box center and check
            // it lands on the captured stage anchor. This is the exact arithmetic the Stage
            // Map will perform when placing the macro overlay.
            AffineTransform reloadedTransform = onDisk.getTransform();
            Point2D mapped = reloadedTransform.transform(new Point2D.Double(expectedMacroX, expectedMacroY), null);
            double dx = mapped.getX() - expectedStage.getX();
            double dy = mapped.getY() - expectedStage.getY();
            double err = Math.sqrt(dx * dx + dy * dy);
            if (err > 1.0) {
                return String.format(
                        "Round-trip transform error %.3f um (>1 um threshold). "
                                + "Macro (%.2f, %.2f) -> stage (%.2f, %.2f), expected (%.2f, %.2f).",
                        err,
                        expectedMacroX,
                        expectedMacroY,
                        mapped.getX(),
                        mapped.getY(),
                        expectedStage.getX(),
                        expectedStage.getY());
            }

            // Anchor metadata must survive Gson serialization unchanged.
            if (!onDisk.hasOverlayAnchor()) {
                return "reloaded preset reports hasOverlayAnchor() = false -- anchor fields did not "
                        + "deserialize. Stage Map will fall back to 4-corner placement.";
            }
            if (!almostEqual(onDisk.getGreenBoxDisplayCenterX(), expectedMacroX, 0.01)
                    || !almostEqual(onDisk.getGreenBoxDisplayCenterY(), expectedMacroY, 0.01)) {
                return String.format(
                        "anchor macro mismatch: saved (%.2f, %.2f), reloaded (%.2f, %.2f)",
                        expectedMacroX,
                        expectedMacroY,
                        onDisk.getGreenBoxDisplayCenterX(),
                        onDisk.getGreenBoxDisplayCenterY());
            }
            if (!almostEqual(onDisk.getStageAnchorX(), expectedStage.getX(), 0.01)
                    || !almostEqual(onDisk.getStageAnchorY(), expectedStage.getY(), 0.01)) {
                return String.format(
                        "anchor stage mismatch: saved (%.2f, %.2f), reloaded (%.2f, %.2f)",
                        expectedStage.getX(), expectedStage.getY(), onDisk.getStageAnchorX(), onDisk.getStageAnchorY());
            }
            double savedPx = savedPreset.getMacroPixelSizeUm();
            double diskPx = onDisk.getMacroPixelSizeUm();
            if (!Double.isNaN(savedPx) && !almostEqual(diskPx, savedPx, 0.001)) {
                return String.format("macroPixelSizeUm mismatch: saved %.4f, reloaded %.4f", savedPx, diskPx);
            }

            // Flip state and source scanner must round-trip too -- they drive overlay
            // orientation (flips) and Source dropdown lookup.
            if (!java.util.Objects.equals(onDisk.getFlipMacroX(), savedPreset.getFlipMacroX())
                    || !java.util.Objects.equals(onDisk.getFlipMacroY(), savedPreset.getFlipMacroY())) {
                return String.format(
                        "flip state mismatch: saved (X=%s, Y=%s), reloaded (X=%s, Y=%s)",
                        savedPreset.getFlipMacroX(),
                        savedPreset.getFlipMacroY(),
                        onDisk.getFlipMacroX(),
                        onDisk.getFlipMacroY());
            }
            if (!java.util.Objects.equals(onDisk.getSourceScanner(), savedPreset.getSourceScanner())) {
                return String.format(
                        "sourceScanner mismatch: saved '%s', reloaded '%s'",
                        savedPreset.getSourceScanner(), onDisk.getSourceScanner());
            }

            logger.info(
                    "Round-trip verification passed for preset '{}': "
                            + "reload + transform + anchor metadata all consistent (err={} um)",
                    transformName,
                    String.format("%.4f", err));
            return null;
        } catch (Exception e) {
            logger.error("Round-trip verification threw exception", e);
            return "verification threw " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static boolean almostEqual(double a, double b, double tol) {
        return Math.abs(a - b) <= tol;
    }

    /**
     * Validates transforms against known ground truth points if available.
     * This is primarily for debugging and development.
     */
    private static void validateWithKnownGroundTruth(
            AffineTransform macroToStageTransform, AffineTransform fullResToStageTransform) {

        // Validate macro->stage transform with known tissue points
        Map<Point2D, Point2D> macroGroundTruth = new HashMap<>();
        macroGroundTruth.put(new Point2D.Double(700, 43), new Point2D.Double(16286.456640000002, -8112.192));
        macroGroundTruth.put(new Point2D.Double(486, 202), new Point2D.Double(-1275, 4864));

        logger.info("=== MACRO->STAGE GROUND TRUTH VALIDATION ===");
        boolean macroValid = TransformationFunctions.validateTransformWithGroundTruth(
                macroToStageTransform, macroGroundTruth, 500.0); // 500um tolerance for macro

        // Validate full-res->stage transform with known points
        Map<Point2D, Point2D> fullResGroundTruth = new HashMap<>();
        fullResGroundTruth.put(
                new Point2D.Double(88945, 2680.11807528976), new Point2D.Double(16286.456640000002, -8112.192));
        fullResGroundTruth.put(new Point2D.Double(15934, 54469), new Point2D.Double(-1275, 4864));

        logger.info("=== FULL-RES->STAGE GROUND TRUTH VALIDATION ===");
        boolean fullResValid = TransformationFunctions.validateTransformWithGroundTruth(
                fullResToStageTransform, fullResGroundTruth, 100.0); // 100um tolerance for full-res

        if (!macroValid || !fullResValid) {
            logger.warn("Ground truth validation failed - transform may need adjustment");
        }
    }
    /**
     * Runs the tissue detection script if configured.
     */
    /**
     * @return {@code true} to continue the workflow (detection ran, or none was
     *         configured), {@code false} to abort because the image type is not
     *         set -- in which case an actionable message has already been shown.
     */
    private static boolean runTissueDetectionScript(QuPathGUI gui) {
        String tissueScript = QPPreferenceDialog.getTissueDetectionScriptProperty();
        if (tissueScript == null || tissueScript.isBlank()) {
            logger.info("No tissue detection script configured");
            return true;
        }

        // Stain-based tissue detection (setColorDeconvolutionStains) requires a
        // set image type. When the type is UNSET the script throws an opaque core
        // error ("Cannot set color deconvolution stains for image type Not set").
        // This is hit most often on a freshly-created flipped duplicate whose
        // persisted image type had not been written when the sibling was built.
        // Guard with an actionable message and abort rather than surfacing the
        // raw exception.
        var imageData = gui.getImageData();
        if (imageData == null
                || imageData.getImageType() == null
                || imageData.getImageType() == qupath.lib.images.ImageData.ImageType.UNSET) {
            logger.warn("Image type is not set; cannot run stain-based tissue detection");
            Platform.runLater(() -> UIFunctions.notifyUserOfError(
                    "The image type is not set for the current image, so automatic tissue "
                            + "detection cannot run (stain-based detection needs a set type, e.g. H&E).\n\n"
                            + "Set the image type (Image tab -> Set image type), or draw a Tissue "
                            + "annotation manually, then re-run Microscope Alignment.",
                    "Tissue detection: image type not set"));
            return false;
        }

        logger.info("Running tissue detection script");

        try {
            // Get the pixel size for the script
            double pixelSize =
                    gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();

            // If we have a scanned area annotation, select it first so tissue detection
            // runs within it
            var scannedAreas = gui.getViewer().getHierarchy().getAnnotationObjects().stream()
                    .filter(a -> a.getClassification() != null
                            && ("Scanned Area".equals(a.getClassification())
                                    || "Bounding Box".equals(a.getClassification())))
                    .toList();

            if (!scannedAreas.isEmpty()) {
                // Select the scanned area annotations
                gui.getViewer().getHierarchy().getSelectionModel().selectObjects(scannedAreas);
                logger.info("Selected {} scanned area annotations for tissue detection", scannedAreas.size());
            }

            // Prepare the script with proper parameters
            Map<String, String> scriptPaths = MinorFunctions.calculateScriptPaths(tissueScript);
            String modifiedScript = TileProcessingUtilities.modifyTissueDetectScript(
                    tissueScript, String.valueOf(pixelSize), scriptPaths.get("jsonTissueClassfierPathString"));

            // Run the script
            gui.runScript(null, modifiedScript);
            logger.info("Tissue detection script completed");

            // Clear selection
            gui.getViewer().getHierarchy().getSelectionModel().clearSelection();

            // Log results
            var tissueAnnotations = gui.getViewer().getHierarchy().getAnnotationObjects().stream()
                    .filter(a -> a.getClassification() != null && "Tissue".equals(a.getClassification()))
                    .toList();
            logger.info("Found {} tissue annotations after script", tissueAnnotations.size());

        } catch (Exception e) {
            logger.error("Error running tissue detection script", e);
        }
        return true;
    }
}
