package qupath.ext.qpsc.ui.acquisition;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.acquisition.AcquisitionConfigurationBuilder;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.config.ObjectiveUtils;
import qupath.ext.qpsc.controller.chain.SaveWorkflowRequest;
import qupath.ext.qpsc.controller.workflow.AlignmentHelper;
import qupath.ext.qpsc.geometry.TransformationFunctions;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.AcquisitionCommandBuilder;
import qupath.ext.qpsc.service.mda.MdaExportAction;
import qupath.ext.qpsc.service.mda.MdaExportContext;
import qupath.ext.qpsc.service.mda.TileStagePos;
import qupath.ext.qpsc.ui.DialogPlacement;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.ui.stagemap.StageInsert;
import qupath.ext.qpsc.ui.stagemap.StageInsertRegistry;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.ext.qpsc.utilities.DocumentationHelper;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;

/**
 * Consolidated acquisition controller for the Existing Image workflow.
 *
 * <p>This dialog combines all configuration options into a single scrollable interface:
 * <ul>
 *   <li>Variant banner (new project vs existing)</li>
 *   <li>Project &amp; Sample configuration</li>
 *   <li>Hardware configuration (modality, objective, detector)</li>
 *   <li>Alignment configuration (path selection, transform)</li>
 *   <li>Refinement options (none, single-tile, full manual)</li>
 *   <li>Advanced options (green box params, modality-specific)</li>
 *   <li>Acquisition preview (tile count, time, storage estimates)</li>
 * </ul>
 *
 * <p>Key features:
 * <ul>
 *   <li>A section rail, one section at a time ({@link AcquisitionRailLayout}), with the
 *       preview pinned under every section</li>
 *   <li>Real-time preview updates with debouncing</li>
 *   <li>Refinement recommendations</li>
 *   <li>Dynamic visibility based on selections</li>
 *   <li>Persistent preferences for all fields</li>
 * </ul>
 */
public class ExistingImageAcquisitionController {
    private static final Logger logger = LoggerFactory.getLogger(ExistingImageAcquisitionController.class);

    /**
     * Refinement choice options.
     */
    public enum RefinementChoice {
        NONE("Proceed without refinement"),
        SINGLE_TILE("Single-tile refinement"),
        MULTI_TILE("Multi-tile refinement"),
        CLICK_POSITION("Click the stage position"),
        FULL_MANUAL("Full manual alignment");

        private final String displayName;

        RefinementChoice(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    /**
     * Result record containing all user selections from the consolidated dialog.
     */
    public record ExistingImageAcquisitionConfig(
            // Sample
            String sampleName,
            File projectsFolder,
            boolean isExistingProject,

            // Hardware
            String modality,
            String objective,
            String detector,

            // Alignment
            boolean useExistingAlignment,
            AffineTransformManager.TransformPreset selectedTransform,

            // Refinement
            RefinementChoice refinementChoice,

            // Advanced (green box params handled by ExistingAlignmentPath)
            Map<String, Double> angleOverrides,

            // Per-channel intensity overrides for channel-based widefield modalities
            Map<String, Double> channelIntensityOverrides,

            // Focus channel id for channel-based widefield modalities; null = library order
            String focusChannelId,

            // Autofocus strategy override (dense_texture / sparse_signal / dark_field /
            // manual_only); null = use autofocus_<scope>.yml per-modality binding
            String afStrategy,

            // White balance settings (JAI camera only)
            boolean enableWhiteBalance,
            boolean perAngleWhiteBalance,
            String wbMode,

            // Per-tile snap-loop inner axis. Null = omit the flag and let the
            // server fall back to its per-modality default. Values: "z",
            // "channel", "angle".
            String innerAxis,

            // Channel ids the user marked "Split" (each written as its own stitched
            // file instead of merged). Empty = merge all (the default).
            java.util.Set<String> splitChannelIds,

            // Channel ids ticked "Align": what tile registration measures seams on
            // (one = that channel, several = a normalized merge). Empty = default
            // (the focus channel, else a merge of all acquired channels).
            java.util.List<String> alignmentChannelIds,

            // How the stitched output is grouped (single combined file vs one file
            // per channel). Defaults to OME_SINGLE.
            qupath.ext.qpsc.service.OutputFormat stitchingOrganization,

            // Autofocus on a chosen channel at its own exposure ("Focus on a dedicated
            // channel"); null = autofocus at the focus channel's acquisition settings.
            qupath.ext.qpsc.modality.ModalityHandler.BoundingBoxUI.FocusChannelOverride dedicatedFocusChannel,

            // The "Save raw tiles" box: no flat-field correction for this run.
            boolean saveRawTiles) {}

    /**
     * The open image's pixel size for the acquisition preview.
     *
     * @param imageData the image open in the viewer; may be null
     * @return microns per pixel, or NaN when there is no image or it has no pixel size
     */
    static double previewPixelSizeUm(qupath.lib.images.ImageData<?> imageData) {
        if (imageData == null) {
            return Double.NaN;
        }
        double um = imageData.getServer().getPixelCalibration().getAveragedPixelSizeMicrons();
        return Double.isFinite(um) && um > 0 ? um : Double.NaN;
    }

    /**
     * Shows the consolidated acquisition dialog.
     *
     * @param defaultSampleName Default sample name (typically from current image)
     * @param annotations List of annotations to acquire (used for tile calculation)
     * @return CompletableFuture containing the result, or canceled if user cancels
     */
    public static CompletableFuture<ExistingImageAcquisitionConfig> showDialog(
            String defaultSampleName, List<PathObject> annotations) {
        return showDialog(defaultSampleName, annotations, false, false);
    }

    /**
     * @param forceFreshAlignment when true (multi-slide batch), a saved slide alignment is
     *     ignored (it was built for a different stage insert) and the refinement recommendation
     *     defaults to single-tile re-alignment instead of "proceed without refinement"
     * @param setupOnly true in a multi-slide batch's set-up pass, which aligns and refines
     *     this slide but acquires nothing until Step 2; the start button says so
     */
    public static CompletableFuture<ExistingImageAcquisitionConfig> showDialog(
            String defaultSampleName, List<PathObject> annotations, boolean forceFreshAlignment, boolean setupOnly) {

        CompletableFuture<ExistingImageAcquisitionConfig> future = new CompletableFuture<>();

        Platform.runLater(() -> {
            try {
                // The dialog is non-modal and the menu stays live, so a second request would
                // otherwise open a second copy. A multi-slide batch asks once per slide, after
                // the previous slide's dialog has closed, so it never meets this guard.
                if (isDialogOpen()) {
                    bringOpenDialogToFront();
                    future.completeExceptionally(new java.util.concurrent.CancellationException(
                            "Acquire from Existing Image is already open"));
                    return;
                }
                ConsolidatedDialogBuilder builder =
                        new ConsolidatedDialogBuilder(defaultSampleName, annotations, forceFreshAlignment, setupOnly);
                Optional<ExistingImageAcquisitionConfig> result = builder.buildAndShow();

                if (result.isPresent()) {
                    future.complete(result.get());
                } else {
                    // Use completeExceptionally instead of cancel() so that the
                    // CancellationException propagates directly to exceptionally() handlers
                    // without being wrapped in a CompletionException
                    future.completeExceptionally(
                            new java.util.concurrent.CancellationException("Dialog canceled by user"));
                }
            } catch (Exception e) {
                logger.error("Error showing consolidated acquisition dialog", e);
                future.completeExceptionally(e);
            }
        });

        return future;
    }

    /** The dialog on screen, or null. Written on the FX thread, read from any thread. */
    private static volatile Dialog<?> activeDialog;

    /** True while the Acquire from Existing Image dialog is on screen. */
    public static boolean isDialogOpen() {
        Dialog<?> open = activeDialog;
        return open != null && open.isShowing();
    }

    /** Raises the open dialog above other windows; does nothing when none is open. Any thread. */
    public static void bringOpenDialogToFront() {
        Platform.runLater(() -> {
            Dialog<?> open = activeDialog;
            if (open == null || open.getDialogPane().getScene() == null) {
                return;
            }
            Window win = open.getDialogPane().getScene().getWindow();
            if (win != null && win.isShowing()) {
                logger.info("Acquire from Existing Image is already open - bringing it to the front");
                win.requestFocus();
                if (win instanceof javafx.stage.Stage openStage) {
                    openStage.toFront();
                }
            }
        });
    }

    /**
     * Internal builder class that constructs and manages the consolidated dialog.
     */
    /**
     * The "Next:" line above the dialog's buttons: what pressing the start button sets off, in
     * order. Mirrors the workflow's routing: a sub-acquisition is targeted from its own stage
     * position; otherwise a slide-specific alignment, when one is saved, is used before the
     * alignment chosen here; manual alignment has no refinement step.
     */
    static String nextStepsText(
            boolean subAcquisition,
            boolean manualAlignment,
            boolean slideAlignmentSaved,
            String presetName,
            RefinementChoice refinement,
            int regionCount,
            boolean setupOnly) {
        List<String> steps = new ArrayList<>();
        if (subAcquisition) {
            steps.add("place the regions from this image's recorded stage position");
        } else if (slideAlignmentSaved) {
            steps.add("use this slide's saved alignment");
        } else if (manualAlignment) {
            steps.add("align the slide by hand");
        } else if (presetName != null) {
            steps.add("place the slide with the preset '" + presetName + "'");
        } else {
            steps.add("place the slide with a scanner preset");
        }
        switch (refinement == null ? RefinementChoice.NONE : refinement) {
            case SINGLE_TILE -> steps.add("refine on one tile");
            case MULTI_TILE -> steps.add("refine on two or more tiles");
            case CLICK_POSITION -> steps.add("correct it from one click at the stage position");
            case FULL_MANUAL -> steps.add("realign it by hand");
            case NONE -> {}
        }
        String regions = regionCount == 1 ? "1 region" : regionCount + " regions";
        String last = setupOnly
                ? "save it for Step 2: Acquire All Set-Up (nothing is acquired now)"
                : (regionCount > 0 ? "acquire " + regions : "acquire");
        StringBuilder sb = new StringBuilder("Next: ");
        for (int i = 0; i < steps.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(steps.get(i));
        }
        return sb.append(", then ").append(last).append('.').toString();
    }

    private static class ConsolidatedDialogBuilder extends AcquisitionDialogBuilder<ExistingImageAcquisitionConfig> {
        private final String defaultSampleName;
        private final List<PathObject> annotations;
        private final int annotationCount;

        // Transform data
        private List<AffineTransformManager.TransformPreset> availableTransforms;
        private AffineTransformManager transformManager;
        private boolean hasSlideAlignment; // True if _alignment.json exists for current image
        // Multi-slide batch: a saved alignment (if any) was built for a DIFFERENT stage insert
        // (e.g. a single-slide layout) and must not be trusted. Suppresses hasSlideAlignment and
        // makes the refinement recommendation default to re-aligning rather than "proceed without".
        private final boolean forceFreshAlignment;
        /** Multi-slide set-up pass: this slide is aligned and refined now, acquired in Step 2. */
        private final boolean setupOnly;
        /** One line above the buttons saying what pressing the start button will do. */
        private Label nextStepsLabel;
        /** The open image was itself acquired from a region; see ImageMetadataManager#isSubAcquisition. */
        private final boolean subAcquisition;

        private boolean hasMacroImage; // True if a macro image is reachable from this entry
        private final Project<?> openedProject;
        private final qupath.lib.images.ImageData<?> openedImageData;

        // UI Components - Banner
        private HBox variantBanner;

        // UI Components - Alignment Section
        private RadioButton useExistingRadio;
        private RadioButton manualAlignRadio;
        private ComboBox<AffineTransformManager.TransformPreset> transformCombo;
        private Label presetAgeLabel;
        private VBox transformSelectionBox;

        // UI Components - Refinement Section
        private ToggleGroup refinementGroup;
        /**
         * Set by a click on a refinement radio. The recommendation ({@link #updateRefinementRecommendation})
         * re-runs when the transform combo changes and must not re-select its default over the
         * operator's choice (a run could otherwise start with NONE while the dialog showed
         * Single-tile). Once the operator has clicked, the
         * recommendation only updates its text.
         */
        private boolean refinementChosenByOperator = false;

        private RadioButton noRefineRadio;
        private RadioButton singleTileRadio;
        private RadioButton multiTileRadio;
        private RadioButton clickPositionRadio;
        private RadioButton fullManualRadio;
        private Label refinementRecommendationLabel;
        private VBox refinementBox;

        // UI Components - Preview Section
        private Label previewAnnotationsLabel;
        private Label previewTilesLabel;

        // Alignment and Refinement section contents
        private Node alignmentContent;
        private Node refinementContent;

        ConsolidatedDialogBuilder(
                String defaultSampleName,
                List<PathObject> annotations,
                boolean forceFreshAlignment,
                boolean setupOnly) {
            this.forceFreshAlignment = forceFreshAlignment;
            this.setupOnly = setupOnly;
            this.defaultSampleName = defaultSampleName;
            this.annotations = annotations != null ? annotations : new ArrayList<>();
            this.annotationCount = this.annotations.size();

            // Initialize transform manager
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            this.transformManager = new AffineTransformManager(new File(configPath).getParent());

            // The project and image this dialog is built for. Its alignment, macro and
            // annotation checks below are read from them, so a change while the dialog is up
            // blocks Start (see validateWorkflowFields) rather than being followed.
            QuPathGUI gui = QuPathGUI.getInstance();
            this.openedProject = gui != null ? gui.getProject() : null;
            this.openedImageData = gui != null ? gui.getImageData() : null;
            File projectFolder = null;
            if (openedProject != null && openedProject.getPath() != null) {
                projectFolder = openedProject.getPath().toFile().getParentFile();
            }
            this.hasOpenProject = projectFolder != null;
            this.subAcquisition = openImageIsSubAcquisition(openedProject, openedImageData);
            this.existingProjectFolder = projectFolder;
            this.existingProjectName = projectFolder != null ? projectFolder.getName() : null;
            if (hasOpenProject) {
                logger.info("Found open project: {} in {}", existingProjectName, existingProjectFolder.getParent());
            }

            // Load available transforms
            String microscopeName = configManager.getMicroscopeName();
            this.availableTransforms = transformManager.getTransformsForMicroscope(microscopeName);
            logger.info("Found {} transforms for microscope '{}'", availableTransforms.size(), microscopeName);

            // Check for slide-specific alignment (auto-registered from BoundingBox acquisition).
            // In the multi-slide batch the slide's position depends on its current mount, so any
            // saved alignment (built for a different insert) is not trustworthy -- ignore it.
            this.hasSlideAlignment = !forceFreshAlignment && detectSlideSpecificAlignment();
            logger.info(
                    "Slide-specific alignment for current image: {} (forceFresh={})",
                    hasSlideAlignment,
                    forceFreshAlignment);

            // Detect whether a macro image is reachable. The scanner-preset
            // "Use existing alignment" path runs green-box detection on a macro
            // to localise the WSI on the slide; without a macro that path
            // cannot proceed. QPSC-acquired images (BoundingBox stitches, etc.)
            // typically have no macro, so without this check the dialog would
            // happily route to ExistingAlignmentPath and fail at runtime with
            // "Macro Image Required". Slide-specific alignments and manual
            // alignment do NOT need a macro and remain available.
            this.hasMacroImage = (gui != null)
                    && qupath.ext.qpsc.geometry.MacroImageUtility.retrieveMacroImageWithFallback(gui, defaultSampleName)
                            != null;
            logger.info("Macro image reachable for current entry: {}", hasMacroImage);
        }

        private boolean detectSlideSpecificAlignment() {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui == null || gui.getImageData() == null || gui.getProject() == null) return false;
            String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
            if (imageName == null) return false;
            @SuppressWarnings("unchecked")
            Project<java.awt.image.BufferedImage> project = (Project<java.awt.image.BufferedImage>) gui.getProject();
            java.awt.geom.AffineTransform t = AffineTransformManager.loadSlideAlignment(project, imageName);
            if (t != null) {
                // Insert-mismatch guard: an alignment made on a DIFFERENT stage insert (e.g. a
                // single-slide layout) is meaningless for the insert now in use (e.g. a quad
                // holder). When the saved alignment's insert and the current Stage Map insert
                // are both known and differ, do NOT treat it as a trustworthy alignment -- so
                // the dialog recommends re-aligning instead of "proceed without refinement".
                String savedInsert = AffineTransformManager.loadSlideAlignmentInsert(project, imageName);
                String currentInsert = PersistentPreferences.getStageMapInsert();
                if (savedInsert != null
                        && !savedInsert.isEmpty()
                        && currentInsert != null
                        && !currentInsert.isEmpty()
                        && !savedInsert.equals(currentInsert)) {
                    logger.info(
                            "Slide alignment for '{}' was made on insert '{}' but the current insert is "
                                    + "'{}'; not trusting it (recommend re-align)",
                            imageName,
                            savedInsert,
                            currentInsert);
                    return false;
                }
                return true;
            }
            // Fallback: an open entry stamped with BoundingBox stage metadata
            // (QPSC-acquired stitch) yields a slide-specific transform via
            // ImageMetadataManager.buildBoundingBoxPixelToStageTransform. Mirror
            // the workflow's AlignmentHelper.checkForSlideAlignment fallback so
            // the dialog routes these images through the "image has alignment"
            // path instead of forcing manual alignment.
            var openEntry = project.getEntry(gui.getImageData());
            return openEntry != null
                    && qupath.ext.qpsc.utilities.ImageMetadataManager.getBoundingBoxStageBounds(openEntry) != null;
        }

        /**
         * Gives {@code node} the banner look: the window color with a colored left edge.
         *
         * @param tone "acq-ok", "acq-info" or "acq-note"
         */
        private static void banner(javafx.scene.layout.Region node, String tone) {
            node.getStyleClass().addAll("acq-banner", tone);
        }

        @Override
        protected String initialSampleName() {
            return defaultSampleName;
        }

        @Override
        protected void afterSampleNameEdited() {
            triggerPreviewUpdate();
        }

        @Override
        protected Node[] previewContentNodes() {
            return new Node[] {
                AcquisitionRailLayout.pinnedTile(
                        "Annotations", previewAnnotationsLabel, AcquisitionRailLayout::beforeParenthesis),
                AcquisitionRailLayout.pinnedTile("Images", previewTilesLabel, AcquisitionRailLayout::afterEquals),
                AcquisitionRailLayout.pinnedTile("Est. Time", previewTimeLabel, AcquisitionDialogBuilder::withoutBasis),
                AcquisitionRailLayout.pinnedTile("Est. Storage", previewStorageLabel, t -> t)
            };
        }

        @Override
        protected void validateWorkflowFields() {
            if (useExistingRadio.isSelected() && transformCombo.getValue() == null && !hasSlideAlignment) {
                validationErrors.put("transform", "Please select a transform");
            } else {
                validationErrors.remove("transform");
            }
            if (openImageChanged()) {
                validationErrors.put(
                        "openImage",
                        "The open project or image changed after this dialog opened. Cancel, open the image"
                                + " to acquire from, and start Acquire from Existing Image again.");
            } else {
                validationErrors.remove("openImage");
            }
        }

        /** Whether QuPath's open project or image is no longer the one this dialog was built for. */
        private boolean openImageChanged() {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui == null) {
                return false;
            }
            return gui.getProject() != openedProject || gui.getImageData() != openedImageData;
        }

        Optional<ExistingImageAcquisitionConfig> buildAndShow() {
            build();
            activeDialog = dialog;
            QuPathGUI watchedGui = QuPathGUI.getInstance();
            // imageDataProperty can change off the FX thread while an entry opens.
            javafx.beans.value.ChangeListener<Object> openImageListener =
                    (obs, was, now) -> Platform.runLater(this::validateAll);
            if (watchedGui != null) {
                watchedGui.projectProperty().addListener(openImageListener);
                watchedGui.imageDataProperty().addListener(openImageListener);
            }
            try {
                return dialog.showAndWait();
            } finally {
                if (watchedGui != null) {
                    watchedGui.projectProperty().removeListener(openImageListener);
                    watchedGui.imageDataProperty().removeListener(openImageListener);
                }
                activeDialog = null;
            }
        }

        /** Builds the dialog without showing it. The render test calls this. */
        Dialog<ExistingImageAcquisitionConfig> build() {
            dialog = new Dialog<>();
            // Modality NONE so this data-entry step does not grab app-wide input and
            // occlude the multi-slide panel's Abort All. showAndWait() below still blocks synchronously (nested event
            // loop), so the workflow future completes on the same button action; NONE
            // only lets the other windows (panel, Stage Map) stay interactive.
            dialog.initModality(Modality.NONE);
            // TODO(increment: owner=panel) owner is the QuPath main window; thread the
            // consolidated MS panel Stage here once it is reachable so this co-floats.
            QuPathGUI ownerGui = QuPathGUI.getInstance();
            if (ownerGui != null && ownerGui.getStage() != null) {
                dialog.initOwner(ownerGui.getStage());
            }
            // In a multi-slide batch, dock beside the progress panel (no-op for single-slide runs).
            dialog.setOnShown(e -> DialogPlacement.dockBesideBatchAnchor(
                    dialog.getDialogPane().getScene().getWindow()));
            dialog.setTitle("Acquire from Existing Image");
            String subtitle = "Configure acquisition from the current image";
            layout = new AcquisitionRailLayout(
                    dialog,
                    "Acquire from Existing Image",
                    subtitle,
                    DocumentationHelper.createHelpButton("existingImage"));
            dialog.setHeaderText(subtitle);
            dialog.setResizable(true);

            // Add buttons. "Save MDA..." is a non-closing footer action so
            // the user can export the MicroManager MDA file set without
            // committing to a live acquisition. The per-modality panels still
            // expose the same action, but the modality section is easy to
            // overlook when scrolling -- the footer button makes it
            // unmistakable that MDA export is a first-class exit path.
            // Named for what follows: an alignment and usually a refinement come before any
            // tile, and in a multi-slide set-up pass nothing is acquired until Step 2.
            ButtonType startType = new ButtonType(
                    setupOnly ? "Set Up This Slide..." : "Align and Acquire...", ButtonBar.ButtonData.OK_DONE);
            ButtonType saveMdaType = new ButtonType("Save MDA...", ButtonBar.ButtonData.LEFT);
            ButtonType cancelType = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
            // "Save Workflow": the same alignment, refinement and tiling, then a runnable
            // workflow step is written where the command would be sent. Not offered in a
            // multi-slide set-up pass.
            ButtonType saveWorkflowType = new ButtonType("Align and Save Workflow...", ButtonBar.ButtonData.OTHER);
            if (setupOnly) {
                dialog.getDialogPane().getButtonTypes().addAll(saveMdaType, startType, cancelType);
            } else {
                dialog.getDialogPane().getButtonTypes().addAll(saveMdaType, saveWorkflowType, startType, cancelType);
            }
            UIFunctions.neverDefaultButton(dialog.getDialogPane().lookupButton(startType));

            startButton = (Button) dialog.getDialogPane().lookupButton(startType);
            AcquisitionRailLayout.primary(startButton);
            startButton.setDisable(true);
            guardStartAgainstSlowTimeLapse();

            Button saveMdaButton = (Button) dialog.getDialogPane().lookupButton(saveMdaType);
            saveMdaButton.setTooltip(new Tooltip("Write Micro-Manager-compatible MDA file sets\n"
                    + "(MDA_<region>.txt, .pos, NOTES) for each selected annotation\n"
                    + "without starting acquisition. Useful for handing the planned\n"
                    + "acquisition to Micro-Manager directly."));
            saveMdaButton.addEventFilter(javafx.event.ActionEvent.ACTION, evt -> {
                // Consume the event so the dialog does not close. The user
                // should still be able to either Cancel or start the run
                // after exporting.
                evt.consume();
                onSaveMdaFromFooter();
            });

            // Build all sections
            createVariantBanner();
            createProjectSection();
            createWbModeCombo();
            createHardwareSection();
            createAlignmentSection();
            createRefinementSection();
            createAdvancedSection();
            createZStackSection();
            createTimeLapseSection();
            createPreviewPanel();
            createErrorSummaryPanel();

            // Setup listeners
            setupPreviewUpdateListeners();

            // One section at a time; only the shown section scrolls, so the buttons stay on
            // screen. The error list, the preview and the "Next:" line stay under every section.
            projectContent = new VBox(10, variantBanner, projectContent);
            addProjectRailSection("openImage");
            addHardwareRailSection();
            var alignment = layout.addSection(
                    "Alignment", "ion4-md-move", alignmentContent, AcquisitionRailLayout.Kind.REQUIRED, "transform");
            alignment.summary = this::alignmentSummary;
            var refinement = layout.addSection(
                    "Refinement", "ion4-md-git-compare", refinementContent, AcquisitionRailLayout.Kind.REQUIRED);
            refinement.notApplicable = () -> useExistingRadio.isSelected() ? null : "Not used";
            refinement.summary =
                    () -> useExistingRadio.isSelected() ? refinementSummary() : "Not used (manual alignment)";
            addAutofocusRailSection();
            addModalityRailSection();
            addZStackAndTimeLapseRailSections();
            layout.addSummarySection(
                    AcquisitionRailLayout.figure("Annotations", previewAnnotationsLabel),
                    AcquisitionRailLayout.figure("Tiles and Images", previewTilesLabel),
                    AcquisitionRailLayout.figure("Est. Time", previewTimeLabel),
                    AcquisitionRailLayout.figure("Est. Storage", previewStorageLabel));

            nextStepsLabel = new Label();
            nextStepsLabel.setWrapText(true);
            nextStepsLabel.getStyleClass().add("q-note");
            refreshNextSteps();
            layout.pin(errorSummaryPanel, createPreviewSection(layout), backgroundDriftStatus, nextStepsLabel);
            layout.footer()
                    .objectiveProperty()
                    .bind(javafx.beans.binding.Bindings.createStringBinding(
                            () -> shortName(objectiveBox.getValue()), objectiveBox.valueProperty()));
            layout.followMicroscope(dialog);

            dialog.getDialogPane().setContent(layout.rail);
            layout.size();

            // Initialize hardware dropdowns
            initializeHardwareSelections();

            // Initial validation
            Platform.runLater(this::validateAll);

            // Result converter
            if (!setupOnly) {
                Button saveWorkflowButton = (Button) dialog.getDialogPane().lookupButton(saveWorkflowType);
                saveWorkflowButton.disableProperty().bind(startButton.disableProperty());
                saveWorkflowButton.setTooltip(new Tooltip("Go through alignment, refinement and tiling as for an\n"
                        + "acquisition, then save the result as a workflow step\n"
                        + "(workflow_step.json in each region's folder) instead of\n"
                        + "acquiring. Run saved steps from Workflow Chain..."));
            }
            dialog.setResultConverter(button -> {
                if (button != startType && button != saveWorkflowType) {
                    return null;
                }
                SaveWorkflowRequest.set(button == saveWorkflowType);
                ExistingImageAcquisitionConfig result = createResult();
                if (result != null) {
                    commitBackgroundDriftChoice("Acquire from Existing Image");
                }
                return result;
            });

            // Multi-slide auto-advance: no-op unless a batch armed an automatic mode.
            // Fires startType specifically -- never the "Save MDA..." secondary or Cancel.
            AutoAdvanceController.attach(dialog, startType);

            return dialog;
        }

        private void createVariantBanner() {
            variantBanner = new HBox(10);
            variantBanner.setAlignment(Pos.CENTER_LEFT);

            Label iconLabel = new Label();
            Label textLabel = new Label();
            textLabel.setWrapText(true);
            iconLabel.getStyleClass().add("q-strong");

            if (hasOpenProject) {
                banner(variantBanner, "acq-ok");
                iconLabel.setText("[+]");
                textLabel.setText("Adding to existing project: " + existingProjectName);
            } else {
                banner(variantBanner, "acq-info");
                iconLabel.setText("[*]");
                textLabel.setText("Creating new project");
            }

            variantBanner.getChildren().addAll(iconLabel, textLabel);
        }

        @Override
        protected void addProjectRows(GridPane grid, int row) {
            if (!hasOpenProject) {
                createProjectsFolderField();

                grid.add(new Label("Projects Folder:"), 0, row);
                grid.add(createProjectsFolderBox(), 1, row);
            } else {
                folderField = new TextField(existingProjectFolder.getParent());
                folderField.setVisible(false);

                Label projectLabel = new Label(existingProjectName);
                projectLabel.getStyleClass().add("q-strong");
                grid.add(new Label("Project:"), 0, row);
                grid.add(projectLabel, 1, row);
            }
        }

        private void createAlignmentSection() {
            VBox content = new VBox(12);

            // Alignment method toggle
            ToggleGroup alignmentGroup = new ToggleGroup();
            useExistingRadio = new RadioButton("Use existing alignment");
            manualAlignRadio = new RadioButton("Perform manual alignment");
            useExistingRadio.setToggleGroup(alignmentGroup);
            manualAlignRadio.setToggleGroup(alignmentGroup);

            boolean hasScannerTransforms = !availableTransforms.isEmpty();
            // Scanner-preset path runs green-box detection on a macro; without a
            // macro it cannot fire. A slide-specific alignment is independent of
            // the macro and remains usable. "Use existing alignment" is only
            // truly available if at least one of those routes is open.
            boolean scannerPresetUsable = hasScannerTransforms && hasMacroImage;
            boolean hasTransforms = scannerPresetUsable || hasSlideAlignment;
            if (hasTransforms) {
                useExistingRadio.setSelected(true);
            } else {
                manualAlignRadio.setSelected(true);
                useExistingRadio.setDisable(true);
            }

            // Quick comparison; the second option drops under the first in a narrow window.
            javafx.scene.layout.FlowPane comparisonRow = new javafx.scene.layout.FlowPane(20, 8);
            comparisonRow.setAlignment(Pos.CENTER_LEFT);

            Label existingInfo = new Label("[T] 2-5 min | [A] +/- 20 um");
            existingInfo.getStyleClass().add("q-note");

            Label manualInfo = new Label("[T] 10-20 min | [A] +/- 5 um");
            manualInfo.getStyleClass().add("q-note");

            VBox existingOption = new VBox(3, useExistingRadio, existingInfo);
            VBox manualOption = new VBox(3, manualAlignRadio, manualInfo);

            comparisonRow.getChildren().addAll(existingOption, manualOption);

            // Transform selection (for existing alignment)
            transformSelectionBox = new VBox(8);
            transformSelectionBox.setPadding(new Insets(0, 0, 0, 20));

            transformCombo = new ComboBox<>();
            transformCombo.setPrefWidth(350);
            transformCombo.getItems().addAll(availableTransforms);

            transformCombo.setCellFactory(lv -> new ListCell<>() {
                @Override
                protected void updateItem(AffineTransformManager.TransformPreset item, boolean empty) {
                    super.updateItem(item, empty);
                    if (empty || item == null) {
                        setText(null);
                    } else {
                        setText(item.getName() + " (" + item.getMountingMethod() + ")");
                    }
                }
            });

            transformCombo.setButtonCell(new ListCell<>() {
                @Override
                protected void updateItem(AffineTransformManager.TransformPreset item, boolean empty) {
                    super.updateItem(item, empty);
                    if (empty || item == null) {
                        setText(null);
                    } else {
                        setText(item.getName() + " (" + item.getMountingMethod() + ")");
                    }
                }
            });

            // Restore last selection
            String lastSelected = PersistentPreferences.getLastSelectedTransform();
            if (!lastSelected.isEmpty()) {
                availableTransforms.stream()
                        .filter(t -> t.getName().equals(lastSelected))
                        .findFirst()
                        .ifPresent(transformCombo::setValue);
            } else if (!availableTransforms.isEmpty()) {
                // Newest, not alphabetically first: the list is name-sorted, so selectFirst()
                // preselected a months-old preset whose age then read red.
                transformCombo.setValue(AlignmentHelper.newestPreset(availableTransforms));
            }

            // When the selected preset was saved: a preset stores no fit quality, so its age is
            // all there is to show.
            presetAgeLabel = new Label();
            presetAgeLabel.setTooltip(new Tooltip(AlignmentHelper.PRESET_AGE_TOOLTIP));
            updatePresetAgeLabel();

            // Note: transformCombo and useExistingRadio listeners are registered in
            // setupPreviewUpdateListeners() to avoid init-order NPEs -- they reference
            // fields created in createRefinementSection() (refinementBox, noRefineRadio, etc.)

            Label transformLabel = new Label("Select saved transform:");
            transformSelectionBox.getChildren().addAll(transformLabel, transformCombo, presetAgeLabel);

            // Hide scanner preset combo when only slide alignment is available
            // (no scanner preset to select -- the slide-specific alignment is used directly).
            // Also hide when there is no reachable macro: the scanner-preset
            // route relies on green-box detection in the macro, so the combo is
            // not actionable without one.
            boolean showScannerCombo = scannerPresetUsable && useExistingRadio.isSelected();
            transformSelectionBox.setVisible(showScannerCombo);
            transformSelectionBox.setManaged(showScannerCombo);

            // Info label for slide-specific (auto-registered) alignment
            Label slideAlignmentInfo = new Label(
                    "This image has stage coordinates from QPSC acquisition. " + "No scanner alignment needed.");
            slideAlignmentInfo.setWrapText(true);
            slideAlignmentInfo.getStyleClass().addAll("q-tone-ok", "acq-small");
            slideAlignmentInfo.setPadding(new Insets(4, 0, 0, 20));
            slideAlignmentInfo.setVisible(hasSlideAlignment && useExistingRadio.isSelected());
            slideAlignmentInfo.setManaged(hasSlideAlignment && useExistingRadio.isSelected());

            // Recommendation
            Label recommendationLabel = new Label();
            recommendationLabel.setWrapText(true);
            recommendationLabel.setPadding(new Insets(8));
            banner(recommendationLabel, "acq-note");
            recommendationLabel.getStyleClass().add("acq-small");

            if (hasSlideAlignment) {
                recommendationLabel.setText("[i] Image has auto-registered alignment from QPSC acquisition. "
                        + "Proceed without refinement is the default. If the slide has been removed and "
                        + "re-seated since acquisition, choose Single-tile refinement below to correct for "
                        + "the new position; the corrected alignment is saved for the next acquisition.");
            } else if (scannerPresetUsable) {
                recommendationLabel.setText(
                        "[i] Recommendation: Use Existing Alignment (found " + availableTransforms.size()
                                + " saved transform" + (availableTransforms.size() > 1 ? "s" : "")
                                + ")");
            } else if (hasScannerTransforms) {
                // Scanner presets exist but no macro -- the green-box detection
                // path cannot run on this image, so the user must pick manual.
                recommendationLabel.setText("[i] Manual alignment required: "
                        + availableTransforms.size() + " saved scanner transform"
                        + (availableTransforms.size() > 1 ? "s" : "")
                        + " available, but this image has no macro for green-box detection.");
            } else {
                recommendationLabel.setText("[i] Manual alignment required (no saved transforms found)");
            }

            content.getChildren().addAll(comparisonRow, transformSelectionBox, slideAlignmentInfo, recommendationLabel);

            alignmentContent = content;
        }

        private void createRefinementSection() {
            refinementBox = new VBox(10);

            // Add informational banner if using refined alignment
            if (isUsingRefinedAlignment()) {
                String date = getRefinedAlignmentDate();
                long ageInDays = getAlignmentAgeInDays();

                HBox banner = createRefinedAlignmentBanner(date, ageInDays);
                refinementBox.getChildren().add(banner);

                // Add spacing after banner
                Region spacer = new Region();
                spacer.setPrefHeight(5);
                refinementBox.getChildren().add(spacer);
            }

            refinementGroup = new ToggleGroup();

            noRefineRadio = new RadioButton("Proceed without refinement");
            noRefineRadio.setToggleGroup(refinementGroup);

            singleTileRadio = new RadioButton("Single-tile refinement (+2-3 min)");
            singleTileRadio.setToggleGroup(refinementGroup);

            multiTileRadio = new RadioButton("Multi-tile refinement (+4-6 min)");
            multiTileRadio.setToggleGroup(refinementGroup);

            clickPositionRadio = new RadioButton("Click the stage position (+1 min)");
            clickPositionRadio.setToggleGroup(refinementGroup);

            fullManualRadio = new RadioButton("Full manual alignment (+10-15 min)");
            fullManualRadio.setToggleGroup(refinementGroup);
            for (RadioButton rb :
                    List.of(noRefineRadio, singleTileRadio, multiTileRadio, clickPositionRadio, fullManualRadio)) {
                // onAction fires on a click or a key press, not on setSelected from code.
                rb.setOnAction(e -> {
                    refinementChosenByOperator = true;
                    logger.info("Refinement chosen by the operator: {}", selectedRefinement());
                });
            }

            // Add descriptions
            Label noRefineDesc = new Label(
                    isUsingRefinedAlignment()
                            ? "    Fastest - use alignment as-is. Accuracy: +/- 5 um (previously refined)"
                            : "    Fastest - use alignment as-is. Accuracy: +/- 20 um");
            noRefineDesc.getStyleClass().add("q-note");

            Label singleTileDesc = new Label("    Verify position with one tile (offset only). Accuracy: +/- 5 um");
            singleTileDesc.getStyleClass().add("q-note");

            Label multiTileDesc = new Label(
                    "    2+ tiles - corrects rotation + scale (slide play in a holder slot). Accuracy: +/- 3 um");
            multiTileDesc.getStyleClass().add("q-note");

            Label clickPositionDesc =
                    new Label("    Drive the stage to a spot you recognize, then click it on the slide"
                            + " image or the Stage Map (offset only).\n    Accuracy: as good as the click on the slide image;"
                            + " tens of um on the Stage Map");
            clickPositionDesc.getStyleClass().add("q-note");

            Label fullManualDesc = new Label("    Complete re-alignment. Accuracy: +/- 2 um");
            fullManualDesc.getStyleClass().add("q-note");

            // Recommendation label
            refinementRecommendationLabel = new Label();
            refinementRecommendationLabel.setWrapText(true);
            refinementRecommendationLabel.setPadding(new Insets(8));
            banner(refinementRecommendationLabel, "acq-note");
            refinementRecommendationLabel.getStyleClass().add("acq-small");

            // Set the default refinement
            updateRefinementRecommendation();

            refinementBox
                    .getChildren()
                    .addAll(
                            noRefineRadio,
                            noRefineDesc,
                            singleTileRadio,
                            singleTileDesc,
                            multiTileRadio,
                            multiTileDesc,
                            clickPositionRadio,
                            clickPositionDesc,
                            fullManualRadio,
                            fullManualDesc,
                            refinementRecommendationLabel);

            // With manual alignment there is nothing to refine; the section says so.
            Label notUsed = new Label("Refinement applies to an existing alignment. With manual alignment the"
                    + " slide is aligned by hand, so there is nothing to refine.");
            notUsed.setWrapText(true);
            notUsed.getStyleClass().add("q-note");
            notUsed.visibleProperty().bind(refinementBox.visibleProperty().not());
            notUsed.managedProperty().bind(notUsed.visibleProperty());
            refinementContent = new VBox(notUsed, refinementBox);

            // Initially visible only if using existing alignment
            refinementBox.setVisible(useExistingRadio.isSelected());
            refinementBox.setManaged(useExistingRadio.isSelected());
        }

        private void createAdvancedSection() {
            VBox content = new VBox(10);

            // Note: Green box detection parameters are handled by ExistingAlignmentPath
            // which shows its own dialog during the alignment process

            GridPane afGrid = createAutofocusGrid();
            addBackgroundDriftRow(afGrid, 1);

            // Modality-specific options (will be populated by updateModalityUI)
            modalityContent = new VBox(5);
            Label modalityPlaceholder = new Label("Select a modality to see specific options.");
            modalityPlaceholder.getStyleClass().add("q-note");
            modalityContent.getChildren().add(modalityPlaceholder);

            createAutofocusPane(afGrid);

            content.getChildren().add(modalityContent);

            createAdvancedPane(content);
        }

        private void createPreviewPanel() {
            if (annotationCount > 0) {
                previewAnnotationsLabel = new Label(annotationCount + " regions selected");
            } else {
                previewAnnotationsLabel = new Label("None (will be created after alignment)");
            }
            previewTilesLabel = new Label("--");
            previewTimeLabel = new Label("--");
            previewStorageLabel = new Label("--");
        }

        /**
         * Builds an {@link MdaExportContext} snapshot from the dialog's current state.
         * Called by the "Save as MicroManager MDA..." button on the modality panel
         * via a {@code Supplier}. Returns {@link MdaExportContext#notReady(String)}
         * when preconditions aren't met (no annotations, no project, etc.) so the
         * panel can surface a friendly INFORMATION alert.
         *
         * <p>This mirrors the OK-button path's command-building (via
         * {@link AcquisitionConfigurationBuilder}) so the exported MDA files
         * match what would be acquired if the user pressed Start Acquisition.
         * Tiles are generated on-demand into the per-region project subdirectory
         * (same as the auto-save path) so the exported {@code .pos} file uses
         * stage micrometers from the same transform pipeline.
         */
        @Override
        protected MdaExportContext prepareMdaExport() throws IOException {
            if (annotations == null || annotations.isEmpty()) {
                return MdaExportContext.notReady(
                        "Select at least one annotation before exporting MicroManager MDA files.");
            }
            String sampleName = mdaSampleName();
            if (sampleName.isEmpty()) {
                return MdaExportContext.notReady("Enter a sample name before exporting MDA.");
            }
            String folderText = folderField != null ? folderField.getText().trim() : "";
            if (folderText.isEmpty()) {
                return MdaExportContext.notReady("Enter a projects folder before exporting MDA.");
            }
            File projectsFolder = new File(folderText);
            String modality = modalityBox != null ? modalityBox.getValue() : null;
            String objective = extractIdFromDisplayString(objectiveBox != null ? objectiveBox.getValue() : null);
            String detector = extractIdFromDisplayString(detectorBox != null ? detectorBox.getValue() : null);
            if (modality == null || objective == null || detector == null) {
                return MdaExportContext.notReady("Select modality, objective, and detector before exporting MDA.");
            }

            SampleSetupResult sample = new SampleSetupResult(sampleName, projectsFolder, modality, objective, detector);

            String configFileLocation = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configFileLocation);

            String modalityFolder = ObjectiveUtils.createEnhancedFolderName(modality, objective);
            java.nio.file.Path sampleRoot = projectsFolder.toPath().resolve(sampleName);
            java.nio.file.Path modalityRoot = sampleRoot.resolve(modalityFolder);

            String firstAnnotationName = annotations.get(0).getName();
            AcquisitionCommandBuilder cmdBuilder = buildMdaCommand(
                    sample,
                    configFileLocation,
                    mgr,
                    modalityFolder,
                    firstAnnotationName == null ? "region" : firstAnnotationName);
            if (cmdBuilder == null) {
                return MdaExportContext.notReady(MDA_NO_CHANNELS_MESSAGE);
            }
            double pixelSize = mgr.getPixelSize(objective, detector);

            // Build the per-region tile lists. For pre-acquisition export we
            // synthesize centroids directly from the annotation bounds + camera
            // FOV without writing files (avoids polluting the project before
            // the user commits to actually acquiring).
            double[] fovUm = mgr.getCameraFOV(modality, objective, detector);
            double fovWumicrons = fovUm[0];
            double fovHumicrons = fovUm[1];
            double overlap = QPPreferenceDialog.getTileOverlapPercentProperty();

            // Prompt for the tiling FoV to use for THIS export. Pre-filled with the camera
            // FoV (so accepting the default reproduces the acquisition tiling exactly). The
            // use case is handing the position list to a device with a different field size --
            // e.g. the MicroManager laser scanner -- so its tiling matches that field, not the
            // camera's. MDA-export only: the real camera acquisition is unaffected.
            Window promptParent = (dialog != null && dialog.getDialogPane().getScene() != null)
                    ? dialog.getDialogPane().getScene().getWindow()
                    : null;
            Optional<double[]> fovChoice = promptTileFov(promptParent, fovWumicrons, fovHumicrons, overlap);
            if (fovChoice.isEmpty()) {
                return MdaExportContext.cancelled();
            }
            fovWumicrons = fovChoice.get()[0];
            fovHumicrons = fovChoice.get()[1];
            overlap = fovChoice.get()[2];
            double imagePixelSize = pixelSize;
            try {
                var gui = qupath.lib.gui.QuPathGUI.getInstance();
                if (gui != null && gui.getImageData() != null) {
                    imagePixelSize =
                            gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();
                }
            } catch (Exception ignored) {
                // Fall back to detector pixel size.
            }
            // Resolve the FULL-RES -> STAGE transform so synthesized centroids land in real stage
            // micrometers. The annotation centroids are in the OPEN IMAGE's full-res pixel space,
            // so we must apply the same full-res -> stage transform the acquisition uses -- NOT a
            // saved macro -> stage preset (that maps MACRO pixels, ~81 um/px, and applied to
            // full-res pixels, ~0.25 um/px, it produced coordinates off by ~300x: the reported
            // "numbers that don't match any stage coordinates" bug).
            //
            // Priority:
            //   1. MicroscopeController.getCurrentTransform() -- the live full-res -> stage
            //      transform established by the alignment step, identical to what the acquisition
            //      writes into TileConfiguration.txt (so the exported .pos matches the acquired one).
            //   2. A selected slide-specific preset that is ALREADY full-res -> stage (its scale
            //      matches the full-res pixel size), applied directly.
            // A macro -> stage preset alone cannot be applied to image pixels without the
            // green-box/data-bounds alignment context, so we refuse rather than emit garbage.
            AffineTransform transform = qupath.ext.qpsc.service.microscope.MicroscopeController.getInstance()
                    .getCurrentTransform();
            if (transform == null) {
                AffineTransformManager.TransformPreset preset =
                        (useExistingRadio != null && useExistingRadio.isSelected() && transformCombo != null)
                                ? transformCombo.getValue()
                                : null;
                AffineTransform presetTransform = preset != null ? preset.getTransform() : null;
                boolean presetIsSlideSpecific =
                        presetTransform != null && Math.abs(presetTransform.getScaleX() - imagePixelSize) < 1.0;
                if (presetIsSlideSpecific) {
                    logger.info(
                            "MDA export: using slide-specific preset '{}' (already full-res -> stage)",
                            preset.getName());
                    transform = presetTransform;
                } else {
                    return MdaExportContext.notReady(
                            "No stage alignment is available yet, so stage coordinates cannot be computed.\n\n"
                                    + "Run the alignment step (or acquire once) first -- then the exported MDA "
                                    + "positions will match the acquisition. A saved macro-scale preset alone "
                                    + "cannot be applied to the full-resolution image without alignment.");
                }
            }

            List<MdaExportAction.RegionPlan> regionPlans = new ArrayList<>(annotations.size());
            for (PathObject ann : annotations) {
                if (ann == null || ann.getROI() == null) {
                    continue;
                }
                String regionName = ann.getName() != null ? ann.getName() : "region";
                java.nio.file.Path regionDir = modalityRoot.resolve(regionName);
                List<TileStagePos> tiles =
                        synthesizeTileCentroids(ann, fovWumicrons, fovHumicrons, overlap, imagePixelSize, transform);
                regionPlans.add(new MdaExportAction.RegionPlan(regionName, regionDir, tiles));
            }
            if (regionPlans.isEmpty()) {
                return MdaExportContext.notReady("No usable annotations to export.");
            }

            return MdaExportContext.ready(sample, cmdBuilder, regionPlans, mgr, modalityChannelLibrary(mgr, modality));
        }

        /**
         * Footer "Save MDA..." handler. Builds the export context from the
         * current dialog state and writes MDA files; mirrors the per-modality
         * panel button so users who never open the modality section (or
         * who scroll past it) still have a discoverable export path. Errors
         * and "not ready" states surface via the same alerts that
         * {@link MdaExportAction#exportAndConfirm} uses, re-parented over
         * this dialog.
         */
        private void onSaveMdaFromFooter() {
            Window parentWindow = dialog.getDialogPane().getScene() != null
                    ? dialog.getDialogPane().getScene().getWindow()
                    : null;
            MdaExportContext ctx;
            try {
                ctx = buildMdaExportContext();
            } catch (RuntimeException ex) {
                logger.error("MDA export context build failed: {}", ex.getMessage(), ex);
                Alert err = new Alert(Alert.AlertType.ERROR);
                err.setTitle("MicroManager MDA Export");
                err.setHeaderText("Failed to build export context");
                err.setContentText(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                UserErrors.logAlert(logger, err);
                UIFunctions.showAlertOverParent(err, parentWindow);
                return;
            }
            if (ctx != null && ctx.isCancelled()) {
                return; // user dismissed the tile-FoV prompt -- abort silently
            }
            if (ctx == null || ctx.hasError()) {
                Alert info = new Alert(Alert.AlertType.INFORMATION);
                info.setTitle("MicroManager MDA Export");
                info.setHeaderText("Not ready to export");
                info.setContentText(
                        ctx != null
                                        && ctx.errorMessage() != null
                                        && !ctx.errorMessage().isBlank()
                                ? ctx.errorMessage()
                                : "Configure modality, objective, detector and annotations before exporting MDA.");
                UIFunctions.showAlertOverParent(info, parentWindow);
                return;
            }
            CompletableFuture.runAsync(() -> MdaExportAction.exportAndConfirm(
                            parentWindow,
                            ctx.sample(),
                            ctx.cmdBuilder(),
                            ctx.regions(),
                            ctx.configManager(),
                            ctx.channelLibrary()))
                    .exceptionally(t -> {
                        logger.error("MDA export task failed unexpectedly: {}", t.getMessage(), t);
                        return null;
                    });
        }

        /**
         * Tiles {@code annotation} into a grid of frame-sized cells with overlap and
         * maps the cell centroids through {@code transform} to obtain stage
         * micrometers. Returns an empty list if the annotation has no ROI.
         *
         * <p>This intentionally avoids writing {@code TileConfiguration.txt} files
         * (the heavyweight {@link qupath.ext.qpsc.acquisition.TilingUtilities} path
         * pollutes the project before the user has committed to an acquisition).
         */
        private static List<TileStagePos> synthesizeTileCentroids(
                PathObject annotation,
                double fovWumicrons,
                double fovHumicrons,
                double overlapPercent,
                double imagePixelSizeUm,
                AffineTransform transform) {
            if (annotation == null || annotation.getROI() == null) {
                return List.of();
            }
            var roi = annotation.getROI();
            double fovWpx = fovWumicrons / imagePixelSizeUm;
            double fovHpx = fovHumicrons / imagePixelSizeUm;
            double strideX = fovWpx * (1.0 - overlapPercent / 100.0);
            double strideY = fovHpx * (1.0 - overlapPercent / 100.0);
            if (strideX <= 0 || strideY <= 0) {
                return List.of();
            }
            // Buffer one full FOV on each side (matches TilingUtilities addBuffer=true).
            double minX = roi.getBoundsX() - fovWpx / 2.0;
            double minY = roi.getBoundsY() - fovHpx / 2.0;
            double maxX = roi.getBoundsX() + roi.getBoundsWidth() + fovWpx / 2.0;
            double maxY = roi.getBoundsY() + roi.getBoundsHeight() + fovHpx / 2.0;
            int cols = (int) Math.ceil((maxX - minX) / strideX);
            int rows = (int) Math.ceil((maxY - minY) / strideY);
            if (cols < 1) cols = 1;
            if (rows < 1) rows = 1;
            List<TileStagePos> out = new ArrayList<>(cols * rows);
            int idx = 0;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    double cxPx = minX + c * strideX + fovWpx / 2.0;
                    double cyPx = minY + r * strideY + fovHpx / 2.0;
                    // transform is the full-res -> stage transform (the caller guarantees it is
                    // non-null and full-res-scaled, matching the acquisition). Map the full-res
                    // centroid to real stage micrometers.
                    double[] stage =
                            TransformationFunctions.transformQuPathFullResToStage(new double[] {cxPx, cyPx}, transform);
                    // Z is unknown until autofocus runs; null keeps it out of the MM position list.
                    out.add(new TileStagePos(String.valueOf(idx++), stage[0], stage[1], null));
                }
            }
            return out;
        }

        /**
         * Modal prompt for the tiling field of view (in stage micrometers) to use for an MDA
         * export. Pre-filled with the camera FoV so accepting the default reproduces the
         * acquisition tiling exactly; the operator can enter a different width/height to tile the
         * annotations for another device's field (e.g. the MicroManager laser scanner). The
         * "apply tile overlap" checkbox reuses the current tile-overlap preference when ticked,
         * or 0% when unticked.
         *
         * @return {@code Optional.of(new double[]{fovWumicrons, fovHumicrons, overlapPercent})} on
         *     Export, or {@code Optional.empty()} if the user cancels. Must be called on the FX thread.
         */
        private Optional<double[]> promptTileFov(
                Window parent, double defaultFovWum, double defaultFovHum, double defaultOverlapPercent) {
            Dialog<ButtonType> d = new Dialog<>();
            d.setTitle("MDA Tile Field of View");
            d.setHeaderText("Tile field of view for the exported position list");
            if (parent != null) {
                d.initOwner(parent);
            }
            ButtonType exportType = new ButtonType("Export", ButtonBar.ButtonData.OK_DONE);
            d.getDialogPane().getButtonTypes().setAll(ButtonType.CANCEL, exportType);

            TextField widthField = new TextField(formatUm(defaultFovWum));
            TextField heightField = new TextField(formatUm(defaultFovHum));
            widthField.setPrefColumnCount(8);
            heightField.setPrefColumnCount(8);
            CheckBox overlapCheck =
                    new CheckBox(String.format("Apply tile overlap (%s%%)", formatUm(defaultOverlapPercent)));
            overlapCheck.setSelected(defaultOverlapPercent > 0);

            GridPane grid = new GridPane();
            grid.setHgap(8);
            grid.setVgap(8);
            grid.setPadding(new Insets(12));
            grid.add(new Label("Width (um):"), 0, 0);
            grid.add(widthField, 1, 0);
            grid.add(new Label("Height (um):"), 0, 1);
            grid.add(heightField, 1, 1);
            Label defaultHint = new Label(
                    String.format("Default = camera FoV %s x %s um", formatUm(defaultFovWum), formatUm(defaultFovHum)));
            defaultHint.getStyleClass().add("q-note");
            grid.add(defaultHint, 0, 2, 2, 1);
            grid.add(overlapCheck, 0, 3, 2, 1);
            d.getDialogPane().setContent(grid);

            // Disable Export while either field fails to parse as a positive number.
            Button exportButton = (Button) d.getDialogPane().lookupButton(exportType);
            Runnable validate = () -> exportButton.setDisable(
                    parsePositive(widthField.getText()) == null || parsePositive(heightField.getText()) == null);
            widthField.textProperty().addListener((o, ov, nv) -> validate.run());
            heightField.textProperty().addListener((o, ov, nv) -> validate.run());
            validate.run();

            Optional<ButtonType> result = d.showAndWait();
            if (result.isEmpty() || result.get() != exportType) {
                return Optional.empty();
            }
            Double w = parsePositive(widthField.getText());
            Double h = parsePositive(heightField.getText());
            if (w == null || h == null) {
                return Optional.empty();
            }
            double overlap = overlapCheck.isSelected() ? defaultOverlapPercent : 0.0;
            return Optional.of(new double[] {w, h, overlap});
        }

        /** Parses a strictly-positive double, or null if the text is blank / non-numeric / <= 0. */
        private static Double parsePositive(String text) {
            if (text == null || text.isBlank()) {
                return null;
            }
            try {
                double v = Double.parseDouble(text.trim());
                return v > 0 ? v : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        /** Formats a micron value for display, dropping a trailing ".0" for whole numbers. */
        private static String formatUm(double v) {
            if (v == Math.rint(v) && !Double.isInfinite(v)) {
                return Long.toString((long) v);
            }
            return String.format(Locale.ROOT, "%.1f", v);
        }

        private void updatePresetAgeLabel() {
            AffineTransformManager.TransformPreset preset = transformCombo.getValue();
            presetAgeLabel.setText(AlignmentHelper.presetAgeText(preset));
            String tone =
                    switch (AlignmentHelper.ageBand(AlignmentHelper.ageInDays(preset))) {
                        case CURRENT -> "q-tone-ok";
                        case AGING -> "q-tone-warn";
                        case OLD -> "q-tone-err";
                        case UNKNOWN -> "q-tone-muted";
                    };
            presetAgeLabel.getStyleClass().removeAll("q-tone-ok", "q-tone-warn", "q-tone-err", "q-tone-muted");
            presetAgeLabel.getStyleClass().addAll(tone, "acq-small", "q-strong");
        }

        private void updateRefinementRecommendation() {
            RefinementChoice recommended;
            String text;
            String why;
            if (forceFreshAlignment) {
                // Multi-slide batch: the slide is being aligned fresh for its current mount, so a
                // prior alignment (built for a different insert) must not be trusted -- recommend
                // verifying the fresh alignment with a single tile (which also captures the focus Z
                // that seeds the unattended acquire pass), not "proceed without refinement".
                if (isMultiSlotVerticalHolder()) {
                    // Multi-slot vertical holder (e.g. quad_v): each slide sits loosely in a tall
                    // slot, so its true orientation carries rotation + scale "play" that
                    // translation-only single-tile refinement cannot correct. MULTI_TILE solves a
                    // stage-space similarity from 2+ tiles. Horizontal inserts and single vertical
                    // slides keep the single-tile default.
                    recommended = RefinementChoice.MULTI_TILE;
                    why = "fresh alignment in a multi-slot vertical holder";
                    text = "[i] Recommendation: Multi-tile refinement -- "
                            + "this slide is aligned fresh in a multi-slide vertical holder, where slot "
                            + "play adds rotation and scale that single-tile (translation-only) cannot "
                            + "correct. Multi-tile solves rotation + scale from 2+ tiles and also captures "
                            + "the focus depth for unattended acquisition.";
                } else {
                    recommended = RefinementChoice.SINGLE_TILE;
                    why = "fresh alignment for the holder";
                    text = "[i] Recommendation: Single-tile refinement -- "
                            + "this slide is aligned fresh for the holder; any saved alignment was for a "
                            + "different insert and is not used. Single-tile verifies the alignment and "
                            + "captures the focus depth for unattended acquisition.";
                }
            } else if (hasSlideAlignment) {
                // Bounding-box images have auto-registered alignment from known
                // stage coordinates -- highest possible confidence, no refinement needed.
                recommended = RefinementChoice.NONE;
                why = "the image has a slide-specific alignment";
                text = "[i] Recommendation: Proceed without refinement "
                        + "(auto-registered from acquisition coordinates). Pick Single-tile refinement "
                        + "if the slide was removed and re-seated since the last acquisition -- the "
                        + "corrected alignment is saved for next time.";
            } else {
                // A saved scanner preset is selected here (the refinement section only shows when
                // "Use existing alignment" is active). Nothing about a preset says it still fits this
                // slide on this stage, so single-tile refinement verifies it in 2-3 minutes. Full
                // manual stays an explicit choice: defaulting old presets to it meant a 10-15 minute
                // re-alignment from scratch for presets that were still usable.
                long ageDays = AlignmentHelper.ageInDays(transformCombo.getValue());
                recommended = RefinementChoice.SINGLE_TILE;
                why = "a saved scanner preset is in use";
                text = AlignmentHelper.ageBand(ageDays) == AlignmentHelper.PresetAgeBand.OLD
                        ? "[i] Recommendation: Single-tile refinement (the saved transform is " + ageDays
                                + " days old -- verify it; choose Full manual to re-align from scratch)"
                        : "[i] Recommendation: Single-tile refinement (verifies the saved transform on this"
                                + " slide in 2-3 minutes)";
            }
            refinementRecommendationLabel.setText(text);
            if (refinementChosenByOperator) {
                logger.info(
                        "Refinement recommendation is {} ({}); keeping the operator's choice {}",
                        recommended,
                        why,
                        selectedRefinement());
                return;
            }
            switch (recommended) {
                case SINGLE_TILE -> singleTileRadio.setSelected(true);
                case MULTI_TILE -> multiTileRadio.setSelected(true);
                case CLICK_POSITION -> clickPositionRadio.setSelected(true);
                case FULL_MANUAL -> fullManualRadio.setSelected(true);
                default -> noRefineRadio.setSelected(true);
            }
            logger.info("Refinement default set to {} ({})", recommended, why);
        }

        /** The refinement radio currently selected. */
        private RefinementChoice selectedRefinement() {
            if (singleTileRadio.isSelected()) {
                return RefinementChoice.SINGLE_TILE;
            }
            if (multiTileRadio.isSelected()) {
                return RefinementChoice.MULTI_TILE;
            }
            if (clickPositionRadio.isSelected()) {
                return RefinementChoice.CLICK_POSITION;
            }
            if (fullManualRadio.isSelected()) {
                return RefinementChoice.FULL_MANUAL;
            }
            return RefinementChoice.NONE;
        }

        /**
         * True when the active Stage Map insert is a multi-slide holder whose slots are vertically
         * oriented (e.g. quad_v). Such holders hold each slide loosely in a tall slot, so a fresh
         * alignment needs multi-tile refinement (rotation + scale) rather than translation-only
         * single-tile. Single vertical slides and horizontal inserts return false. Best-effort: any
         * lookup failure falls back to false (keeping the single-tile default).
         */
        private boolean isMultiSlotVerticalHolder() {
            try {
                String insertId = PersistentPreferences.getStageMapInsert();
                if (insertId == null || insertId.isBlank()) {
                    return false;
                }
                StageInsert insert = StageInsertRegistry.getInsert(insertId);
                if (insert == null) {
                    return false;
                }
                List<StageInsert.SlidePosition> slots = insert.getSlides();
                if (slots == null || slots.size() <= 1) {
                    return false;
                }
                StageInsert.SlidePosition first = slots.get(0);
                return first.isVerticallyOriented() || first.getHeightUm() > first.getWidthUm();
            } catch (RuntimeException e) {
                logger.debug("Could not determine holder orientation for refinement default: {}", e.getMessage());
                return false;
            }
        }

        @Override
        protected void setupPreviewUpdateListeners() {
            super.setupPreviewUpdateListeners();

            // These listeners are registered here (not in createAlignmentSection) because
            // they reference fields from createRefinementSection (refinementBox, radio buttons, etc.)
            transformCombo.valueProperty().addListener((obs, old, preset) -> {
                updatePresetAgeLabel();
                updateRefinementRecommendation();
                refreshNextSteps();
                if (preset != null) {
                    PersistentPreferences.setLastSelectedTransform(preset.getName());
                }
            });

            useExistingRadio.selectedProperty().addListener((obs, old, selected) -> {
                // Show scanner combo only when selected AND scanner presets exist
                // AND a macro is reachable (the combo path requires green-box
                // detection on a macro image).
                boolean showScanner = selected && !availableTransforms.isEmpty() && hasMacroImage;
                transformSelectionBox.setVisible(showScanner);
                transformSelectionBox.setManaged(showScanner);
                refinementBox.setVisible(selected);
                refinementBox.setManaged(selected);
                PersistentPreferences.setUseExistingAlignment(selected);
                triggerPreviewUpdate();
                refreshNextSteps();
                refreshRail();
            });
            refinementGroup.selectedToggleProperty().addListener((obs, old, now) -> refreshNextSteps());
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static boolean openImageIsSubAcquisition(Project<?> project, qupath.lib.images.ImageData<?> data) {
            if (project == null || data == null) {
                return false;
            }
            return qupath.ext.qpsc.utilities.ImageMetadataManager.isSubAcquisition(
                    ((Project) project).getEntry((qupath.lib.images.ImageData) data));
        }

        /** The Alignment section's line on the Summary page. */
        private String alignmentSummary() {
            if (!useExistingRadio.isSelected()) {
                return "Manual alignment";
            }
            if (hasSlideAlignment) {
                return "Existing: the image's own slide alignment";
            }
            AffineTransformManager.TransformPreset preset = transformCombo.getValue();
            return "Existing: " + (preset != null ? preset.getName() : "(no transform selected)") + " "
                    + AlignmentHelper.presetAgeText(preset);
        }

        /** The Refinement section's line on the Summary page. */
        private String refinementSummary() {
            for (RadioButton rb :
                    List.of(noRefineRadio, singleTileRadio, multiTileRadio, clickPositionRadio, fullManualRadio)) {
                if (rb.isSelected()) {
                    return rb.getText();
                }
            }
            return "(none selected)";
        }

        /** Rewrites the "Next:" line from the alignment and refinement now selected. */
        private void refreshNextSteps() {
            if (nextStepsLabel == null || useExistingRadio == null || noRefineRadio == null) {
                return;
            }
            boolean manual = !useExistingRadio.isSelected();
            AffineTransformManager.TransformPreset preset = transformCombo != null ? transformCombo.getValue() : null;
            nextStepsLabel.setText(nextStepsText(
                    subAcquisition,
                    manual,
                    hasSlideAlignment,
                    preset != null ? preset.getName() : null,
                    manual ? RefinementChoice.NONE : selectedRefinement(),
                    annotationCount,
                    setupOnly));
        }

        /**
         * Check if the current alignment is a slide-specific refined alignment.
         * @return true if using a refined alignment
         */
        private boolean isUsingRefinedAlignment() {
            AffineTransformManager.TransformPreset preset = transformCombo.getValue();
            if (preset == null || preset.getTransform() == null) {
                return false;
            }

            // Check if this is a slide-specific alignment
            // Slide-specific alignments are saved when single-tile refinement is performed
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui == null || gui.getImageData() == null) {
                return false;
            }

            String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
            if (imageName == null) {
                return false;
            }

            // Check if alignment file exists for this specific image
            Project<BufferedImage> project = gui.getProject();
            if (project == null) {
                return false;
            }

            AffineTransform slideTransform = AffineTransformManager.loadSlideAlignment(project, imageName);

            return slideTransform != null;
        }

        /**
         * Get the date when the slide-specific alignment was created.
         * @return formatted date string, or null if not available
         */
        private String getRefinedAlignmentDate() {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui == null || gui.getImageData() == null) {
                return null;
            }

            String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
            if (imageName == null) {
                return null;
            }

            Project<BufferedImage> project = gui.getProject();
            if (project == null) {
                return null;
            }

            String dateStr = AffineTransformManager.getSlideAlignmentDate(project, imageName);
            if (dateStr == null) {
                return null;
            }

            // Parse and format date for display
            Date date = parseAlignmentTimestamp(dateStr);
            if (date == null) {
                return dateStr; // Return as-is if parsing fails
            }
            return new SimpleDateFormat("MMM d, yyyy").format(date);
        }

        /**
         * Parses an alignment-JSON {@code timestamp} string into a {@link Date}.
         *
         * <p>Save sites write the timestamp with {@code new Date().toString()}
         * ({@code "EEE MMM d HH:mm:ss zzz yyyy"}, US locale), but some external
         * files use ISO-like {@code "yyyy-MM-dd HH:mm:ss"}. Try both so
         * the "Last refined" banner and the age-based outdated warning work for
         * either. Returns {@code null} when neither format matches.
         */
        private Date parseAlignmentTimestamp(String dateStr) {
            if (dateStr == null || dateStr.isBlank()) {
                return null;
            }
            String[] patterns = {"EEE MMM d HH:mm:ss zzz yyyy", "yyyy-MM-dd HH:mm:ss"};
            for (String pattern : patterns) {
                try {
                    return new SimpleDateFormat(pattern, java.util.Locale.US).parse(dateStr);
                } catch (Exception ignore) {
                    // try the next pattern
                }
            }
            return null;
        }

        /**
         * Calculate the age of the refined alignment in days.
         * @return number of days since alignment was created, or -1 if unable to determine
         */
        private long getAlignmentAgeInDays() {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui == null || gui.getImageData() == null) {
                return -1;
            }

            String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
            if (imageName == null) {
                return -1;
            }

            Project<BufferedImage> project = gui.getProject();
            if (project == null) {
                return -1;
            }

            String dateStr = AffineTransformManager.getSlideAlignmentDate(project, imageName);
            if (dateStr == null) {
                return -1;
            }

            Date alignmentDate = parseAlignmentTimestamp(dateStr);
            if (alignmentDate == null) {
                return -1;
            }
            long diffMs = new Date().getTime() - alignmentDate.getTime();
            return diffMs / (1000 * 60 * 60 * 24); // Convert to days
        }

        /**
         * Create an informational banner indicating that a refined alignment is being used.
         * @param date Date the alignment was refined
         * @param ageInDays Age of the alignment in days
         * @return HBox containing the banner
         */
        private HBox createRefinedAlignmentBanner(String date, long ageInDays) {
            HBox banner = new HBox(10);

            // Determine if alignment is outdated (> 1 day)
            boolean isOutdated = ageInDays > 1;

            // Style based on age
            banner(banner, isOutdated ? "acq-note" : "acq-info");
            String toneText = isOutdated ? "q-tone-warn" : "q-tone-info";

            // Icon
            Label iconLabel = new Label(isOutdated ? "[!]" : "[*]");
            iconLabel.getStyleClass().addAll(toneText, "q-strong");

            // Message
            VBox messageBox = new VBox(2);

            // Title
            String titleText =
                    isOutdated ? "Previously Refined Alignment May Be Outdated" : "Using Previously Refined Alignment";
            Label titleLabel = new Label(titleText);
            titleLabel.getStyleClass().addAll(toneText, "q-strong");

            // Date with age indicator
            String ageText;
            if (ageInDays == 0) {
                ageText = "today";
            } else if (ageInDays == 1) {
                ageText = "yesterday";
            } else if (ageInDays > 1) {
                ageText = String.format("%d days ago", ageInDays);
            } else {
                ageText = ""; // Unknown age
            }

            String detailText = date != null
                    ? String.format("Last refined: %s%s", date, ageText.isEmpty() ? "" : " (" + ageText + ")")
                    : "Last refined: Unknown";
            Label detailLabel = new Label(detailText);
            detailLabel.getStyleClass().add("q-note");

            // Recommendation
            String recommendationText = isOutdated
                    ? "The system may have shifted - consider re-aligning"
                    : "Recommendation: Proceed without refinement";
            Label recommendationLabel = new Label(recommendationText);
            recommendationLabel.getStyleClass().addAll(toneText, "acq-small");

            messageBox.getChildren().addAll(titleLabel, detailLabel, recommendationLabel);

            banner.getChildren().addAll(iconLabel, messageBox);
            return banner;
        }

        @Override
        protected void updatePreviewPanel() {
            try {
                String modality = modalityBox.getValue();
                String objective = extractIdFromDisplayString(objectiveBox.getValue());
                String detector = extractIdFromDisplayString(detectorBox.getValue());

                if (modality == null || objective == null || detector == null) {
                    previewTilesLabel.setText("--");
                    previewTimeLabel.setText("--");
                    previewStorageLabel.setText("--");
                    return;
                }

                // Get FOV in microns
                double[] fov = configManager.getModalityFOV(modality, objective, detector);
                if (fov == null) {
                    previewTilesLabel.setText("-- (FOV not available)");
                    return;
                }
                double fovXUm = fov[0];
                double fovYUm = fov[1];

                // Image pixel size, to convert annotation bounds from pixels to microns
                QuPathGUI gui = QuPathGUI.getInstance();
                double imagePixelSize = previewPixelSizeUm(gui == null ? null : gui.getImageData());
                if (Double.isNaN(imagePixelSize)) {
                    logger.debug("Acquisition preview: no open image with a pixel size; no estimate shown");
                    previewTilesLabel.setText("-- (image pixel size not available)");
                    previewTimeLabel.setText("--");
                    previewStorageLabel.setText("--");
                    return;
                }

                // Calculate actual tile count from annotation bounds
                double overlapPercent = QPPreferenceDialog.getTileOverlapPercentProperty();
                int totalTiles = calculateTileCount(fovXUm, fovYUm, overlapPercent, imagePixelSize);

                // Get per-tile image count (angles for PPM, channels for fluorescence/BF-IF)
                int imagesPerTile = getImagesPerTileForModality(modality);

                // Z-stack multiplier
                int zPlanes = zPlaneCount();

                int totalImages = totalTiles * imagesPerTile * zPlanes;

                // Time-lapse multiplier, timed as in Bounded Acquisition: an interval-bound
                // run takes (N-1) intervals to start the last timepoint, plus its acquisition.
                int timepoints = 1;
                double intervalSec = 0.0;
                if (PersistentPreferences.isTimeLapseEnabled()) {
                    timepoints = Math.max(1, PersistentPreferences.getTimeLapseTimepoints());
                    intervalSec = Math.max(0.0, PersistentPreferences.getTimeLapseIntervalSec());
                }
                double perTimepointAcqSec = estimatedAcquisitionSec(totalImages);
                lastPerTimepointSec = perTimepointAcqSec;
                totalImages *= timepoints;
                double estimatedSec = timepoints > 1
                        ? Math.max(
                                estimatedAcquisitionSec(totalImages),
                                (timepoints - 1) * intervalSec + perTimepointAcqSec)
                        : perTimepointAcqSec;

                // Update labels with actual counts
                String zSuffix = (zPlanes > 1 ? String.format(" x %d Z-planes", zPlanes) : "")
                        + (timepoints > 1 ? String.format(" x %d timepoints", timepoints) : "");
                if (imagesPerTile > 1) {
                    String unit = isMultiAngle(modality) ? "angles" : "channels";
                    previewTilesLabel.setText(String.format(
                            "%,d tiles x %d %s%s = %,d images", totalTiles, imagesPerTile, unit, zSuffix, totalImages));
                } else {
                    previewTilesLabel.setText(
                            String.format("%,d tiles%s = %,d images", totalTiles, zSuffix, totalImages));
                }

                String timeEstimate = formatTimeEstimate(estimatedSec);
                previewTimeLabel.setText(timeEstimate);

                // Storage estimate: ~4 MB per image
                double estimatedMB = totalImages * 4.0;
                String storageEstimate = formatStorage(estimatedMB);
                previewStorageLabel.setText(storageEstimate);

            } catch (Exception e) {
                logger.debug("Preview update error: {}", e.getMessage());
            }
        }

        /**
         * Calculates the total tile count for all annotations.
         *
         * @param fovWidthMicrons FOV width in microns
         * @param fovHeightMicrons FOV height in microns
         * @param overlapPercent Overlap percentage
         * @param imagePixelSize Image pixel size in microns
         * @return Total number of tiles
         */
        private int calculateTileCount(double fovXUm, double fovYUm, double overlapPercent, double imagePixelSize) {
            if (annotations.isEmpty()) {
                return 0;
            }

            // Effective FOV size considering overlap
            double effectiveFovWidth = fovXUm * (1 - overlapPercent / 100.0);
            double effectiveFovHeight = fovYUm * (1 - overlapPercent / 100.0);

            int totalTiles = 0;
            for (PathObject ann : annotations) {
                if (ann.getROI() != null) {
                    // Get annotation bounds in pixels, convert to microns
                    double annWidthUm = ann.getROI().getBoundsWidth() * imagePixelSize;
                    double annHeightUm = ann.getROI().getBoundsHeight() * imagePixelSize;

                    // Add buffer (half FOV on each side) like TilingUtilities does
                    annWidthUm += fovXUm;
                    annHeightUm += fovYUm;

                    // Calculate tiles for this annotation
                    int tilesX = (int) Math.ceil(annWidthUm / effectiveFovWidth);
                    int tilesY = (int) Math.ceil(annHeightUm / effectiveFovHeight);
                    totalTiles += tilesX * tilesY;
                }
            }

            return totalTiles;
        }

        private ExistingImageAcquisitionConfig createResult() {
            try {
                String sampleName = sampleNameField.getText().trim();
                File projectsFolder = new File(folderField.getText().trim());
                String modality = modalityBox.getValue();
                String objective = extractIdFromDisplayString(objectiveBox.getValue());
                String detector = extractIdFromDisplayString(detectorBox.getValue());

                boolean useExisting = useExistingRadio.isSelected();
                AffineTransformManager.TransformPreset transform = useExisting ? transformCombo.getValue() : null;

                RefinementChoice refinement = selectedRefinement();
                logger.info(
                        "Refinement at Start: {} (chosen by the operator: {}; selected toggle: {})",
                        refinement,
                        refinementChosenByOperator,
                        refinementGroup.getSelectedToggle() instanceof RadioButton rb ? rb.getText() : "none");

                // Angle / channel-intensity overrides + focus channel from modality UI
                // (green box params handled by ExistingAlignmentPath)
                ModalityPanelSelections panel = readModalityPanelSelections();

                qupath.ext.qpsc.service.OutputFormat stitchingOrganization = selectedStitchingOrganization();

                String afStrategyProtocol = saveAfStrategyChoice();

                // Get white balance settings from ComboBox.
                // Force "off" when the WB row is hidden (non-JAI cameras or
                // modalities that don't use WB, e.g. Fluorescence).
                String wbMode = currentWbModeProtocol();
                boolean enableWhiteBalance = !"off".equals(wbMode);
                boolean perAngleWhiteBalance = "per_angle".equals(wbMode);

                saveSelections("Existing image acquisition", sampleName, modality, objective, detector);

                logger.info(
                        "Created acquisition config: sample={}, modality={}, useExisting={}, refinement={}, "
                                + "wbMode={}, enableWB={}, perAngleWB={}",
                        sampleName,
                        modality,
                        useExisting,
                        refinement,
                        wbMode,
                        enableWhiteBalance,
                        perAngleWhiteBalance);

                String innerAxis = resolveInnerAxis(modality);

                return new ExistingImageAcquisitionConfig(
                        sampleName,
                        projectsFolder,
                        hasOpenProject,
                        modality,
                        objective,
                        detector,
                        useExisting,
                        transform,
                        refinement,
                        panel.angleOverrides(),
                        panel.channelIntensityOverrides(),
                        panel.focusChannelId(),
                        afStrategyProtocol,
                        enableWhiteBalance,
                        perAngleWhiteBalance,
                        wbMode,
                        innerAxis,
                        panel.splitChannelIds(),
                        panel.alignmentChannelIds(),
                        stitchingOrganization,
                        panel.dedicatedFocusChannel(),
                        saveRawTilesChosen());

            } catch (Exception e) {
                logger.error("Error creating result", e);
                return null;
            }
        }
    }
}
