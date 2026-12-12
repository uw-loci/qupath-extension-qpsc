package qupath.ext.qpsc.ui.background;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.kordamp.ikonli.javafx.FontIcon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.acquisition.StagePositionManager;
import qupath.ext.qpsc.background.BackgroundSettingsReader;
import qupath.ext.qpsc.background.BackgroundValidityChecker;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.controller.BackgroundCollectionWorkflow.BackgroundCollectionResult;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.modality.ppm.RotationManager;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.WbMode;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.service.microscope.MountedHardware;
import qupath.ext.qpsc.state.ModalityState;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.ui.calibration.CalibrationAdviceDialog;
import qupath.ext.qpsc.ui.style.Card;
import qupath.ext.qpsc.ui.style.ModalityBand;
import qupath.ext.qpsc.ui.style.QpscStyle;
import qupath.ext.qpsc.ui.style.StatusFooter;
import qupath.ext.qpsc.utilities.DocumentationHelper;
import qupath.fx.dialogs.Dialogs;

/**
 * BackgroundCollectionController - UI for background image acquisition
 *
 * <p>Provides a dialog for:
 * <ul>
 *   <li>Selecting modality</li>
 *   <li>Adjusting exposure times for each angle</li>
 *   <li>Choosing output folder</li>
 *   <li>Persisting exposure changes back to YAML config</li>
 * </ul>
 */
public class BackgroundCollectionController {

    private static final Logger logger = LoggerFactory.getLogger(BackgroundCollectionController.class);

    private ComboBox<String> modalityComboBox;
    private ComboBox<String> objectiveComboBox;
    private ComboBox<String> detectorComboBox;
    private TextField outputPathField;
    private BackgroundProfileSelector backgroundProfileSelector;
    private ComboBox<String> wbModeComboBox;
    private VBox
            exposurePaneRoot; // exposure label + validation label + exposure controls; hidden when WB owns exposures
    private VBox exposureControlsPane;
    private List<AngleExposure> currentAngleExposures = new ArrayList<>();
    private List<TextField> exposureFields = new ArrayList<>();
    private List<TextField> angleFields = new ArrayList<>(); // Track angle fields for PPM
    private TextField targetIntensityField;
    /** 1, 5 or 9 positions; see {@link #buildPositionsRow()}. */
    private ComboBox<Integer> positionsCombo;
    /** Spacing between positions in um; blank = one field of view. */
    private TextField spacingField;

    private Label positionsHint;
    private HBox targetIntensityRow;
    private HBox wbModeRow;
    private BackgroundSettingsReader.BackgroundSettings existingBackgroundSettings;
    private Label backgroundValidationLabel;
    private VBox wbValidityPanel;
    private ComboBox<String> profileComboBox;
    private HBox profileRow;
    private Label lampIntensityLabel;
    private HBox lampRow;
    // Exposure-mode selector: visible only for monochrome BF / PPM with profiles.
    // Lets the user say which lever drives the BG exposure - profile, adaptive
    // target, or both (with a warning the resulting exposure won't match the
    // profile's nominal value).
    private ToggleGroup bgExposureModeGroup;
    private RadioButton modeProfileRadio;
    private RadioButton modeTargetRadio;
    private RadioButton modeOverrideRadio;
    private VBox bgExposureModeBox;
    private Label bgExposureModeAdvisory;
    // Lock to keep the radio listener from re-applying mode state while we are
    // programmatically restoring the saved selection during refresh.
    private boolean restoringModeSelection = false;

    // The one dialog instance currently on screen, or null. Only touched on the FX thread.
    private static Dialog<BackgroundCollectionResult> activeDialog;

    /**
     * Shows the background collection dialog and returns the result.
     *
     * @return CompletableFuture with BackgroundCollectionResult, or null if canceled
     */
    public static CompletableFuture<BackgroundCollectionResult> showDialog() {
        var controller = new BackgroundCollectionController();
        return controller.showDialogInternal();
    }

    private CompletableFuture<BackgroundCollectionResult> showDialogInternal() {
        CompletableFuture<BackgroundCollectionResult> future = new CompletableFuture<>();

        Platform.runLater(() -> {
            try {
                // Modality was the only thing preventing a second copy from being opened
                // off the menu while this one is up. Guard it explicitly.
                if (activeDialog != null && activeDialog.getDialogPane().getScene() != null) {
                    javafx.stage.Window win =
                            activeDialog.getDialogPane().getScene().getWindow();
                    if (win != null && win.isShowing()) {
                        logger.info("Background collection dialog already open - bringing to front");
                        win.requestFocus();
                        if (win instanceof Stage openStage) {
                            openStage.toFront();
                        }
                        future.complete(null);
                        return;
                    }
                }

                Dialog<BackgroundCollectionResult> dialog = buildDialog(future);

                // Show dialog
                DialogOwner.own(dialog);
                dialog.showAndWait().ifPresent(result -> {});
                // If future wasn't completed by the OK handler (user canceled), complete with null
                if (!future.isDone()) {
                    future.complete(null);
                }

            } catch (Exception e) {
                logger.error("Error creating background collection dialog", e);
                future.completeExceptionally(e);
            }
        });

        return future;
    }

    /**
     * Builds the dialog without showing it: band header, the settings cards in a scroll pane, the
     * run status line, the buttons and the status footer. FX thread.
     *
     * @param future completed with null once a collection has run (the run happens here, not in
     *     the caller)
     */
    private Dialog<BackgroundCollectionResult> buildDialog(CompletableFuture<BackgroundCollectionResult> future) {
        FooterDialogPane pane = new FooterDialogPane();
        StatusFooter footer = pane.footer();
        Dialog<BackgroundCollectionResult> dialog = new Dialog<>();
        dialog.setDialogPane(pane);
        // Non-modal so the operator can follow this dialog's own instructions --
        // "position the microscope at a clean, blank area" and "set hardware via
        // the Live Viewer Camera tab" both need windows an application-modal
        // dialog would lock out. showAndWait() below still blocks the workflow.
        dialog.initModality(Modality.NONE);
        activeDialog = dialog;
        dialog.setTitle("Background Collection");
        Button adviceButton = new Button("Advice");
        adviceButton.setTooltip(new Tooltip("Best practices for background image collection"));
        adviceButton.setOnAction(ev -> CalibrationAdviceDialog.showBackgroundAdvice());
        Button helpButton = DocumentationHelper.createHelpButton("backgroundCollection");
        HBox headerTools = new HBox(6, adviceButton);
        headerTools.setAlignment(Pos.CENTER_RIGHT);
        // The band lets its title wrap before it squeezes these.
        adviceButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        headerTools.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        if (helpButton != null) headerTools.getChildren().add(helpButton);
        // The band follows the selected modality (the modality list below sets it).
        pane.setHeader(new ModalityBand(
                "Background Collection",
                "Configure background image acquisition for flat field correction",
                headerTools));
        if (pane.getScene() != null) {
            QpscStyle.markOwnCue(pane.getScene().getWindow());
        }

        // Reload config to pick up any recent WB calibration changes
        // (WB writes directly to the YAML; the in-memory cache may be stale)
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath != null) {
                MicroscopeConfigManager.getInstance(configPath).reload(configPath);
                logger.info("Reloaded config before background collection dialog");
            }
        } catch (Exception ex) {
            logger.debug("Could not reload config: {}", ex.getMessage());
        }

        // Create UI - wrap content in ScrollPane to handle variable height
        VBox content = createDialogContent();

        // Install the ModalityState -> combo sync listener now that we
        // have the Dialog handle (so we can detach on close).
        ModalityState modalityState = ModalityState.getInstance();
        javafx.beans.value.ChangeListener<String> stateListener = (obs, oldV, newV) -> {
            if (newV != null
                    && !newV.equals(modalityComboBox.getValue())
                    && modalityComboBox.getItems().contains(newV)) {
                modalityComboBox.setValue(newV);
            }
        };
        modalityState.modalityProperty().addListener(stateListener);
        FooterFeed feed = new FooterFeed(footer);
        footer.objectiveProperty()
                .bind(javafx.beans.binding.Bindings.createStringBinding(
                        () -> objectiveComboBox.getValue() == null ? "" : objectiveComboBox.getValue(),
                        objectiveComboBox.valueProperty()));
        dialog.setOnShown(ev -> feed.start());
        dialog.setOnHidden(ev -> {
            modalityState.modalityProperty().removeListener(stateListener);
            feed.stop();
            activeDialog = null;
        });
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);

        dialog.getDialogPane().setContent(scrollPane);
        dialog.getDialogPane().setPrefWidth(620);
        dialog.getDialogPane().setPrefHeight(700);
        dialog.getDialogPane().setMinHeight(400);
        dialog.setResizable(true);

        // Add buttons
        ButtonType okButtonType = new ButtonType("Acquire Backgrounds", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(okButtonType, ButtonType.CANCEL);
        UIFunctions.neverDefaultButton(dialog.getDialogPane().lookupButton(okButtonType));

        // Disable OK button initially
        Button okButton = (Button) dialog.getDialogPane().lookupButton(okButtonType);
        // Drawn as the main action; still not the default button (Enter does not start a run).
        okButton.getStyleClass().add("primary");
        // Its own width: a bold label in the bar's uniform width was cut on Linux.
        ButtonBar.setButtonUniformSize(okButton, false);
        okButton.setDisable(true);

        // Enable OK when valid modality and objective are selected
        modalityComboBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            boolean isValid = newVal != null
                    && objectiveComboBox.getValue() != null
                    && !outputPathField.getText().trim().isEmpty();
            okButton.setDisable(!isValid);
            if (newVal != null) {
                updateObjectiveSelection(newVal);
                updateProfileAndLampRow();
                updateExposureModeSelectorVisibility();
                updateTargetIntensityVisibility();
                // Only update exposure controls if both modality and objective are selected
                if (objectiveComboBox.getValue() != null) {
                    updateExposureControlsWithBackground(newVal, objectiveComboBox.getValue());
                }
            } else {
                // Clear objectives when modality is cleared
                objectiveComboBox.getItems().clear();
                objectiveComboBox.setDisable(true);
                clearExposureControls();
                updateExposureModeSelectorVisibility();
            }
        });

        // Add objective change listener
        objectiveComboBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            boolean isValid = modalityComboBox.getValue() != null
                    && newVal != null
                    && !outputPathField.getText().trim().isEmpty();
            okButton.setDisable(!isValid);
            updateProfileAndLampRow();
            updateExposureModeSelectorVisibility();
            // Update exposure controls when objective changes (if modality is also selected)
            if (newVal != null && modalityComboBox.getValue() != null) {
                updateExposureControlsWithBackground(modalityComboBox.getValue(), newVal);
            } else {
                clearExposureControls();
            }
        });

        // Detector listener: storage path + WB validity panel + exposure
        // controls are all detector-scoped, so refresh everything that
        // sources from `detectorComboBox.getValue()`.
        detectorComboBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && !newVal.isEmpty()) {
                PersistentPreferences.setLastDetector(newVal);
            }
            // Camera-type (JAI vs mono) is detector-specific, so re-evaluate
            // both the WB controls and target-intensity visibility plus the
            // exposure pane (which is hidden for RGB+WB-on) and the
            // exposure-mode selector (RGB hides it entirely).
            loadTargetIntensityFromConfig();
            updateTargetIntensityVisibility();
            updateWbControlsVisibility();
            updateExposurePaneVisibility();
            updateExposureModeSelectorVisibility();
            if (modalityComboBox.getValue() != null && objectiveComboBox.getValue() != null) {
                updateExposureControlsWithBackground(modalityComboBox.getValue(), objectiveComboBox.getValue());
            }
        });

        outputPathField.textProperty().addListener((obs, oldVal, newVal) -> {
            boolean isValid = modalityComboBox.getValue() != null
                    && objectiveComboBox.getValue() != null
                    && !newVal.trim().isEmpty();
            okButton.setDisable(!isValid);
        });

        // If modality was pre-selected from preferences, trigger objective
        // population now (listeners were not yet attached when setValue was called
        // inside createDialogContent, so we need to manually kick off the chain).
        if (modalityComboBox.getValue() != null) {
            logger.info(
                    "Background dialog: modality pre-selected='{}', triggering objective population",
                    modalityComboBox.getValue());
            updateObjectiveSelection(modalityComboBox.getValue());
            // updateObjectiveSelection sets the objective value if a match is found,
            // which triggers the objectiveComboBox listener (line ~121) that calls
            // updateExposureControlsWithBackground. Only call it explicitly if the
            // listener didn't fire (objective still null after population).
            if (objectiveComboBox.getValue() != null) {
                logger.info(
                        "Background dialog: objective pre-selected='{}' via preferences", objectiveComboBox.getValue());
                // Listener already called updateExposureControlsWithBackground;
                // just enable the OK button if output path is set.
                okButton.setDisable(outputPathField.getText().trim().isEmpty());
            } else {
                logger.warn(
                        "Background dialog: no objective was pre-selected "
                                + "(lastObjective='{}' not found in available objectives)",
                        qupath.ext.qpsc.state.ObjectiveState.getInstance().getObjective());
            }
        }

        // Add a status label at the bottom for acquisition progress
        Label acquiringLabel = new Label();
        showRunState(acquiringLabel, "q-wbg-info-text");
        acquiringLabel.setVisible(false);
        acquiringLabel.managedProperty().bind(acquiringLabel.visibleProperty());
        acquiringLabel.setWrapText(true);
        acquiringLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        acquiringLabel.setPadding(new Insets(0, 16, 10, 16));
        // Add it below the scroll pane
        VBox.setVgrow(scrollPane, javafx.scene.layout.Priority.ALWAYS);
        VBox dialogContent = new VBox(0, scrollPane, acquiringLabel);
        dialog.getDialogPane().setContent(dialogContent);

        // Intercept OK button to run acquisition while keeping dialog open
        okButton.addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            // Prevent dialog from closing
            event.consume();

            BackgroundCollectionResult result = createResult();
            if (result == null) return;

            // Mode C (OVERRIDE) confirmation: the adaptive target will
            // overwrite the profile's nominal exposure for this BG. The
            // resulting background will be tagged to the profile but its
            // exposure will not match the profile - flag it explicitly.
            if (PersistentPreferences.BG_EXPOSURE_MODE_OVERRIDE.equals(result.exposureMode())) {
                if (!confirmOverrideMode(result.profileKey(), result.targetIntensity())) {
                    return;
                }
            }

            // Remember the output path for next time
            saveOutputPath(result.outputPath());

            // Save exposure changes to YAML config
            saveExposureChangesToConfig(result.modality(), result.angleExposures());

            // Disable all controls during acquisition
            okButton.setDisable(true);
            Button cancelBtn = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
            if (cancelBtn != null) cancelBtn.setDisable(true);
            acquiringLabel.setText("Acquiring background images, please wait...");
            acquiringLabel.setVisible(true);

            // Run acquisition in background
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                        qupath.ext.qpsc.controller.BackgroundCollectionWorkflow.executeBackgroundAcquisitionDirect(
                                result.modality(),
                                result.objective(),
                                result.detector(),
                                result.angleExposures(),
                                result.outputPath(),
                                result.backgroundProfile(),
                                result.wbMode(),
                                result.targetIntensity(),
                                result.profileKey(),
                                result.exposureMode(),
                                result.positions());
                    })
                    .thenRun(() -> {
                        Platform.runLater(() -> {
                            acquiringLabel.setText("Background collection complete!");
                            showRunState(acquiringLabel, "q-wbg-ok-text");
                            // Complete with null -- acquisition already ran above.
                            // Completing with result would trigger run()'s thenAccept
                            // and execute the acquisition a second time.
                            future.complete(null);
                            // Close dialog after a brief pause
                            new javafx.animation.PauseTransition(javafx.util.Duration.seconds(1.5))
                                    .onFinishedProperty()
                                    .set(e2 -> dialog.close());
                            javafx.animation.PauseTransition pause =
                                    new javafx.animation.PauseTransition(javafx.util.Duration.seconds(1.5));
                            pause.setOnFinished(e2 -> dialog.close());
                            pause.play();
                        });
                    })
                    .exceptionally(ex -> {
                        Platform.runLater(() -> {
                            acquiringLabel.setText("Acquisition failed: " + ex.getMessage());
                            showRunState(acquiringLabel, "q-wbg-err-text");
                            okButton.setDisable(false);
                            if (cancelBtn != null) cancelBtn.setDisable(false);
                        });
                        return null;
                    });
        });

        // Set result converter for cancel
        dialog.setResultConverter(dialogButton -> null);
        return dialog;
    }

    /** Shows the run status line in one state's color (qpsc.css), bold. */
    private static void showRunState(Label label, String styleClass) {
        label.getStyleClass().removeAll("q-wbg-info-text", "q-wbg-ok-text", "q-wbg-err-text");
        label.getStyleClass().addAll(styleClass);
        if (!label.getStyleClass().contains("q-wbg-strong")) {
            label.getStyleClass().add("q-wbg-strong");
        }
    }

    /**
     * A dialog pane whose button bar sits in a kit action bar with the status footer under it, so
     * the footer is the window's last line, as on every main QPSC window.
     */
    private static final class FooterDialogPane extends DialogPane {
        // No initializer on purpose: createButtonBar() sets it from inside the super constructor,
        // and an initializer would run after that and clear it.
        private StatusFooter footer;

        FooterDialogPane() {
            getStyleClass().add("q-wbg-bgpane");
        }

        @Override
        protected Node createButtonBar() {
            Node bar = super.createButtonBar();
            HBox actions = new HBox(bar);
            actions.getStyleClass().add("q-actions");
            HBox.setHgrow(bar, javafx.scene.layout.Priority.ALWAYS);
            footer = new StatusFooter();
            return new VBox(actions, footer);
        }

        StatusFooter footer() {
            return footer;
        }
    }

    /**
     * Feeds the footer: connection state (checked every two seconds; reading it does no I/O) and
     * the stage position from the shared poller, which polls only while someone listens. Started
     * when the dialog is shown and stopped when it closes.
     */
    private static final class FooterFeed {
        private final StatusFooter footer;
        private final javafx.animation.Timeline connectionCheck;
        private final java.beans.PropertyChangeListener stageListener;
        private boolean listening;
        private boolean connected;

        FooterFeed(StatusFooter footer) {
            this.footer = footer;
            this.connectionCheck = new javafx.animation.Timeline(
                    new javafx.animation.KeyFrame(javafx.util.Duration.seconds(2), e -> showConnection()));
            connectionCheck.setCycleCount(javafx.animation.Animation.INDEFINITE);
            this.stageListener = evt -> Platform.runLater(this::showStage);
        }

        void start() {
            showConnection();
            showStage();
            connectionCheck.play();
            if (!listening) {
                StagePositionManager.getInstance().addPropertyChangeListener(stageListener);
                listening = true;
            }
        }

        void stop() {
            connectionCheck.stop();
            if (listening) {
                StagePositionManager.getInstance().removePropertyChangeListener(stageListener);
                listening = false;
            }
        }

        private void showConnection() {
            boolean was = connected;
            try {
                connected = MicroscopeController.getInstance().isConnected();
            } catch (RuntimeException e) {
                connected = false;
            }
            if (was != connected) {
                showStage();
            }
            footer.setConnection(
                    connected ? StatusFooter.Connection.CONNECTED : StatusFooter.Connection.DISCONNECTED,
                    connected ? "Connected to microscope server" : "Not connected to microscope server");
        }

        private void showStage() {
            if (!connected) {
                // The poller keeps its last values while the server is gone; they are not where
                // the stage is now.
                footer.setStagePosition(null, null, null);
                return;
            }
            StagePositionManager spm = StagePositionManager.getInstance();
            double x = spm.getX();
            double y = spm.getY();
            double z = spm.getZ();
            footer.setStagePosition(Double.isNaN(x) ? null : x, Double.isNaN(y) ? null : y, Double.isNaN(z) ? null : z);
        }
    }

    private VBox createDialogContent() {
        VBox content = new VBox();
        content.getStyleClass().add("q-body");

        // Instructions
        Label instructionLabel =
                new Label("Position the microscope at a clean, blank area before starting acquisition.\n"
                        + "Background images will be saved with no processing applied.");
        instructionLabel.setWrapText(true);
        instructionLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        FontIcon infoIcon = new FontIcon("ion4-md-information-circle");
        infoIcon.getStyleClass().add("q-icon-md");
        instructionLabel.setGraphic(infoIcon);
        instructionLabel.setGraphicTextGap(8);

        // Modality selection
        GridPane modalityPane = formGrid();
        VBox folderPane = new VBox(4);

        Label modalityLabel = new Label("Modality:");
        modalityLabel.setTooltip(new Tooltip("Select the imaging modality for background collection"));
        modalityComboBox = new ComboBox<>();
        // Get available modalities from configuration
        try {
            String configPath = qupath.ext.qpsc.preferences.QPPreferenceDialog.getMicroscopeConfigFileProperty();
            logger.info("Background dialog: configPath = '{}'", configPath);
            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
            Set<String> availableModalities = configManager.getAvailableModalities();
            logger.info("Background dialog: found {} modalities: {}", availableModalities.size(), availableModalities);
            modalityComboBox.getItems().addAll(availableModalities);
        } catch (Exception e) {
            logger.error("Failed to load available modalities", e);
            // Fallback to common modality names
            modalityComboBox.getItems().addAll("ppm", "brightfield", "fluorescence");
        }
        modalityComboBox.setPromptText("Select modality...");

        // Pre-select from the central state so this dialog agrees with the
        // wizard / Camera tab / other open surfaces.
        ModalityState modalityState = ModalityState.getInstance();
        String fromState = modalityState.getModality();
        if (fromState != null
                && !fromState.isEmpty()
                && modalityComboBox.getItems().contains(fromState)) {
            modalityComboBox.setValue(fromState);
            logger.info("Background dialog: pre-selected modality '{}' from ModalityState", fromState);
        } else {
            logger.warn("Background dialog: could not pre-select modality '{}' (not in items list)", fromState);
        }
        // Push every change to the central state (drives hardware via the
        // actuator + fans out to other open dialogs). The existing
        // valueProperty listener further down handles local UI updates.
        modalityComboBox.valueProperty().addListener((obs, oldV, newV) -> {
            if (newV != null) modalityState.setModality(newV);
        });
        // External changes keep this combo in sync. The reverse listener is
        // installed in showDialogInternal() so it can be detached on dialog
        // close via dialog.setOnHidden -- this builder method has no access
        // to the Dialog handle.

        modalityComboBox.setMaxWidth(Double.MAX_VALUE);
        modalityComboBox.setMinWidth(0);
        modalityPane.add(modalityLabel, 0, 0);
        modalityPane.add(modalityComboBox, 1, 0);

        // Objective selection
        Label objectiveLabel = new Label("Objective:");
        objectiveLabel.setTooltip(new Tooltip("Select the objective for background collection"));
        objectiveComboBox = new ComboBox<>();
        objectiveComboBox.setPromptText("Select objective...");
        objectiveComboBox.setDisable(true); // Disabled until modality is selected

        objectiveComboBox.setMaxWidth(Double.MAX_VALUE);
        objectiveComboBox.setMinWidth(0);
        modalityPane.add(objectiveLabel, 0, 1);
        modalityPane.add(objectiveComboBox, 1, 1);

        // Detector selection -- background storage path + WB lookup are detector-specific.
        // Without this dropdown the dialog would silently pick whichever detector
        // iterator() returned first, masking JAI vs Teledyne mistakes on the PPM scope.
        Label detectorLabel = new Label("Detector:");
        detectorLabel.setTooltip(new Tooltip("Select the detector for background collection.\n"
                + "Backgrounds are stored under <output>/<detector>/<modality>/<objective>/<wbMode>/, "
                + "and per-angle WB calibration is detector-specific."));
        detectorComboBox = new ComboBox<>();
        detectorComboBox.setPromptText("Select detector...");
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
            Set<String> availableDetectors = configManager.getAvailableDetectors();
            detectorComboBox
                    .getItems()
                    .addAll(availableDetectors.stream().sorted().toList());
            String lastDetector = PersistentPreferences.getLastDetector();
            if (lastDetector != null && !lastDetector.isEmpty() && availableDetectors.contains(lastDetector)) {
                detectorComboBox.setValue(lastDetector);
            } else if (!availableDetectors.isEmpty()) {
                detectorComboBox.getSelectionModel().selectFirst();
            }
        } catch (Exception e) {
            logger.error("Failed to load available detectors for background dialog", e);
        }

        detectorComboBox.setMaxWidth(Double.MAX_VALUE);
        detectorComboBox.setMinWidth(0);
        modalityPane.add(detectorLabel, 0, 2);
        modalityPane.add(detectorComboBox, 1, 2);

        // Output path selection
        Label outputLabel = new Label("Background folder:");
        outputLabel.setTooltip(new Tooltip("The background base folder. Profiles live under <folder>/profiles/<id>/,"
                + " and this set is saved in the selected profile."));
        outputPathField = new TextField();
        outputPathField.setPromptText("Select the background folder...");
        outputPathField.setPrefWidth(300);

        Button browseButton = new Button("Browse...");
        browseButton.setOnAction(e -> browseForOutputFolder());

        HBox outputPane = new HBox(10, outputPathField, browseButton);
        outputPane.setAlignment(Pos.CENTER_LEFT);

        HBox.setHgrow(outputPathField, javafx.scene.layout.Priority.ALWAYS);
        outputPathField.setMinWidth(0);
        browseButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        // Label above the field, as for the profile list below: both hold long names, and the
        // whole card width goes to them.
        folderPane.getChildren().addAll(outputLabel, outputPane);

        // Set default output path
        setDefaultOutputPath();

        // Background profile: the sample setup this set is collected for. Bound to the
        // QuPath-wide active profile; the list is read from the folder above.
        backgroundProfileSelector =
                new BackgroundProfileSelector(() -> outputPathField.getText().trim(), () -> {
                    String mod = modalityComboBox.getValue();
                    String obj = objectiveComboBox.getValue();
                    if (mod != null && obj != null) {
                        updateExposureControlsWithBackground(mod, obj);
                    }
                });
        outputPathField.textProperty().addListener((obs, was, now) -> backgroundProfileSelector.refreshProfiles());

        // Acquisition profile selector. Profiles carry the lamp intensity that
        // the server applies during background collection; hidden when the
        // modality declares no profiles.
        Label profileLabel = new Label("Acquisition Profile:");
        profileLabel.setTooltip(new Tooltip("Acquisition profile whose illumination_intensity the server "
                + "applies while collecting backgrounds."));
        profileComboBox = new ComboBox<>();
        profileComboBox.setPromptText("Select profile...");
        noShrink(profileLabel);
        profileComboBox.setMinWidth(0);
        profileRow = new HBox(10, profileLabel, profileComboBox);
        profileRow.setAlignment(Pos.CENTER_LEFT);
        profileRow.setVisible(false);
        profileRow.setManaged(false);
        profileComboBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            selectProfileDetector(newVal);
            refreshLampLabel();
            // A channel-based profile drives a per-channel table in the exposure
            // pane, so refresh it when the profile changes.
            String mod = modalityComboBox.getValue();
            String obj = objectiveComboBox.getValue();
            if (mod != null && obj != null) {
                updateExposureControlsWithBackground(mod, obj);
            }
        });

        // Read-only lamp intensity (sourced from the profile). Visible only when
        // the modality declares an illumination block -- "there if it is there".
        Label lampLabel = new Label("Lamp Intensity:");
        lampLabel.setTooltip(
                new Tooltip("Illumination intensity applied during collection, sourced from the acquisition "
                        + "profile. Read-only here; edit it on the profile."));
        lampIntensityLabel = new Label("--");
        lampIntensityLabel.getStyleClass().add("q-wbg-strong");
        lampIntensityLabel.setWrapText(true);
        lampIntensityLabel.setMinWidth(0);
        lampIntensityLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        noShrink(lampLabel);
        lampRow = new HBox(10, lampLabel, lampIntensityLabel);
        lampRow.setAlignment(Pos.CENTER_LEFT);
        lampRow.setVisible(false);
        lampRow.setManaged(false);

        // WB mode dropdown - replaces checkbox with full mode selection
        Label wbModeLabel = new Label("White Balance Mode:");
        wbModeLabel.setTooltip(new Tooltip("White balance mode for background acquisition.\n"
                + "Backgrounds must be collected with the SAME mode used for acquisition."));
        wbModeComboBox = new ComboBox<>();
        wbModeComboBox.getItems().addAll("Off", "Camera AWB", "Simple (90deg)", "Per-angle (PPM)");
        String savedWBMode = PersistentPreferences.getLastWhiteBalanceMode();
        if (wbModeComboBox.getItems().contains(savedWBMode)) {
            wbModeComboBox.setValue(savedWBMode);
        } else {
            wbModeComboBox.setValue("Per-angle (PPM)");
        }
        WbMode.applyColorCellFactory(wbModeComboBox);
        wbModeComboBox.setTooltip(
                new Tooltip("White balance mode for background acquisition:\n" + "  Off - No white balance correction\n"
                        + "  Camera AWB - Set in MicroManager before acquisition; clear by restarting MM (wait 30s)\n"
                        + "  Simple (90deg) - Use 90deg R:G:B ratios, uniformly scaled per angle\n"
                        + "  Per-angle (PPM) - Independent calibration per angle (default)\n\n"
                        + "Backgrounds must be collected with the SAME mode used for acquisition."));

        noShrink(wbModeLabel);
        wbModeComboBox.setMinWidth(0);
        wbModeRow = new HBox(10, wbModeLabel, wbModeComboBox);
        wbModeRow.setAlignment(Pos.CENTER_LEFT);

        // Listener to reload exposure values when WB mode changes and persist selection
        wbModeComboBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                PersistentPreferences.setLastWhiteBalanceMode(newVal);
            }
            String modality = modalityComboBox.getValue();
            String objective = objectiveComboBox.getValue();
            if (modality != null && objective != null) {
                logger.info("WB mode changed to: {} - reloading exposure values", newVal);
                updateExposureControlsWithBackground(modality, objective);
            }
            updateExposurePaneVisibility();
        });

        // Target intensity field (for monochrome cameras only -- RGB cameras use WB calibration)
        Label targetLabel = new Label("Target Intensity:");
        targetLabel.setTooltip(new Tooltip("Target median pixel value for adaptive background exposure.\n"
                + "For 16-bit cameras: typical range 30000-55000.\n"
                + "For 8-bit cameras: typical range 150-240.\n"
                + "Set to 0 to use server default."));
        targetIntensityField = new TextField();
        targetIntensityField.setPrefWidth(100);
        targetIntensityField.setPromptText("e.g., 51200");
        noShrink(targetLabel);
        targetIntensityRow = new HBox(10, targetLabel, targetIntensityField);
        targetIntensityRow.setAlignment(Pos.CENTER_LEFT);
        // Pre-fill from detector config
        loadTargetIntensityFromConfig();
        // Initially hidden until we know the camera type
        updateTargetIntensityVisibility();
        // Hide WB mode selector and per-mode validity panel for monochrome cameras
        updateWbControlsVisibility();

        // Exposure controls (will be populated when modality AND objective are selected)
        exposureControlsPane = new VBox(10);

        // Background validation label
        backgroundValidationLabel = new Label();
        backgroundValidationLabel.setWrapText(true);
        backgroundValidationLabel.setVisible(false); // Hidden until needed
        backgroundValidationLabel.managedProperty().bind(backgroundValidationLabel.visibleProperty());
        backgroundValidationLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);

        // Per-WB-mode background validity panel
        wbValidityPanel = new VBox(2);
        wbValidityPanel.setPadding(new Insets(5, 0, 5, 0));

        // Wrap the exposure label + validation + controls so we can hide the
        // whole block when an RGB camera + WB-on owns exposures (calibrated
        // values come from imageprocessing YAML; showing them invites editing
        // and breaks WB / acquisition exposure parity).
        exposurePaneRoot = new VBox(8, backgroundValidationLabel, exposureControlsPane);

        // Three-mode exposure selector (built once; visibility refreshed on
        // modality / detector / WB-mode change).
        bgExposureModeBox = buildExposureModeBox();

        // Five short sections in one scroll, as cards: the form is filled top to bottom, rows come
        // and go with the modality and camera, and the messages in the last card must stay in view
        // with the rest (a section rail would hide them behind another section).
        Card hardwareCard = new Card("Hardware", "ion4-md-construct", modalityPane, profileRow, lampRow);
        backgroundProfileSelector.setLabelAbove(true);
        Card profileCard = new Card("Background Profile", "ion4-md-folder", folderPane, backgroundProfileSelector);
        Card wbCard = hideWhenEmpty(new Card(
                "White Balance and Exposure Mode",
                "ion4-md-options",
                wbModeRow,
                wbValidityPanel,
                targetIntensityRow,
                bgExposureModeBox));
        Card positionsCard = new Card("Positions", "ion4-md-grid", buildPositionsRow());
        Card exposureCard = hideWhenEmpty(new Card("Exposure Times (ms)", "ion4-md-timer", exposurePaneRoot));
        content.getChildren().addAll(instructionLabel, hardwareCard, profileCard, wbCard, positionsCard, exposureCard);

        // Initial visibility pass: depends on detector + WB mode, both of which
        // are now resolved.
        updateExposurePaneVisibility();
        updateProfileAndLampRow();
        updateExposureModeSelectorVisibility();
        applyExposureMode();

        return content;
    }

    /** A two-column form grid: labels at their full width, fields taking the rest. */
    private static GridPane formGrid() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        javafx.scene.layout.ColumnConstraints labels = new javafx.scene.layout.ColumnConstraints();
        labels.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        javafx.scene.layout.ColumnConstraints fields = new javafx.scene.layout.ColumnConstraints();
        fields.setHgrow(javafx.scene.layout.Priority.ALWAYS);
        fields.setMinWidth(0);
        grid.getColumnConstraints().addAll(labels, fields);
        return grid;
    }

    /** Labels that keep their full text when their row is short of room. */
    private static void noShrink(Label... labels) {
        for (Label l : labels) {
            l.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        }
    }

    /** Hides a card while every row in it is hidden (the rows come and go with the hardware). */
    private static Card hideWhenEmpty(Card card) {
        var rows = card.getContent().getChildren();
        javafx.beans.Observable[] deps =
                rows.stream().map(Node::managedProperty).toArray(javafx.beans.Observable[]::new);
        var any = javafx.beans.binding.Bindings.createBooleanBinding(
                () -> rows.stream().anyMatch(Node::isManaged), deps);
        card.visibleProperty().bind(any);
        card.managedProperty().bind(any);
        return card;
    }

    /**
     * Builds the "Positions" row: collect at this spot only, or at 5 or 9 positions around it
     * combined into one background in which dust and debris on the slide drop out. The choice
     * and spacing are remembered per modality.
     */
    private VBox buildPositionsRow() {
        positionsCombo = new ComboBox<>();
        positionsCombo.getItems().addAll(1, 5, 9);
        positionsCombo.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(Integer n) {
                if (n == null) {
                    return "";
                }
                return switch (n) {
                    case 1 -> "1 - this spot only";
                    case 5 -> "5 - this spot and its 4 neighbors";
                    case 9 -> "9 - a 3 x 3 grid around this spot";
                    default -> n + " positions";
                };
            }

            @Override
            public Integer fromString(String text) {
                return null;
            }
        });
        positionsCombo.setTooltip(new Tooltip("Collect the background at several nearby positions and keep each"
                + " pixel's median.\nDust, fibers and bubbles on the slide sit somewhere else in each image and"
                + " drop out;\ndust on the optics or the camera is in every image, and in every tile, so it"
                + " stays.\nPositions outside the stage limits are skipped; one that lands on tissue or the"
                + " label is dropped."));
        spacingField = new TextField();
        spacingField.setPrefWidth(80);
        spacingField.setPromptText("1 FOV");
        spacingField.setTooltip(new Tooltip(
                "Distance between neighboring positions in micrometers." + "\nLeave blank for one field of view."));
        positionsHint = new Label();
        positionsHint.setWrapText(true);
        positionsHint.getStyleClass().add("q-note");
        positionsHint.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        Label positionsLabel = new Label("Positions:");
        Label spacingLabel = new Label("Spacing:");
        Label umLabel = new Label("um");
        noShrink(positionsLabel, spacingLabel, umLabel);
        positionsCombo.setMinWidth(0);
        spacingField.setMinWidth(60);
        javafx.scene.layout.FlowPane row = new javafx.scene.layout.FlowPane(
                10, 6, positionsLabel, positionsCombo, new HBox(10, spacingLabel, spacingField, umLabel));
        ((HBox) row.getChildren().get(2)).setAlignment(Pos.CENTER_LEFT);
        row.setAlignment(Pos.CENTER_LEFT);

        loadPositionsForModality(modalityComboBox.getValue());
        modalityComboBox.valueProperty().addListener((obs, o, n) -> loadPositionsForModality(n));
        positionsCombo.valueProperty().addListener((obs, o, n) -> {
            savePositionsForModality();
            updatePositionsHint();
        });
        spacingField.textProperty().addListener((obs, o, n) -> {
            savePositionsForModality();
            updatePositionsHint();
        });
        updatePositionsHint();
        return new VBox(4, row, positionsHint);
    }

    private static javafx.beans.property.IntegerProperty positionsPref(String modality) {
        return qupath.lib.gui.prefs.PathPrefs.createPersistentPreference("qpsc.backgroundPositions." + modality, 1);
    }

    private static javafx.beans.property.StringProperty spacingPref(String modality) {
        return qupath.lib.gui.prefs.PathPrefs.createPersistentPreference("qpsc.backgroundSpacingUm." + modality, "");
    }

    private boolean loadingPositions;

    private void loadPositionsForModality(String modality) {
        if (positionsCombo == null || modality == null) {
            return;
        }
        loadingPositions = true;
        try {
            int n = positionsPref(modality).get();
            positionsCombo.setValue(positionsCombo.getItems().contains(n) ? n : 1);
            spacingField.setText(spacingPref(modality).get());
        } finally {
            loadingPositions = false;
        }
        updatePositionsHint();
    }

    private void savePositionsForModality() {
        String modality = modalityComboBox.getValue();
        if (loadingPositions || modality == null || positionsCombo.getValue() == null) {
            return;
        }
        positionsPref(modality).set(positionsCombo.getValue());
        spacingPref(modality).set(spacingField.getText().trim());
    }

    private void updatePositionsHint() {
        if (positionsHint == null || positionsCombo.getValue() == null) {
            return;
        }
        int n = positionsCombo.getValue();
        if (n <= 1) {
            positionsHint.setText("One background at the current stage position.");
            return;
        }
        Double spacing = parsedSpacing();
        String reach = spacing == null ? "one field of view" : String.format(java.util.Locale.ROOT, "%.0f um", spacing);
        if (spacing != null && spacing <= 0) {
            positionsHint.setText(
                    "Spacing must be a positive number of micrometers, or blank for one field" + " of view.");
            return;
        }
        positionsHint.setText("Each pixel keeps the median of the " + n + " backgrounds, so dust on the slide drops"
                + " out. Takes about " + n + " times as long as one position. The glass within " + reach
                + (n == 9 ? " (and diagonally)" : "") + " of this spot in X and Y must be clear of tissue"
                + " and label; the stage returns here at the end.");
    }

    /** The spacing typed, or null when blank (one field of view); non-numbers read as 0. */
    private Double parsedSpacing() {
        String t = spacingField == null ? "" : spacingField.getText().trim();
        if (t.isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    /** Where to collect, from the Positions row. */
    private qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.BackgroundPositions selectedPositions() {
        int n = positionsCombo == null || positionsCombo.getValue() == null ? 1 : positionsCombo.getValue();
        if (n <= 1) {
            return qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.BackgroundPositions.ONE;
        }
        Double spacing = parsedSpacing();
        return new qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.BackgroundPositions(
                n, spacing == null ? 0 : spacing);
    }

    /**
     * Builds the exposure-mode selector. Three radios with a small explanatory
     * advisory label. Hidden by default; {@link #updateExposureModeSelectorVisibility()}
     * decides when it appears.
     */
    private VBox buildExposureModeBox() {
        bgExposureModeAdvisory = new Label();
        bgExposureModeAdvisory.setWrapText(true);
        bgExposureModeAdvisory.getStyleClass().add("q-note");
        bgExposureModeAdvisory.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);

        bgExposureModeGroup = new ToggleGroup();
        modeProfileRadio = new RadioButton("Use profile exposure");
        modeProfileRadio.setToggleGroup(bgExposureModeGroup);
        modeProfileRadio.setUserData(PersistentPreferences.BG_EXPOSURE_MODE_PROFILE);
        modeProfileRadio.setTooltip(new Tooltip("Profile drives lamp intensity and exposure. "
                + "No adaptive adjustment; the starting-exposure field is ignored."));

        modeTargetRadio = new RadioButton("Target intensity (adaptive)");
        modeTargetRadio.setToggleGroup(bgExposureModeGroup);
        modeTargetRadio.setUserData(PersistentPreferences.BG_EXPOSURE_MODE_TARGET);
        modeTargetRadio.setTooltip(new Tooltip("Adaptive exposure. The server iterates from the starting "
                + "exposure until the median pixel reaches the target intensity. "
                + "No profile is bound to this background; set hardware via the "
                + "Live Viewer Camera tab before collecting."));

        modeOverrideRadio = new RadioButton("Override profile with target");
        modeOverrideRadio.setToggleGroup(bgExposureModeGroup);
        modeOverrideRadio.setUserData(PersistentPreferences.BG_EXPOSURE_MODE_OVERRIDE);
        modeOverrideRadio.setTooltip(new Tooltip("Profile binding (lamp + record) plus adaptive target. "
                + "The resulting exposure overwrites the profile's nominal value "
                + "for this background; you will be asked to confirm at Start."));

        Label header = new Label("Exposure mode:");
        header.getStyleClass().add("q-wbg-strong");

        VBox box = new VBox(4, header, modeProfileRadio, modeTargetRadio, modeOverrideRadio, bgExposureModeAdvisory);
        box.setPadding(new Insets(4, 0, 4, 0));
        box.setVisible(false);
        box.setManaged(false);

        // Persist on change; re-apply field-enable state on change.
        bgExposureModeGroup.selectedToggleProperty().addListener((obs, oldT, newT) -> {
            if (restoringModeSelection) {
                return;
            }
            String family = currentExposureFamily();
            if (family != null && newT != null) {
                PersistentPreferences.setBgExposureMode(family, (String) newT.getUserData());
            }
            applyExposureMode();
        });
        return box;
    }

    /**
     * Returns the modality family this dialog should track for the exposure-mode
     * pref: "brightfield" for BF, "ppm" for PPM, or null when the selector does
     * not apply (FL profile-driven, RGB cameras, unknown modalities).
     */
    private String currentExposureFamily() {
        String modality = modalityComboBox != null ? modalityComboBox.getValue() : null;
        if (modality == null) {
            return null;
        }
        if (isRgbCamera()) {
            return null;
        }
        if ("ppm".equalsIgnoreCase(modality)) {
            return PersistentPreferences.BG_EXPOSURE_FAMILY_PPM;
        }
        if ("brightfield".equalsIgnoreCase(modality)) {
            return PersistentPreferences.BG_EXPOSURE_FAMILY_BRIGHTFIELD;
        }
        return null;
    }

    /**
     * Returns the currently selected exposure mode, or
     * {@link PersistentPreferences#BG_EXPOSURE_MODE_PROFILE} if no radio is
     * selected (cold start).
     */
    private String currentExposureMode() {
        if (bgExposureModeGroup == null) {
            return PersistentPreferences.BG_EXPOSURE_MODE_PROFILE;
        }
        Toggle selected = bgExposureModeGroup.getSelectedToggle();
        if (selected == null) {
            return PersistentPreferences.BG_EXPOSURE_MODE_PROFILE;
        }
        return (String) selected.getUserData();
    }

    /**
     * Show the exposure-mode selector when:
     *   - the modality is BF or PPM, AND
     *   - the camera is monochrome (RGB paths are driven by WB / no target), AND
     *   - the modality declares acquisition profiles (so "profile" is a thing).
     * Otherwise hide it -- the existing modality-specific behavior takes over.
     * Also restores the saved per-family radio selection.
     */
    private void updateExposureModeSelectorVisibility() {
        if (bgExposureModeBox == null) {
            return;
        }
        String family = currentExposureFamily();
        boolean hasProfiles = profileRow != null && profileRow.isVisible();
        boolean show = family != null && hasProfiles;
        bgExposureModeBox.setVisible(show);
        bgExposureModeBox.setManaged(show);
        if (!show) {
            return;
        }
        // Restore saved selection without firing apply (we'll call it once below).
        String savedMode = PersistentPreferences.getBgExposureMode(family);
        restoringModeSelection = true;
        try {
            if (PersistentPreferences.BG_EXPOSURE_MODE_TARGET.equals(savedMode)) {
                modeTargetRadio.setSelected(true);
            } else if (PersistentPreferences.BG_EXPOSURE_MODE_OVERRIDE.equals(savedMode)) {
                modeOverrideRadio.setSelected(true);
            } else {
                modeProfileRadio.setSelected(true);
            }
        } finally {
            restoringModeSelection = false;
        }
        bgExposureModeAdvisory.setText("Profile: lamp + exposure from the selected profile, no adaptation. "
                + "Target: starting exposure + target drive adaptive exposure (no profile binding; "
                + "set hardware via the Live Viewer Camera tab first). "
                + "Override: profile is recorded, but the adaptive target overrides its exposure.");
        applyExposureMode();
    }

    /**
     * Enable/disable the profile, starting-exposure, and target-intensity fields
     * according to the selected mode. The selector itself controls only the
     * field-enable state; the underlying socket payload is built in
     * {@link #createResult()} based on the mode.
     */
    private void applyExposureMode() {
        if (bgExposureModeBox == null || !bgExposureModeBox.isVisible()) {
            // Selector hidden -- leave everything in its default enabled state.
            setExposureFieldsEnabled(true);
            setTargetIntensityEnabled(true);
            setProfileComboEnabled(true);
            return;
        }
        String mode = currentExposureMode();
        switch (mode) {
            case PersistentPreferences.BG_EXPOSURE_MODE_TARGET -> {
                setProfileComboEnabled(false);
                setExposureFieldsEnabled(true);
                setTargetIntensityEnabled(true);
            }
            case PersistentPreferences.BG_EXPOSURE_MODE_OVERRIDE -> {
                setProfileComboEnabled(true);
                setExposureFieldsEnabled(true);
                setTargetIntensityEnabled(true);
            }
            case PersistentPreferences.BG_EXPOSURE_MODE_PROFILE -> {
                setProfileComboEnabled(true);
                setExposureFieldsEnabled(false);
                setTargetIntensityEnabled(false);
            }
            default -> {
                setProfileComboEnabled(true);
                setExposureFieldsEnabled(true);
                setTargetIntensityEnabled(true);
            }
        }
    }

    private void setProfileComboEnabled(boolean enabled) {
        if (profileComboBox != null) {
            profileComboBox.setDisable(!enabled);
        }
    }

    private void setExposureFieldsEnabled(boolean enabled) {
        for (TextField f : exposureFields) {
            f.setDisable(!enabled);
        }
        for (TextField f : angleFields) {
            f.setDisable(!enabled);
        }
    }

    private void setTargetIntensityEnabled(boolean enabled) {
        if (targetIntensityField != null) {
            targetIntensityField.setDisable(!enabled);
        }
    }

    /**
     * Confirmation dialog for Mode C (Override). Returns true if the user
     * chose to proceed.
     */
    private boolean confirmOverrideMode(String profileKey, double targetIntensity) {
        Double nominal = null;
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
            Map<String, Object> exps = mgr.getModalityExposures(
                    modalityComboBox.getValue(),
                    objectiveComboBox.getValue(),
                    detectorComboBox != null ? detectorComboBox.getValue() : null);
            if (exps != null) {
                Object single = exps.get("single");
                if (single instanceof Number n) {
                    nominal = n.doubleValue();
                }
            }
        } catch (Exception e) {
            logger.debug("Could not look up profile nominal exposure: {}", e.getMessage());
        }
        String nominalText = nominal != null ? String.format("%.1f ms", nominal) : "the profile's value";
        Alert alert = new Alert(
                Alert.AlertType.CONFIRMATION,
                String.format(
                        "Profile \"%s\" declares %s exposure; adaptive target %.0f "
                                + "will overwrite that for this background. The saved "
                                + "background will be tagged to the profile but its "
                                + "exposure will not match the profile's nominal value.%n%n"
                                + "Continue?",
                        profileKey, nominalText, targetIntensity),
                ButtonType.OK,
                ButtonType.CANCEL);
        alert.setTitle("Override profile exposure");
        alert.setHeaderText("Override profile exposure with adaptive target");
        DialogOwner.own(alert);
        Optional<ButtonType> r = alert.showAndWait();
        return r.isPresent() && r.get() == ButtonType.OK;
    }

    /**
     * Hide the exposure pane when the camera is RGB AND WB mode is Simple or Per-angle:
     * those exposures live in the WB calibration and editing them here would split
     * background-tile exposures from acquisition exposures. Show it for Off / Camera AWB
     * (user controls) and for monochrome cameras (Target Intensity drives single exposure).
     */
    private void updateExposurePaneVisibility() {
        if (exposurePaneRoot == null) return;
        boolean wbOwnsExposures = isRgbCamera()
                && (WbMode.fromDisplayName(wbModeComboBox.getValue()) == WbMode.SIMPLE
                        || WbMode.fromDisplayName(wbModeComboBox.getValue()) == WbMode.PER_ANGLE);
        boolean show = !wbOwnsExposures;
        exposurePaneRoot.setVisible(show);
        exposurePaneRoot.setManaged(show);
    }

    /**
     * Clear exposure controls when no valid modality/objective combination is selected
     */
    private void clearExposureControls() {
        logger.debug("Clearing exposure controls");
        exposureControlsPane.getChildren().clear();
        exposureFields.clear();
        angleFields.clear(); // Clear angle fields as well
        currentAngleExposures.clear();
        existingBackgroundSettings = null;
        backgroundValidationLabel.setVisible(false);
    }

    /**
     * Update exposure controls with background validation for the given modality and objective
     */
    private void updateExposureControlsWithBackground(String modality, String objective) {
        logger.info(
                "Updating exposure controls with background validation for modality: {}, objective: {}",
                modality,
                objective);

        clearExposureControls();

        // Channel-based profiles (fluorescence): show a read-only per-channel
        // summary instead of angle/exposure controls. The collection iterates
        // the profile channels, not these fields.
        String selectedProfile = profileComboBox != null ? profileComboBox.getValue() : null;
        if (selectedProfile != null && renderChannelTableIfChannelProfile(selectedProfile)) {
            return;
        }

        // Get modality handler
        ModalityHandler handler = ModalityRegistry.getHandler(modality);
        if (handler == null) {
            logger.warn("No handler found for modality: {}", modality);
            return;
        }

        // Try to find existing background settings
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
            // Reload config to pick up any changes from white balance calibration
            configManager.reload(configPath);
            logger.debug("Reloaded config manager to pick up latest calibration values");
            String baseBackgroundFolder = backgroundProfileSelector.selectedFolder();

            if (baseBackgroundFolder != null) {
                // Detector comes from the user's dropdown selection so the
                // dialog targets the correct detector profile.
                String detector = detectorComboBox != null ? detectorComboBox.getValue() : null;
                if (detector != null && !detector.isEmpty()) {
                    // Look up backgrounds for the currently selected WB mode
                    String selectedWbMode =
                            WbMode.fromDisplayName(wbModeComboBox.getValue()).getProtocolName();
                    existingBackgroundSettings = BackgroundSettingsReader.findBackgroundSettings(
                            baseBackgroundFolder, modality, objective, detector, selectedWbMode);

                    if (existingBackgroundSettings != null) {
                        logger.info(
                                "Found existing background settings for wbMode '{}': {}",
                                selectedWbMode,
                                existingBackgroundSettings);
                    } else {
                        logger.debug(
                                "No existing background settings found for {}/{}/{} (wbMode={})",
                                modality,
                                objective,
                                detector,
                                selectedWbMode);
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Error searching for background settings", e);
        }

        // Update per-WB-mode validity panel
        updateWbValidityPanel(modality, objective);

        // Get default angles and exposures
        logger.debug("Requesting rotation angles for modality: {}", modality);

        // Detector for hardware-specific defaults: take the user's selection.
        final String finalDetector = detectorComboBox != null ? detectorComboBox.getValue() : null;
        // Capture existingBackgroundSettings in final variable for use in callback
        final BackgroundSettingsReader.BackgroundSettings capturedSettings = existingBackgroundSettings;
        logger.info(
                "DEBUG: Before async call - existingBackgroundSettings = {}",
                capturedSettings != null ? "FOUND" : "NULL");

        getBackgroundCollectionDefaults(modality, objective, finalDetector)
                .thenAccept(defaultExposures -> {
                    Platform.runLater(() -> {
                        boolean perAngleWbEnabled =
                                WbMode.fromDisplayName(wbModeComboBox.getValue()) == WbMode.PER_ANGLE;
                        logger.info(
                                "DEBUG: Inside callback - capturedSettings = {}, perAngleWB = {}",
                                capturedSettings != null ? "FOUND" : "NULL",
                                perAngleWbEnabled);
                        logger.debug("Creating exposure controls for {} angles", defaultExposures.size());

                        // Always prefer calibrated/config exposures over stale background_settings.yml.
                        // After WB calibration, the config YAML has the latest per-channel exposures;
                        // old background_settings.yml values would be stale and cause exposure mismatches
                        // during acquisition validation.
                        List<AngleExposure> exposuresToUse = defaultExposures;
                        if (perAngleWbEnabled) {
                            logger.info(
                                    "Per-angle WB enabled - using calibrated exposures from imageprocessing config");
                            showBackgroundValidationMessage(
                                    "Per-angle white balance: Using calibrated exposure values from config.",
                                    "q-wbg-info-text");
                        } else if (capturedSettings != null) {
                            // Existing backgrounds found but we still use config/calibrated values
                            // so that new collection uses latest WB calibration exposures
                            logger.info(
                                    "Existing backgrounds found at {} but using latest config/calibrated exposures",
                                    capturedSettings.settingsFilePath);
                            showBackgroundValidationMessage(
                                    "Using calibrated exposure values from config. "
                                            + "Previous background images exist and will be overwritten.",
                                    "q-wbg-info-text");
                        } else {
                            logger.info("No existing background settings - using defaults from config/preferences");
                            showBackgroundValidationMessage(
                                    "No existing background images. Ready for new collection.", "q-wbg-ok-text");
                        }

                        // Clear and update current values
                        currentAngleExposures.clear();
                        currentAngleExposures.addAll(exposuresToUse);

                        // Non-rotation modalities (brightfield, fluorescence):
                        // Show a simple exposure field with no angle controls.
                        // The server collects a single background at current position.
                        if (exposuresToUse.isEmpty()) {
                            double defaultExp = 50.0; // Starting point for adaptive exposure
                            try {
                                String cfgPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                                var cfgMgr = MicroscopeConfigManager.getInstance(cfgPath);
                                var exps = cfgMgr.getModalityExposures(modality, objective, finalDetector);
                                if (exps != null) {
                                    Object single = exps.get("single");
                                    if (single instanceof Number n) defaultExp = n.doubleValue();
                                }
                            } catch (Exception ex) {
                                logger.debug("Could not load default exposure from config: {}", ex.getMessage());
                            }

                            Label expLabel = new Label("Starting Exposure (ms):");
                            TextField expField = new TextField(String.format(Locale.ROOT, "%.1f", defaultExp));
                            expField.setPrefWidth(100);
                            exposureFields.add(expField);
                            HBox expRow = new HBox(10, expLabel, expField, new Label("ms"));
                            expRow.setAlignment(Pos.CENTER_LEFT);

                            Label note = new Label("Adaptive exposure will converge to the target intensity.");
                            note.getStyleClass().add("q-note");
                            note.setWrapText(true);

                            exposureControlsPane.getChildren().addAll(expRow, note);
                            logger.debug("Single-exposure control added for non-rotation modality");
                            // Re-apply enable state from the exposure-mode selector.
                            applyExposureMode();
                            return;
                        }

                        // Create exposure controls with angle editing for multi-angle modalities
                        boolean isMultiAngle = exposuresToUse.size() > 1;
                        GridPane exposureGrid = new GridPane();
                        exposureGrid.setHgap(10);
                        exposureGrid.setVgap(5);

                        // Add headers for multi-angle modalities
                        if (isMultiAngle) {
                            Label angleHeader = new Label("Angle (deg):");
                            angleHeader.getStyleClass().add("q-wbg-strong");
                            Label exposureHeader = new Label("Exposure:");
                            exposureHeader.getStyleClass().add("q-wbg-strong");

                            exposureGrid.add(angleHeader, 0, 0);
                            exposureGrid.add(exposureHeader, 1, 0);
                            exposureGrid.add(new Label(""), 2, 0); // placeholder for "ms" column
                            exposureGrid.add(new Label("Type:"), 3, 0);
                        }

                        for (int i = 0; i < exposuresToUse.size(); i++) {
                            AngleExposure ae = exposuresToUse.get(i);
                            final int index = i;
                            int gridRow = isMultiAngle ? i + 1 : i; // Offset for header row

                            if (isMultiAngle) {
                                Label angleTypeLabel = new Label(getAngleTypeName(ae.ticks()));
                                angleTypeLabel.getStyleClass().add("q-wbg-na-text");

                                if (perAngleWbEnabled) {
                                    // WB-calibrated: read-only labels -- editing would create
                                    // a mismatch between background and acquisition exposures
                                    Label angleLabel = new Label(String.format("%.1f", ae.ticks()));
                                    angleLabel.setPrefWidth(80);
                                    Label exposureLabel = new Label(String.format("%.2f", ae.exposureMs()));
                                    exposureLabel.setPrefWidth(100);

                                    exposureGrid.add(angleLabel, 0, gridRow);
                                    exposureGrid.add(exposureLabel, 1, gridRow);
                                    exposureGrid.add(new Label("ms"), 2, gridRow);
                                    exposureGrid.add(angleTypeLabel, 3, gridRow);
                                } else {
                                    // Camera AWB or Off: editable -- user controls these
                                    TextField angleField =
                                            new TextField(String.format(Locale.ROOT, "%.1f", ae.ticks()));
                                    angleField.setPrefWidth(80);
                                    TextField exposureField = new TextField(String.valueOf(ae.exposureMs()));
                                    exposureField.setPrefWidth(100);

                                    angleField.textProperty().addListener((obs, oldVal, newVal) -> {
                                        try {
                                            double newAngle = Double.parseDouble(newVal);
                                            if (index < currentAngleExposures.size()) {
                                                AngleExposure oldAe = currentAngleExposures.get(index);
                                                currentAngleExposures.set(
                                                        index, new AngleExposure(newAngle, oldAe.exposureMs()));
                                                Platform.runLater(
                                                        () -> angleTypeLabel.setText(getAngleTypeName(newAngle)));
                                            }
                                        } catch (IllegalArgumentException e) {
                                            // Invalid input, ignore during typing
                                        }
                                    });

                                    exposureField.textProperty().addListener((obs, oldVal, newVal) -> {
                                        try {
                                            double newExposure = Double.parseDouble(newVal);
                                            if (index < currentAngleExposures.size()) {
                                                AngleExposure oldAe = currentAngleExposures.get(index);
                                                currentAngleExposures.set(
                                                        index, new AngleExposure(oldAe.ticks(), newExposure));
                                            }
                                        } catch (IllegalArgumentException e) {
                                            // Invalid input, ignore during typing
                                        }
                                    });

                                    exposureGrid.add(angleField, 0, gridRow);
                                    exposureGrid.add(exposureField, 1, gridRow);
                                    exposureGrid.add(new Label("ms"), 2, gridRow);
                                    exposureGrid.add(angleTypeLabel, 3, gridRow);

                                    exposureFields.add(exposureField);
                                    angleFields.add(angleField);
                                }

                            } else {
                                // Single-angle: Fixed angle label + exposure field
                                Label angleLabel = new Label(String.format("%.1f deg:", ae.ticks()));
                                TextField exposureField = new TextField(String.valueOf(ae.exposureMs()));
                                exposureField.setPrefWidth(100);

                                exposureField.textProperty().addListener((obs, oldVal, newVal) -> {
                                    try {
                                        double newExposure = Double.parseDouble(newVal);
                                        if (index < currentAngleExposures.size()) {
                                            AngleExposure oldAe = currentAngleExposures.get(index);
                                            currentAngleExposures.set(
                                                    index, new AngleExposure(oldAe.ticks(), newExposure));
                                        }
                                    } catch (IllegalArgumentException e) {
                                        // Invalid input, ignore during typing
                                    }
                                });

                                exposureGrid.add(angleLabel, 0, gridRow);
                                exposureGrid.add(exposureField, 1, gridRow);
                                exposureGrid.add(new Label("ms"), 2, gridRow);

                                exposureFields.add(exposureField);
                            }
                        }

                        // Add the grid to the exposure controls pane
                        exposureControlsPane.getChildren().add(exposureGrid);
                        logger.debug("Exposure controls added to dialog");
                        // Rebuilt fields default to enabled; the mode selector may
                        // require them disabled (Mode B / profile-only). Re-apply.
                        applyExposureMode();
                    });
                })
                .exceptionally(ex -> {
                    logger.error("Failed to get rotation angles for modality: {}", modality, ex);
                    Platform.runLater(() -> {
                        Label errorLabel = new Label("Failed to load exposure settings for " + modality);
                        errorLabel.getStyleClass().add("q-wbg-err-text");
                        exposureControlsPane.getChildren().add(errorLabel);
                    });
                    return null;
                });
    }

    /**
     * Note: validateCurrentSettings() method removed as background collection shouldn't
     * validate against existing backgrounds since the purpose is to create new ones.
     */

    /**
     * If the given profile is channel-based (fluorescence), render a read-only
     * per-channel summary table into the exposure pane and return true. Channels
     * failing the unused-channel rule are shown grayed as "Skipped (unused)".
     * Returns false for angle-based profiles so the caller renders normally.
     */
    private boolean renderChannelTableIfChannelProfile(String profileKey) {
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
            List<qupath.ext.qpsc.model.Channel> channels = mgr.getChannelsForProfile(profileKey);
            if (channels.isEmpty()) {
                return false;
            }
            if (selectedModalityReconstructsFromBackground()) {
                renderLcPolScopeStateTable(mgr, channels);
                return true;
            }
            GridPane grid = new GridPane();
            grid.setHgap(12);
            grid.setVgap(4);
            String[] headers = {"Channel", "Exposure (ms)", "Intensity", "Status"};
            for (int c = 0; c < headers.length; c++) {
                Label h = new Label(headers[c]);
                h.getStyleClass().add("q-wbg-strong");
                grid.add(h, c, 0);
            }
            int row = 1;
            for (qupath.ext.qpsc.model.Channel ch : channels) {
                boolean inUse = ch.isInUse();
                double intensity = ch.currentIntensityValue();
                grid.add(new Label(ch.displayName()), 0, row);
                grid.add(new Label(String.format("%.1f", ch.defaultExposureMs())), 1, row);
                grid.add(new Label(Double.isNaN(intensity) ? "--" : String.format("%.0f", intensity)), 2, row);
                Label status = new Label(inUse ? "In use" : "Skipped (unused)");
                status.getStyleClass().add(inUse ? "q-wbg-ok-text" : "q-wbg-na-text");
                grid.add(status, 3, row);
                row++;
            }
            exposureControlsPane.getChildren().add(grid);
            showBackgroundValidationMessage(
                    "Fluorescence profile: one background will be collected per in-use channel.", "q-wbg-info-text");
            return true;
        } catch (Exception e) {
            logger.debug("Could not render channel table: {}", e.getMessage());
            return false;
        }
    }

    /**
     * LC-PolScope: the five states, all at the one acquisition exposure, with no intensity or
     * in-use columns (every state is always collected, under one lamp setting). The background is
     * compared with the acquisition by the server through {@code background_provenance.json}, so
     * the note says what makes it go stale.
     */
    private void renderLcPolScopeStateTable(MicroscopeConfigManager mgr, List<qupath.ext.qpsc.model.Channel> channels) {
        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(4);
        Label h0 = new Label("State");
        Label h1 = new Label("Exposure (ms)");
        h0.getStyleClass().add("q-wbg-strong");
        h1.getStyleClass().add("q-wbg-strong");
        grid.add(h0, 0, 0);
        grid.add(h1, 1, 0);
        int row = 1;
        java.util.Set<String> exposures = new java.util.LinkedHashSet<>();
        for (qupath.ext.qpsc.model.Channel ch : channels) {
            String exp = String.format("%.1f", ch.defaultExposureMs());
            exposures.add(exp);
            grid.add(new Label(ch.displayName()), 0, row);
            grid.add(new Label(exp), 1, row);
            row++;
        }
        exposureControlsPane.getChildren().add(grid);
        Object frames = null;
        Map<String, Object> recon = mgr.getSection("modalities", modalityComboBox.getValue(), "reconstruction");
        if (recon != null) {
            frames = recon.get("background_frames");
        }
        String frameText = frames instanceof Number n ? String.valueOf(n.intValue()) : "10";
        if (exposures.size() > 1) {
            showBackgroundValidationMessage(
                    "The states have different exposures (" + String.join(", ", exposures) + " ms). LC-PolScope "
                            + "needs one exposure for all states; set it with Apply after calibrating, or in the "
                            + "Live Viewer Camera tab, before collecting. The server will refuse this.",
                    "q-wbg-err-text");
            return;
        }
        showBackgroundValidationMessage(
                "LC-PolScope: all five states at " + exposures.iterator().next() + " ms (the acquisition exposure), "
                        + frameText + " frames averaged per state. Use a clear, specimen-free area, defocused "
                        + "as needed. Collect again after every calibration or exposure change.",
                "q-wbg-info-text");
    }

    /**
     * Shows the background validation message, bold, in one state's color.
     *
     * @param styleClass q-wbg-info-text, q-wbg-ok-text or q-wbg-err-text (qpsc.css)
     */
    private void showBackgroundValidationMessage(String message, String styleClass) {
        backgroundValidationLabel.setText(message);
        showRunState(backgroundValidationLabel, styleClass);
        backgroundValidationLabel.setVisible(true);
    }

    /**
     * Update the per-WB-mode background validity panel.
     * Shows which WB modes have valid backgrounds and which need attention.
     */
    private void updateWbValidityPanel(String modality, String objective) {
        wbValidityPanel.getChildren().clear();

        if (modality == null || objective == null) {
            return;
        }

        // Skip entirely for monochrome cameras -- WB modes don't apply.
        if (!isRgbCamera()) {
            wbValidityPanel.setVisible(false);
            wbValidityPanel.setManaged(false);
            return;
        }

        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
            // Reload to pick up wb_last_modified changes from recent WB calibration
            configManager.reload(configPath);
            String baseBackgroundFolder = backgroundProfileSelector.selectedFolder();

            if (baseBackgroundFolder == null) {
                return;
            }

            String detector = detectorComboBox != null ? detectorComboBox.getValue() : null;
            if (detector == null || detector.isEmpty()) {
                return;
            }

            List<BackgroundValidityChecker.WbModeValidity> validities = BackgroundValidityChecker.checkAllModes(
                    baseBackgroundFolder, modality, objective, detector, configManager);

            Label header = new Label("Background Status Per WB Mode:");
            header.getStyleClass().addAll("q-wbg-strong", "q-wbg-status");
            wbValidityPanel.getChildren().add(header);

            for (var validity : validities) {
                boolean ok =
                        switch (validity.status()) {
                            case NOT_NEEDED, VALID -> true;
                            default -> false;
                        };
                // The icon's shape says it as well as its color: check mark or warning sign
                FontIcon icon = new FontIcon(ok ? "ion4-md-checkmark-circle" : "ion4-md-alert");
                icon.getStyleClass().addAll("q-icon-sm", ok ? "q-ok-icon" : "q-warn-icon");
                Label modeLabel = new Label(validity.mode().getDisplayName());
                modeLabel.getStyleClass().addAll("q-wbg-status", "q-wbg-strong");
                modeLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
                Label msgLabel = new Label("-- " + validity.message());
                msgLabel.getStyleClass().addAll("q-wbg-status", ok ? "q-wbg-ok-text" : "q-wbg-warn-text");
                msgLabel.setWrapText(true);
                msgLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
                HBox lineBox = new HBox(6, icon, modeLabel, msgLabel);
                lineBox.setAlignment(Pos.CENTER_LEFT);
                lineBox.setPadding(new Insets(0, 0, 0, 8));
                wbValidityPanel.getChildren().add(lineBox);
            }
        } catch (Exception e) {
            logger.warn("Failed to check WB mode validity: {}", e.getMessage());
        }
    }

    private void updateObjectiveSelection(String modality) {
        logger.info("Updating objective selection for modality: {}", modality);

        objectiveComboBox.getItems().clear();

        try {
            String configPath = qupath.ext.qpsc.preferences.QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
            Set<String> availableObjectives = configManager.getAvailableObjectives();

            if (!availableObjectives.isEmpty()) {
                objectiveComboBox.getItems().addAll(availableObjectives);
                objectiveComboBox.setDisable(false);
                // Prefer the objective actually mounted right now (matched against the live
                // MicroManager pixel size) over the wizard's last-selected pref. The pref
                // goes stale whenever the user swaps objectives without going through the
                // Acquisition Wizard, and a stale pref saves calibrations into the wrong YAML slot.
                Optional<MicroscopeConfigManager.HardwareSelection> liveMatch = MountedHardware.detect();
                String defaultObjective = liveMatch
                        .map(MicroscopeConfigManager.HardwareSelection::objectiveId)
                        .filter(availableObjectives::contains)
                        .orElse(null);
                String lastObjective =
                        qupath.ext.qpsc.state.ObjectiveState.getInstance().getObjective();
                if (defaultObjective == null
                        && lastObjective != null
                        && !lastObjective.isEmpty()
                        && availableObjectives.contains(lastObjective)) {
                    defaultObjective = lastObjective;
                }
                logger.info(
                        "Background dialog objectives: available={}, liveMatch='{}', "
                                + "lastObjective='{}', selected='{}'",
                        availableObjectives,
                        liveMatch
                                .map(MicroscopeConfigManager.HardwareSelection::objectiveId)
                                .orElse(null),
                        lastObjective,
                        defaultObjective);
                if (defaultObjective != null) {
                    objectiveComboBox.setValue(defaultObjective);
                }
                logger.info("Loaded {} objectives for modality {}", availableObjectives.size(), modality);
            } else {
                logger.warn("No objectives found for modality: {}", modality);
                objectiveComboBox.setDisable(true);
            }
        } catch (Exception e) {
            logger.error("Failed to load objectives for modality: {}", modality, e);
            objectiveComboBox.setDisable(true);
        }
    }

    private void browseForOutputFolder() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Select Background Images Output Folder");

        // Set initial directory to current value if valid
        String currentPath = outputPathField.getText().trim();
        if (!currentPath.isEmpty()) {
            File currentDir = new File(currentPath);
            if (currentDir.exists()) {
                chooser.setInitialDirectory(currentDir);
            }
        }

        Stage stage = (Stage) outputPathField.getScene().getWindow();
        File selectedDir = chooser.showDialog(stage);

        if (selectedDir != null) {
            outputPathField.setText(selectedDir.getAbsolutePath());
        }
    }

    private void setDefaultOutputPath() {
        // The configured background base folder wins: profiles live under it, and the
        // acquisition side reads from it. The last-used path is only for a scope that has
        // not recorded a base folder yet.
        try {
            String configPath = qupath.ext.qpsc.preferences.QPPreferenceDialog.getMicroscopeConfigFileProperty();
            var configManager = MicroscopeConfigManager.getInstance(configPath);
            String bgFolder = configManager.getBackgroundBaseFolder();
            if (bgFolder != null) {
                outputPathField.setText(bgFolder);
                return;
            }
        } catch (Exception e) {
            logger.warn("Could not read the background base folder from the config", e);
        }
        String lastUsed = PersistentPreferences.getLastBackgroundOutputPath();
        if (lastUsed != null && !lastUsed.isEmpty() && new java.io.File(lastUsed).exists()) {
            outputPathField.setText(lastUsed);
            return;
        }
        outputPathField.setText("C:/qpsc_data/background_tiles");
    }

    /** Load target intensity from detector config (background_target_intensity field). */
    @SuppressWarnings("unchecked")
    private void loadTargetIntensityFromConfig() {
        try {
            String configPath = qupath.ext.qpsc.preferences.QPPreferenceDialog.getMicroscopeConfigFileProperty();
            var configManager = MicroscopeConfigManager.getInstance(configPath);
            // Prefer the user's dropdown selection so target-intensity follows the
            // active detector. Fall back to any hardware detector if the dialog
            // isn't fully initialized yet.
            String detId = detectorComboBox != null ? detectorComboBox.getValue() : null;
            if (detId == null || detId.isEmpty()) {
                Set<String> detectors = configManager.getHardwareDetectors();
                if (detectors == null || detectors.isEmpty()) return;
                detId = detectors.iterator().next();
            }
            var merged = configManager.getMergedDetectorSection();
            if (merged instanceof java.util.Map<?, ?> detMap) {
                Object detCfg = detMap.get(detId);
                if (detCfg instanceof java.util.Map<?, ?> cfg) {
                    Object target = cfg.get("background_target_intensity");
                    if (target instanceof Number n && n.doubleValue() > 0) {
                        targetIntensityField.setText(String.valueOf(n.intValue()));
                        logger.debug("Loaded background_target_intensity={} for {}", n, detId);
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("Could not load background target intensity: {}", e.getMessage());
        }
    }

    /**
     * Returns true if the active microscope's detector is an RGB camera (JAI).
     * Monochrome cameras have no per-channel exposures, no AWB, and no per-angle
     * white balance concepts -- UI elements related to those should be hidden.
     */
    @SuppressWarnings("unchecked")
    private boolean isRgbCamera() {
        try {
            String configPath = qupath.ext.qpsc.preferences.QPPreferenceDialog.getMicroscopeConfigFileProperty();
            var configManager = MicroscopeConfigManager.getInstance(configPath);
            String detId = detectorComboBox != null ? detectorComboBox.getValue() : null;
            if (detId == null || detId.isEmpty()) {
                Set<String> detectors = configManager.getHardwareDetectors();
                if (detectors != null && !detectors.isEmpty()) {
                    detId = detectors.iterator().next();
                }
            }
            if (detId != null && !detId.isEmpty()) {
                var merged = configManager.getMergedDetectorSection();
                if (merged instanceof java.util.Map<?, ?> detMap) {
                    Object detCfg = detMap.get(detId);
                    if (detCfg instanceof java.util.Map<?, ?> cfg) {
                        Object cameraTypeObj = cfg.get("camera_type");
                        String cameraType = cameraTypeObj != null ? cameraTypeObj.toString() : "generic";
                        return "jai".equalsIgnoreCase(cameraType);
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("Could not determine camera type: {}", e.getMessage());
        }
        return false;
    }

    /**
     * Show target intensity field only for non-RGB cameras.
     * RGB cameras (JAI) use WB calibration to determine background exposure.
     */
    private void updateTargetIntensityVisibility() {
        boolean isRgb = isRgbCamera();
        // Hide for RGB cameras (WB calibration determines background exposure), and for
        // LC-PolScope, whose background must be taken at the acquisition exposure: the server
        // collects every state at the profile exposure and never adapts it.
        boolean show = !isRgb && !selectedModalityReconstructsFromBackground();
        targetIntensityRow.setVisible(show);
        targetIntensityRow.setManaged(show);
    }

    /** True when the selected modality reconstructs from its background (LC-PolScope). */
    private boolean selectedModalityReconstructsFromBackground() {
        String modality = modalityComboBox != null ? modalityComboBox.getValue() : null;
        return modality != null && ModalityRegistry.getHandler(modality).reconstructsFromBackground();
    }

    /**
     * Hide WB mode selector and per-mode validity panel for monochrome cameras.
     * Monochrome cameras have no color channels, so "Camera AWB", "Simple (90deg)",
     * and "Per-angle (PPM)" modes are all meaningless -- only "Off" applies. We force
     * the stored mode to "Off" and hide the controls entirely so the user isn't
     * presented with inapplicable color-coded options.
     */
    private void updateWbControlsVisibility() {
        boolean isRgb = isRgbCamera();
        if (wbModeRow != null) {
            wbModeRow.setVisible(isRgb);
            wbModeRow.setManaged(isRgb);
        }
        if (wbValidityPanel != null) {
            wbValidityPanel.setVisible(isRgb);
            wbValidityPanel.setManaged(isRgb);
        }
        // For monochrome cameras, force WB mode to "Off" so downstream code sees a
        // consistent value regardless of whatever was saved in preferences.
        if (!isRgb && wbModeComboBox != null && !"Off".equals(wbModeComboBox.getValue())) {
            wbModeComboBox.setValue("Off");
        }
    }

    /**
     * Repopulate the acquisition-profile combo for the selected modality and
     * refresh the read-only lamp-intensity row. The profile row is hidden when
     * the modality declares no profiles; the lamp row is hidden when the modality
     * declares no {@code illumination:} block ("there if it is there").
     */
    private void updateProfileAndLampRow() {
        if (profileComboBox == null) {
            return;
        }
        String modality = modalityComboBox != null ? modalityComboBox.getValue() : null;
        String objective = objectiveComboBox != null ? objectiveComboBox.getValue() : null;
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);

            Set<String> profiles = modality != null ? mgr.getProfileKeysForModality(modality) : Set.of();
            profileComboBox.getItems().setAll(profiles);
            boolean hasProfiles = !profiles.isEmpty();
            profileRow.setVisible(hasProfiles);
            profileRow.setManaged(hasProfiles);
            if (hasProfiles) {
                String resolved = mgr.resolveProfileKey(modality, objective);
                if (resolved != null && profiles.contains(resolved)) {
                    profileComboBox.setValue(resolved);
                } else if (profileComboBox.getValue() == null || !profiles.contains(profileComboBox.getValue())) {
                    profileComboBox.setValue(profiles.iterator().next());
                }
            } else {
                profileComboBox.setValue(null);
            }
            refreshLampLabel();
        } catch (Exception e) {
            logger.debug("Could not update profile/lamp row: {}", e.getMessage());
        }
    }

    /**
     * Selects the detector a profile names. On a scope with one camera per modality (the
     * demo's color camera for brightfield, its mono camera for fluorescence and
     * LC-PolScope) the last-used detector is often the other modality's, and a background
     * filed under the wrong detector is one the acquisition never finds.
     */
    private void selectProfileDetector(String profileKey) {
        if (profileKey == null || detectorComboBox == null) {
            return;
        }
        try {
            MicroscopeConfigManager mgr =
                    MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
            String detector = mgr.getString("acquisition_profiles", profileKey, "detector");
            if (detector != null
                    && detectorComboBox.getItems().contains(detector)
                    && !detector.equals(detectorComboBox.getValue())) {
                detectorComboBox.setValue(detector);
            }
        } catch (Exception e) {
            logger.debug("Could not select the detector of profile {}: {}", profileKey, e.getMessage());
        }
    }

    /**
     * Refresh the read-only lamp-intensity label from the currently selected
     * profile. Hides the lamp row when the modality has no illumination block.
     */
    private void refreshLampLabel() {
        if (lampRow == null) {
            return;
        }
        String modality = modalityComboBox != null ? modalityComboBox.getValue() : null;
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
            Map<String, Object> illum = modality != null ? mgr.getModalityIllumination(modality) : null;
            boolean hasLamp = illum != null;
            lampRow.setVisible(hasLamp);
            lampRow.setManaged(hasLamp);
            if (!hasLamp) {
                return;
            }
            String label = illum.get("label") != null
                    ? illum.get("label").toString()
                    : (illum.get("device") != null ? illum.get("device").toString() : "lamp");
            String profileKey = profileComboBox.getValue();
            Double intensity = profileKey != null ? mgr.getProfileIlluminationIntensity(profileKey) : null;
            if (intensity != null) {
                lampIntensityLabel.setText(String.format("%s = %.0f (from profile %s)", label, intensity, profileKey));
            } else {
                lampIntensityLabel.setText(label + " -- not set by the selected profile");
            }
        } catch (Exception e) {
            logger.debug("Could not refresh lamp label: {}", e.getMessage());
        }
    }

    /** Save the last-used output path so it persists across dialog invocations. */
    private void saveOutputPath(String path) {
        if (path != null && !path.isEmpty()) {
            PersistentPreferences.setLastBackgroundOutputPath(path);
            logger.info("Saved background output path to preferences: {}", path);
        }
    }

    private BackgroundCollectionResult createResult() {
        try {
            String modality = modalityComboBox.getValue();
            String objective = objectiveComboBox.getValue();
            String outputPath = outputPathField.getText().trim();

            if (modality == null || objective == null || outputPath.isEmpty()) {
                return null;
            }
            Double spacing = parsedSpacing();
            if (positionsCombo != null
                    && positionsCombo.getValue() != null
                    && positionsCombo.getValue() > 1
                    && spacing != null
                    && spacing <= 0) {
                UserErrors.show(
                        logger,
                        "Background Collection - Error",
                        "Spacing must be a positive number of micrometers, or blank for one field of view.");
                return null;
            }
            String backgroundProfile = backgroundProfileSelector.selectedId();
            if (backgroundProfile == null) {
                UserErrors.show(
                        logger,
                        "Background profile needed",
                        "Choose the background profile this set is for (the carrier, slide source and medium on"
                                + " the stage), or create one with Manage.... Backgrounds are always filed by profile.");
                return null;
            }

            // Drift guard: if the global objective state has moved since this dialog
            // opened (e.g. Live Viewer "Refresh from MM", another dialog's submit),
            // surface it and keep the global in sync with what we're about to send.
            // Silent drift between dialog caches and global preferences mislabels WB/Background.
            String globalObjective =
                    qupath.ext.qpsc.state.ObjectiveState.getInstance().getObjective();
            if (globalObjective != null && !globalObjective.isEmpty() && !globalObjective.equals(objective)) {
                logger.warn(
                        "Background collection objective drift: dialog combo='{}' but "
                                + "ObjectiveState='{}'. Using dialog value. "
                                + "If this was unintentional, click Cancel and re-open the dialog.",
                        objective,
                        globalObjective);
            }
            qupath.ext.qpsc.state.ObjectiveState.getInstance().setObjective(objective);

            // Validate exposure values and angles
            List<AngleExposure> finalExposures = new ArrayList<>();
            if (currentAngleExposures.isEmpty() && !exposureFields.isEmpty()) {
                // Non-rotation modality (BF, fluorescence): just the starting exposure, no angles
                try {
                    double exposure = Double.parseDouble(exposureFields.get(0).getText());
                    // Empty finalExposures list signals "no angles" to the workflow
                    // The exposure is passed via the exposures string to the server
                    finalExposures.add(new AngleExposure(0, exposure));
                } catch (NumberFormatException e) {
                    UserErrors.show(logger, "Invalid Exposure", "Please enter a valid numeric exposure value.");
                    return null;
                }
            } else if (exposureFields.isEmpty() && !currentAngleExposures.isEmpty()) {
                // RGB + WB-on (Simple/Per-angle): the exposure pane is hidden because
                // exposures live in the WB calibration. exposureFields is empty, but
                // currentAngleExposures was populated from the calibration -- send those
                // through verbatim so the server collects backgrounds at every angle
                // with the calibrated per-channel exposures. Without this branch,
                // finalExposures stays empty, the server falls back to a single
                // brightfield at angle=0, and acquisition uses one wrong-angle
                // background to "correct" all polarization angles.
                finalExposures.addAll(currentAngleExposures);
            } else {
                for (int i = 0; i < exposureFields.size(); i++) {
                    try {
                        double exposure =
                                Double.parseDouble(exposureFields.get(i).getText());
                        double angle;

                        // For multi-angle modalities, read angle from editable field
                        if (!angleFields.isEmpty() && i < angleFields.size()) {
                            angle = Double.parseDouble(angleFields.get(i).getText());
                        } else {
                            angle = currentAngleExposures.get(i).ticks();
                        }

                        finalExposures.add(new AngleExposure(angle, exposure));
                    } catch (NumberFormatException e) {
                        UserErrors.show(
                                logger,
                                "Invalid Exposure",
                                "Please enter valid numeric values for all exposure times.");
                        return null;
                    }
                }
            }

            // Convert ComboBox selection to protocol string
            String wbMode = WbMode.fromDisplayName(wbModeComboBox.getValue()).getProtocolName();
            boolean usePerAngleWB = "per_angle".equals(wbMode);

            logger.info("Background collection wbMode: {}", wbMode);

            // Parse target intensity (0 = use server default)
            double targetIntensity = 0;
            String targetStr = selectedModalityReconstructsFromBackground()
                    ? ""
                    : targetIntensityField.getText().trim();
            if (!targetStr.isEmpty()) {
                try {
                    targetIntensity = Double.parseDouble(targetStr);
                } catch (NumberFormatException e) {
                    logger.warn("Invalid target intensity '{}', using server default", targetStr);
                }
            }

            String detector = detectorComboBox != null ? detectorComboBox.getValue() : null;
            if (detector == null || detector.isEmpty()) {
                UserErrors.show(
                        logger,
                        "Background Collection: missing detector",
                        "Pick a detector before acquiring backgrounds. Backgrounds are stored "
                                + "and looked up under <output>/<detector>/<modality>/<objective>/<wbMode>/, "
                                + "so the detector must be explicit.");
                return null;
            }
            PersistentPreferences.setLastDetector(detector);

            String profileKey = profileComboBox != null ? profileComboBox.getValue() : null;

            // Translate the exposure-mode selector into the actual socket payload.
            // When the selector is hidden (FL profile-driven, RGB cameras), the
            // existing behavior is preserved by passing exposureMode == null and
            // honoring whatever combination of profile/target the dialog produced.
            String exposureMode = null;
            String effectiveProfileKey = profileKey;
            double effectiveTarget = targetIntensity;
            if (bgExposureModeBox != null && bgExposureModeBox.isVisible()) {
                exposureMode = currentExposureMode();
                switch (exposureMode) {
                    case PersistentPreferences.BG_EXPOSURE_MODE_TARGET -> {
                        // Adaptive only; no profile binding. Hardware was set via LV.
                        effectiveProfileKey = null;
                        if (effectiveTarget <= 0) {
                            UserErrors.show(
                                    logger,
                                    "Target intensity required",
                                    "Target-intensity mode requires a positive target "
                                            + "value. Either enter one or switch to "
                                            + "\"Use profile exposure\".");
                            return null;
                        }
                    }
                    case PersistentPreferences.BG_EXPOSURE_MODE_PROFILE -> {
                        // Profile drives lamp + exposure; no adaptive adjustment.
                        effectiveTarget = 0;
                        if (effectiveProfileKey == null || effectiveProfileKey.isBlank()) {
                            UserErrors.show(
                                    logger,
                                    "Profile required",
                                    "Profile mode requires an acquisition profile. "
                                            + "Pick one in the Acquisition Profile dropdown.");
                            return null;
                        }
                    }
                    case PersistentPreferences.BG_EXPOSURE_MODE_OVERRIDE -> {
                        if (effectiveProfileKey == null || effectiveProfileKey.isBlank() || effectiveTarget <= 0) {
                            UserErrors.show(
                                    logger,
                                    "Override mode requires both",
                                    "Override mode needs both an acquisition profile "
                                            + "and a positive target intensity. Either "
                                            + "fill both, or switch modes.");
                            return null;
                        }
                    }
                    default -> {
                        // Unknown mode -- leave the result unchanged.
                    }
                }
            }

            return new BackgroundCollectionResult(
                    modality,
                    objective,
                    detector,
                    finalExposures,
                    outputPath,
                    usePerAngleWB,
                    wbMode,
                    effectiveTarget,
                    effectiveProfileKey,
                    exposureMode,
                    backgroundProfile,
                    selectedPositions());

        } catch (Exception e) {
            logger.error("Error creating result", e);
            UserErrors.show(logger, "Error", "Failed to create background collection parameters: " + e.getMessage());
            return null;
        }
    }

    /**
     * Gets default angle-exposure values for background collection, prioritizing preferences first.
     * This is different from acquisition workflows which prioritize background files first.
     *
     * @param modality the modality name (e.g., "ppm")
     * @param objective the objective ID
     * @param detector the detector ID
     * @return future with default angle-exposure pairs for background collection
     */
    private CompletableFuture<List<AngleExposure>> getBackgroundCollectionDefaults(
            String modality, String objective, String detector) {
        CompletableFuture<List<AngleExposure>> future = new CompletableFuture<>();

        try {
            ModalityHandler handler = ModalityRegistry.getHandler(modality);

            // For multi-angle modalities, load profile-specific defaults first
            handler.prepareForAcquisition(modality, objective, detector);

            if (handler.getDefaultAngleCount() > 1) {
                // Multi-angle modality: get all configured angles directly (no dialog popup)
                RotationManager rotationManager = new RotationManager(modality, objective, detector);
                rotationManager
                        .getDefaultAnglesWithExposure(modality)
                        .thenApply(angles -> {
                            // Override exposures with background collection defaults from config
                            List<AngleExposure> defaults = new ArrayList<>();
                            for (AngleExposure ae : angles) {
                                double exposure =
                                        getBackgroundExposureDefault(ae.ticks(), modality, objective, detector);
                                defaults.add(new AngleExposure(ae.ticks(), exposure));
                            }
                            return defaults;
                        })
                        .thenAccept(future::complete)
                        .exceptionally(ex -> {
                            future.completeExceptionally(ex);
                            return null;
                        });
            } else {
                // Single-angle modality (brightfield, fluorescence, etc.):
                // No rotation angles. Return empty list -- the dialog will show
                // a single exposure field without angle controls, and the server
                // handles the no-angles case by collecting one background image.
                future.complete(List.of());
            }
        } catch (Exception e) {
            future.completeExceptionally(e);
        }

        return future;
    }

    /**
     * Gets default exposure time for background collection with config-file-first priority.
     * When per-angle white balance is enabled, looks for per-channel (r, g, b) exposures.
     * Priority order: 1. Config file (per-channel if WB enabled), 2. Preferences, 3. Fallback default
     */
    private double getBackgroundExposureDefault(double angle, String modality, String objective, String detector) {
        boolean perAngleWbEnabled = WbMode.fromDisplayName(wbModeComboBox.getValue()) == WbMode.PER_ANGLE;
        logger.debug(
                "Getting background collection exposure default for angle {} with modality={}, objective={}, detector={}, perAngleWB={}",
                angle,
                modality,
                objective,
                detector,
                perAngleWbEnabled);

        // Priority 1: Check config file first (most likely to have good starting values)
        try {
            String configFileLocation =
                    qupath.ext.qpsc.preferences.QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configFileLocation);
            Map<String, Object> exposures = configManager.getModalityExposures(modality, objective, detector);

            if (exposures != null) {
                // Try common angle names
                String[] angleNames = getAngleNames(angle);
                for (String angleName : angleNames) {
                    if (exposures.containsKey(angleName)) {
                        Object exposureValue = exposures.get(angleName);

                        // Handle per-channel exposures (Map with r, g, b keys)
                        if (exposureValue instanceof Map<?, ?> perChannelMap) {
                            // Per-channel exposure - extract green channel as reference value
                            // (green is typically the median and used for display purposes)
                            Object greenValue = perChannelMap.get("g");
                            if (greenValue instanceof Number) {
                                double configExposure = ((Number) greenValue).doubleValue();
                                logger.info(
                                        "Using per-channel config exposure (green) for angle {} (key={}): {}ms",
                                        angle,
                                        angleName,
                                        configExposure);
                                return configExposure;
                            }
                            // Fallback to 'all' key if present (single exposure mode)
                            Object allValue = perChannelMap.get("all");
                            if (allValue instanceof Number) {
                                double configExposure = ((Number) allValue).doubleValue();
                                logger.info(
                                        "Using config exposure ('all') for angle {} (key={}): {}ms",
                                        angle,
                                        angleName,
                                        configExposure);
                                return configExposure;
                            }
                        }

                        // Handle simple numeric exposure
                        if (exposureValue instanceof Number) {
                            double configExposure = ((Number) exposureValue).doubleValue();
                            logger.info(
                                    "Using config file exposure time for background collection angle {} (key={}): {}ms",
                                    angle,
                                    angleName,
                                    configExposure);
                            return configExposure;
                        }
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("Failed to read config file exposure settings for background collection", e);
        }

        // Priority 2: Check persistent preferences as fallback (only if per-angle WB is NOT enabled)
        // When per-angle WB is enabled, we want to use calibrated values, not generic preferences
        ModalityHandler bgHandler = ModalityRegistry.getHandler(modality);
        if (bgHandler.getDefaultAngleCount() > 1 && !perAngleWbEnabled) {
            try {
                double preferencesValue = bgHandler.getDefaultExposureForAngle(angle);
                if (preferencesValue > 0) {
                    logger.info(
                            "Using persistent preferences exposure time for background collection angle {}: {}ms",
                            angle,
                            preferencesValue);
                    return preferencesValue;
                }
            } catch (Exception e) {
                logger.debug("Failed to read persistent preferences for angle {}", angle, e);
            }
        }

        // Priority 3: Fallback default
        double fallback = perAngleWbEnabled ? 50.0 : 1.0; // Higher default for per-angle WB mode
        logger.info(
                "Using fallback default exposure time for background collection angle {}: {}ms (perAngleWB={})",
                angle,
                fallback,
                perAngleWbEnabled);
        return fallback;
    }

    /**
     * Get common names for an angle that might be used in config files.
     */
    private String[] getAngleNames(double angle) {
        if (Math.abs(angle - 0.0) < 0.001) {
            return new String[] {"0", "zero", "0.0", "crossed"};
        } else if (angle > 0 && angle < 20) {
            return new String[] {"plus", "positive", String.valueOf(angle)};
        } else if (angle < 0 && angle > -20) {
            return new String[] {"minus", "negative", String.valueOf(angle)};
        } else if (angle >= 40 && angle <= 100) {
            return new String[] {"uncrossed", "90", "90.0", String.valueOf(angle)};
        }
        return new String[] {String.valueOf(angle)};
    }

    /**
     * Get a descriptive name for a PPM angle type.
     */
    private String getAngleTypeName(double angle) {
        if (Math.abs(angle - 0.0) < 0.001) {
            return "crossed";
        } else if (angle > 0 && angle < 45) {
            return "positive";
        } else if (angle < 0 && angle > -45) {
            return "negative";
        } else if (angle >= 45 && angle <= 135) {
            return "uncrossed";
        } else {
            return "custom";
        }
    }

    /**
     * Saves the modified exposure times back to the YAML configuration file.
     */
    private void saveExposureChangesToConfig(String modality, List<AngleExposure> angleExposures) {
        try {
            logger.info("Saving exposure changes to config for modality: {}", modality);

            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            var configManager = MicroscopeConfigManager.getInstance(configPath);

            // TODO: Implement exposure time persistence to YAML config
            // This will require updating the MicroscopeConfigManager to support writing values back
            logger.warn("Exposure time persistence not yet implemented - changes will be lost on restart");

        } catch (Exception e) {
            logger.error("Failed to save exposure changes to config", e);
            Platform.runLater(() -> Dialogs.showWarningNotification(
                    "Configuration Save Failed",
                    "Exposure time changes could not be saved to configuration file. "
                            + "Changes will be lost when QuPath restarts."));
        }
    }
}
