package qupath.ext.qpsc.ui.acquisition;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import javafx.animation.PauseTransition;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableBooleanValue;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.acquisition.AcquisitionConfigurationBuilder;
import qupath.ext.qpsc.background.BackgroundValidityChecker;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.modality.AcquisitionReadout;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.Channel;
import qupath.ext.qpsc.model.ChannelExposure;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.model.WbMode;
import qupath.ext.qpsc.preferences.AutofocusPolicy;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.preferences.ZStackSelection;
import qupath.ext.qpsc.project.SampleNameValidator;
import qupath.ext.qpsc.service.AcquisitionCommandBuilder;
import qupath.ext.qpsc.service.AngleResolutionService;
import qupath.ext.qpsc.service.ChannelResolutionService;
import qupath.ext.qpsc.service.OutputFormat;
import qupath.ext.qpsc.service.mda.MdaExportContext;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.state.ModalityState;
import qupath.ext.qpsc.state.ObjectiveState;
import qupath.ext.qpsc.ui.background.BackgroundProfileSelector;
import qupath.ext.qpsc.ui.background.FlatfieldMethodSelector;
import qupath.ext.qpsc.ui.focus.AfStrategyChoice;
import qupath.ext.qpsc.ui.focus.EdfSettingsDialog;
import qupath.ext.qpsc.utilities.DocumentationHelper;

/**
 * The parts shared by the two acquisition dialogs: the bounded acquisition dialog in
 * {@link UnifiedAcquisitionController} and the existing-image dialog in
 * {@link ExistingImageAcquisitionController}.
 *
 * <p>This class holds the project, hardware, white balance, autofocus, Z-stack, preview and
 * validation code, and the rail sections they go in ({@link AcquisitionRailLayout}). Each subclass
 * builds the rest of its dialog in {@code buildAndShow} and states what differs through the
 * protected methods here. Nothing here calls an overridable method from
 * the constructor, so an override may use its subclass's fields.
 *
 * @param <R> the result the dialog returns
 */
abstract class AcquisitionDialogBuilder<R> {
    private static final Logger logger = LoggerFactory.getLogger(AcquisitionDialogBuilder.class);

    /** Debounce delay for preview updates in milliseconds. */
    private static final long PREVIEW_DEBOUNCE_MS = 300;

    /** Stitched-output organization dropdown labels and persistence key. */
    private static final String ORG_SINGLE = "Single combined file";

    private static final String ORG_PER_CHANNEL = "Separate file per channel";
    private static final String PREF_STITCH_ORGANIZATION = "qpscStitchOrganization";

    /** Shown when {@link #buildMdaCommand} finds no channel selected. */
    protected static final String MDA_NO_CHANNELS_MESSAGE =
            "No fluorescence channels selected. Enable at least one channel before exporting MDA.";

    protected final MicroscopeConfigManager configManager;

    // Project QuPath has open, set by the subclass.
    protected boolean hasOpenProject;
    protected String existingProjectName;
    protected File existingProjectFolder;

    // Project section
    protected TextField sampleNameField;
    private Label sampleNameErrorLabel;
    protected TextField folderField;

    // Hardware section
    protected ComboBox<String> modalityBox;
    protected ComboBox<String> objectiveBox;
    protected ComboBox<String> detectorBox;

    // White balance and background correction. The WB row is hidden for non-JAI detectors and
    // for modalities that do not use white balance.
    private Label wbLabel;
    protected ComboBox<String> wbModeComboBox;
    private BackgroundProfileSelector backgroundProfileSelector;
    private FlatfieldMethodSelector flatfieldSelector;
    private CheckBox saveRawTilesBox;

    // Modality panel. The subclass creates modalityContent in its advanced section.
    protected ModalityHandler.BoundingBoxUI modalityUI;
    protected VBox modalityContent;

    // Autofocus section
    private ComboBox<String> afStrategyCombo;

    // Z-stack section, including the loop-order toggle
    private CheckBox zStackEnableCheck;
    private CheckBox timeLapseEnableCheck;
    private Spinner<Integer> timeLapseTimepointsSpinner;
    private Spinner<Double> timeLapseIntervalSpinner;
    private ComboBox<String> timeLapseProjectionCombo;
    private ComboBox<qupath.ext.qpsc.model.TimeLapseOrder> timeLapseOrderCombo;
    private Label timeLapseOrderNote;
    private ComboBox<String> outputOrganizationCombo;
    private RadioButton loopOrderInnerZRadio;
    private RadioButton loopOrderInnerAltRadio;
    private Label loopOrderLabel;
    private VBox loopOrderRow;

    // Preview section
    protected Label previewTimeLabel;
    protected Label previewStorageLabel;

    // Validation
    protected VBox errorSummaryPanel;
    private VBox errorListBox;
    private Label errorTitle;
    protected final Map<String, String> validationErrors = new LinkedHashMap<>();

    // Section contents, placed in the rail by the subclass
    protected Node projectContent;
    protected Node hardwareContent;
    protected Node modalityOptionsContent;
    protected Node autofocusContent;
    protected Node zStackContent;
    protected Node timeLapseContent;

    /** The window frame: band, section rail, pinned preview, footer. Set by the subclass. */
    protected AcquisitionRailLayout layout;

    /** False while the selected modality has no options of its own. */
    private boolean modalityHasOptions = true;

    // Background drift correction (AUTOFOCUS section); shown for LC-PolScope and fluorescence.
    // The operator's choice stays in the dialog until a run is started (commitBackgroundDriftChoice).
    private VBox backgroundDriftBox;
    private CheckBox backgroundDriftCheck;
    private Spinner<Double> backgroundDriftInterval;
    private Label backgroundDriftNote;
    private boolean backgroundDriftChoice = PersistentPreferences.isBackgroundDriftCorrection();
    // True while the dialog itself sets the checkbox, so a modality switch is not taken as a choice.
    private boolean settingBackgroundDriftCheck;
    /** "Background drift correction: ON ..." under every section, for LC-PolScope. */
    protected final Label backgroundDriftStatus = new Label();

    // Debounce timer for preview updates
    private final PauseTransition previewDebounce = new PauseTransition(Duration.millis(PREVIEW_DEBOUNCE_MS));

    // Dialog and its "Start Acquisition" button
    protected Dialog<R> dialog;
    protected Button startButton;

    /**
     * Seconds one timepoint's acquisition takes, from the last preview update (the same
     * per-image timing as the time estimate); NaN until a preview has run.
     */
    protected double lastPerTimepointSec = Double.NaN;

    /** The operator's choices on the modality panel, with nulls replaced by empty collections. */
    protected record ModalityPanelSelections(
            Map<String, Double> angleOverrides,
            Map<String, Double> channelIntensityOverrides,
            String focusChannelId,
            ModalityHandler.BoundingBoxUI.FocusChannelOverride dedicatedFocusChannel,
            Set<String> splitChannelIds,
            List<String> alignmentChannelIds) {}

    protected AcquisitionDialogBuilder() {
        this.configManager = MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
    }

    /**
     * Extracts the ID from a display string such as
     * "20x Olympus (LOCI_OBJECTIVE_OLYMPUS_20X_POL_001)".
     *
     * @return the text in the last pair of parentheses, the string itself when it has none, or
     *     null for null
     */
    static String extractIdFromDisplayString(String displayString) {
        if (displayString == null) return null;

        int openParen = displayString.lastIndexOf('(');
        int closeParen = displayString.lastIndexOf(')');

        if (openParen != -1 && closeParen != -1 && closeParen > openParen) {
            return displayString.substring(openParen + 1, closeParen);
        }

        return displayString;
    }

    // ==================== What differs between the dialogs ====================

    /** Text the sample name field starts with. */
    protected abstract String initialSampleName();

    /** Called after each edit of the sample name, once the error summary is up to date. */
    protected void afterSampleNameEdited() {}

    /** Adds the rows about the project to the project section, starting at {@code row}. */
    protected abstract void addProjectRows(GridPane grid, int row);

    /** Adds rows after the flat-field selector in the hardware section, starting at {@code row}. */
    protected void addHardwareRows(GridPane grid, int row) {}

    /** Called when the modality panel has been replaced: true if it has options to show. */
    protected void onModalityOptionsChanged(boolean hasOptions) {}

    /**
     * Largest value the Z range spinner accepts, in um: the stage's Z travel from
     * {@code stage.limits.z_um} in the microscope config, since a stack can span no more.
     */
    protected double zRangeMaxUm() {
        return zRangeMaxUm(configManager);
    }

    /** Z travel from the config, or {@link #Z_RANGE_MAX_UNCONFIGURED_UM} when the limits are missing. */
    public static double zRangeMaxUm(MicroscopeConfigManager mgr) {
        Double travel = mgr != null ? mgr.getStageZTravelUm() : null;
        if (travel == null || travel <= 0) {
            logger.warn(
                    "stage.limits.z_um is missing from the microscope config; Z range limited to {} um",
                    Z_RANGE_MAX_UNCONFIGURED_UM);
            return Z_RANGE_MAX_UNCONFIGURED_UM;
        }
        return travel;
    }

    /** Z range maximum when the config has no Z limits (the config check normally refuses such a config). */
    static final double Z_RANGE_MAX_UNCONFIGURED_UM = 2000.0;

    /** Nodes of the preview section, top to bottom. */
    protected abstract Node[] previewContentNodes();

    /** Recomputes the preview. Runs when the debounce timer ends. */
    protected abstract void updatePreviewPanel();

    /** Checks the fields only this dialog has. Runs after the hardware checks. */
    protected abstract void validateWorkflowFields();

    /**
     * Builds the snapshot of the dialog that an MDA export needs.
     *
     * @return the context, or {@link MdaExportContext#notReady(String)} when a precondition fails
     * @throws IOException caught by {@link #buildMdaExportContext}, which reports it to the operator
     */
    protected abstract MdaExportContext prepareMdaExport() throws IOException;

    // ==================== Project section ====================

    /** Builds the project and sample section; {@link #addProjectRows} supplies the project rows. */
    protected void createProjectSection() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.setPadding(new Insets(10));

        // Sample name field
        sampleNameField = new TextField(initialSampleName());
        sampleNameField.setPromptText("e.g., MySample01");
        sampleNameField.setPrefWidth(300);

        sampleNameErrorLabel = new Label();
        sampleNameErrorLabel.getStyleClass().add("q-err-text");
        sampleNameErrorLabel.setVisible(false);

        sampleNameField.textProperty().addListener((obs, oldVal, newVal) -> {
            String error = SampleNameValidator.getValidationError(newVal);
            if (error != null) {
                sampleNameErrorLabel.setText(error);
                sampleNameErrorLabel.setVisible(true);
                validationErrors.put("sampleName", error);
            } else {
                sampleNameErrorLabel.setVisible(false);
                validationErrors.remove("sampleName");
            }
            updateErrorSummary();
            afterSampleNameEdited();
        });

        int row = 0;
        grid.add(new Label("Sample Name:"), 0, row);
        grid.add(sampleNameField, 1, row);
        row++;
        grid.add(new Label(""), 0, row);
        grid.add(sampleNameErrorLabel, 1, row);
        row++;

        addProjectRows(grid, row);

        projectContent = grid;
    }

    /** Creates {@link #folderField} from the saved projects folder, validated on every edit. */
    protected void createProjectsFolderField() {
        folderField = new TextField(QPPreferenceDialog.getProjectsFolderProperty());
        folderField.setPrefWidth(250);
        folderField.textProperty().addListener((obs, oldVal, newVal) -> {
            validateProjectsFolder();
            updateErrorSummary();
        });
    }

    /** {@link #folderField} with a Browse button beside it. */
    protected HBox createProjectsFolderBox() {
        Button browseBtn = new Button("Browse...");
        browseBtn.setOnAction(e -> {
            Window win = dialog.getDialogPane().getScene().getWindow();
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle("Select Projects Folder");

            File currentFolder = new File(folderField.getText());
            if (currentFolder.exists() && currentFolder.isDirectory()) {
                chooser.setInitialDirectory(currentFolder);
            }

            File chosen = chooser.showDialog(win);
            if (chosen != null) {
                folderField.setText(chosen.getAbsolutePath());
            }
        });

        HBox folderBox = new HBox(5, folderField, browseBtn);
        HBox.setHgrow(folderField, Priority.ALWAYS);
        return folderBox;
    }

    // ==================== White balance ====================

    /** Builds the WB mode combo. Runs before the hardware section, which places it in its grid. */
    protected void createWbModeCombo() {
        wbModeComboBox = new ComboBox<>();
        wbModeComboBox.getItems().addAll("Off", "Camera AWB", "Simple (90deg)", "Per-angle (PPM)");
        String savedWBMode = PersistentPreferences.getLastWhiteBalanceMode();
        if (savedWBMode != null && wbModeComboBox.getItems().contains(savedWBMode)) {
            wbModeComboBox.setValue(savedWBMode);
        } else {
            // Use modality handler's default WB mode
            wbModeComboBox.setValue(getDefaultWbModeFromModality());
        }
        WbMode.applyColorCellFactory(wbModeComboBox);
        wbModeComboBox.setTooltip(new Tooltip("White balance mode:\n"
                + "  Off - No white balance correction\n"
                + "  Camera AWB - Set in MicroManager before acquisition\n"
                + "  Simple (90deg) - Use 90deg R:G:B ratios, scaled per angle\n"
                + "  Per-angle (PPM) - Independent calibration per angle"));

        wbModeComboBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                PersistentPreferences.setLastWhiteBalanceMode(newVal);
            }
            refreshModalityReadout(); // wbMode targets the background subfolder PPM exposures resolve from
        });
    }

    /**
     * Get the default WB mode from the current modality handler.
     * Maps handler's wire mode string (e.g. "off", "per_angle") to
     * the display name used in the ComboBox.
     */
    private String getDefaultWbModeFromModality() {
        try {
            String modality = modalityBox != null ? modalityBox.getValue() : null;
            if (modality != null) {
                var handler = ModalityRegistry.getHandler(modality);
                String wireMode = handler.getDefaultWbMode();
                // Map wire mode to display name
                for (WbMode wm : WbMode.values()) {
                    if (wm.getProtocolName().equals(wireMode)) {
                        return wm.getDisplayName();
                    }
                }
            }
        } catch (Exception e) {
            // Fallback silently
        }
        return "Off";
    }

    /**
     * Updates the visibility and default of the white balance row based on the current detector
     * and modality. WB is shown only when the detector is a JAI camera AND the modality supports
     * white balance (its {@code getDefaultWbMode()} is not "off"). Monochrome detectors use the
     * flat-field selector instead.
     */
    protected void updateWhiteBalanceVisibility() {
        if (wbModeComboBox == null || wbLabel == null) {
            return; // Not yet initialized
        }

        String detectorDisplay = detectorBox.getValue();
        String detector = detectorDisplay != null ? extractIdFromDisplayString(detectorDisplay) : null;
        boolean isJAI = configManager.isJAICamera(detector);

        String modality = modalityBox.getValue();
        var handler = modality != null ? ModalityRegistry.getHandler(modality) : null;
        String defaultWb = handler != null ? handler.getDefaultWbMode() : "off";
        boolean modalityUsesWb = !"off".equals(defaultWb);

        boolean showWb = isJAI && modalityUsesWb;
        wbLabel.setVisible(showWb);
        wbLabel.setManaged(showWb);
        wbModeComboBox.setVisible(showWb);
        wbModeComboBox.setManaged(showWb);

        // When modality changes, reset the WB default from the handler
        if (showWb) {
            String displayDefault = getDefaultWbModeFromModality();
            wbModeComboBox.setValue(displayDefault);
            boolean isMultiAngle = handler != null && handler.isMultiAngleModality();
            filterWbModesByBackgroundValidity(modality, detector, isMultiAngle);
        }

        if (flatfieldSelector != null) {
            flatfieldSelector.refresh(modality, detector);
            refreshBackgroundStatusVisibility();
        }
        if (saveRawTilesBox != null) {
            // Not offered where the background is part of the image itself (LC-PolScope).
            boolean offered = modality != null && handler != null && !handler.reconstructsFromBackground();
            if (!offered) {
                saveRawTilesBox.setSelected(false);
            }
            saveRawTilesBox.setVisible(offered);
            saveRawTilesBox.setManaged(offered);
            refreshRawTilesState();
        }

        if (backgroundProfileSelector != null) {
            String objectiveDisplay = objectiveBox.getValue();
            backgroundProfileSelector.refreshStatus(
                    modality, objectiveDisplay != null ? extractIdFromDisplayString(objectiveDisplay) : null, detector);
        }

        logger.debug(
                "White balance visibility updated: JAI={}, modalityWB={}, visible={}", isJAI, modalityUsesWb, showWb);
    }

    /** Whether "Save raw tiles" is ticked for this run. */
    protected boolean saveRawTilesChosen() {
        return saveRawTilesBox != null && saveRawTilesBox.isVisible() && saveRawTilesBox.isSelected();
    }

    /** A raw run uses no correction, so the correction choice is grayed out while the box is ticked. */
    private void refreshRawTilesState() {
        if (flatfieldSelector != null) {
            flatfieldSelector.setDisable(saveRawTilesChosen());
        }
    }

    /** "No background profile" means nothing to a run that does not use backgrounds. */
    private void refreshBackgroundStatusVisibility() {
        if (backgroundProfileSelector != null && flatfieldSelector != null) {
            backgroundProfileSelector.setStatusVisible(flatfieldSelector.usesBackground());
        }
    }

    /**
     * Filter WB mode dropdown to only show modes with valid backgrounds.
     * When background correction is disabled in config, all modes are shown.
     */
    private void filterWbModesByBackgroundValidity(String modality, String detector, boolean isPPM) {
        String objectiveDisplay = objectiveBox.getValue();
        String objective = objectiveDisplay != null ? extractIdFromDisplayString(objectiveDisplay) : null;
        if (objective == null) {
            return;
        }

        boolean bgEnabled = configManager.isBackgroundCorrectionEnabled(modality);

        String currentSelection = wbModeComboBox.getValue();
        wbModeComboBox.getItems().clear();

        if (bgEnabled) {
            // Only show modes with valid backgrounds
            String baseFolder = configManager.getBackgroundProfileFolder();
            if (baseFolder != null) {
                List<WbMode> validModes = BackgroundValidityChecker.getValidModes(
                        baseFolder, modality, objective, detector, configManager);
                for (WbMode mode : validModes) {
                    if (isPPM || !isPpmOnlyMode(mode)) {
                        wbModeComboBox.getItems().add(mode.getDisplayName());
                    }
                }
                logger.debug("Filtered WB modes to {} valid options (BG correction enabled)", validModes.size());
            } else {
                // No background folder configured -- show all modes
                for (WbMode mode : WbMode.values()) {
                    if (isPPM || !isPpmOnlyMode(mode)) {
                        wbModeComboBox.getItems().add(mode.getDisplayName());
                    }
                }
            }
        } else {
            // Background correction disabled -- show all modes
            for (WbMode mode : WbMode.values()) {
                if (isPPM || !isPpmOnlyMode(mode)) {
                    wbModeComboBox.getItems().add(mode.getDisplayName());
                }
            }
        }

        // Restore previous selection or default
        if (wbModeComboBox.getItems().contains(currentSelection)) {
            wbModeComboBox.setValue(currentSelection);
        } else if (!wbModeComboBox.getItems().isEmpty()) {
            wbModeComboBox.setValue(wbModeComboBox.getItems().get(0));
        }
    }

    private static boolean isPpmOnlyMode(WbMode mode) {
        return mode == WbMode.SIMPLE || mode == WbMode.PER_ANGLE;
    }

    /** The internal white-balance protocol name for the current selection ({@code "off"} when hidden). */
    protected String currentWbModeProtocol() {
        if (wbModeComboBox == null || !wbModeComboBox.isVisible()) {
            return "off";
        }
        String display = wbModeComboBox.getValue();
        return WbMode.fromDisplayName(display != null ? display : "Off").getProtocolName();
    }

    // ==================== Hardware section ====================

    /** Builds the modality, objective and detector pickers and wires their cascading updates. */
    protected void createHardwareSection() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.setPadding(new Insets(10));

        // Get available modalities
        Set<String> modalities = configManager.getSection("modalities").keySet();

        modalityBox = new ComboBox<>(FXCollections.observableArrayList(modalities));
        modalityBox.setPrefWidth(200);

        objectiveBox = new ComboBox<>();
        objectiveBox.setPrefWidth(300);

        detectorBox = new ComboBox<>();
        detectorBox.setPrefWidth(300);
        // The closed combo shows the friendly name; the list and the tooltip keep the id. The
        // full "name (id)" item was wider than the field and cut.
        for (ComboBox<String> box : List.of(objectiveBox, detectorBox)) {
            box.setButtonCell(new ListCell<>() {
                @Override
                protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(empty || item == null ? null : shortName(item));
                    setTooltip(empty || item == null ? null : new Tooltip(item));
                }
            });
        }

        // Set up cascading selection listeners
        modalityBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                updateObjectivesForModality(newVal);
                updateModalityUI(newVal);
                updateAfStrategyDefaultForModality(newVal);
                updateBackgroundDriftForModality(newVal);
            }
        });

        objectiveBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && modalityBox.getValue() != null) {
                updateDetectorsForObjective(modalityBox.getValue(), newVal);
            }
        });

        // Trigger preview update on any hardware change
        modalityBox.valueProperty().addListener((obs, old, newVal) -> triggerPreviewUpdate());
        objectiveBox.valueProperty().addListener((obs, old, newVal) -> {
            triggerPreviewUpdate();
            refreshModalityReadout(); // objective drives the resolved profile / exposure / intensity
        });
        detectorBox.valueProperty().addListener((obs, old, newVal) -> {
            triggerPreviewUpdate();
            updateWhiteBalanceVisibility(); // Update WB section visibility when detector changes
            refreshModalityReadout();
        });

        int row = 0;
        grid.add(new Label("Modality:"), 0, row);
        Hyperlink quickStartLink = new Hyperlink("Quick Start Guide");
        quickStartLink.setOnAction(e -> DocumentationHelper.openDocumentation("quickstartBF"));
        HBox modalityRow = new HBox(8, modalityBox, quickStartLink);
        modalityRow.setAlignment(Pos.CENTER_LEFT);
        grid.add(modalityRow, 1, row);
        row++;

        grid.add(new Label("Objective:"), 0, row);
        grid.add(objectiveBox, 1, row);
        row++;

        grid.add(new Label("Detector:"), 0, row);
        grid.add(detectorBox, 1, row);
        row++;

        wbLabel = new Label("WB Mode:");
        wbLabel.setTooltip(new Tooltip("White balance mode for acquisition"));
        grid.add(wbLabel, 0, row);
        grid.add(wbModeComboBox, 1, row);
        row++;

        // Background profile: which set of backgrounds this acquisition is corrected with.
        backgroundProfileSelector = new BackgroundProfileSelector(configManager::getBackgroundBaseFolder, () -> {
            updateWhiteBalanceVisibility();
            refreshModalityReadout();
        });
        grid.add(backgroundProfileSelector, 0, row, 2, 1);
        row++;

        // Flat-field correction for monochrome (non-JAI) detectors. JAI cameras bundle
        // background correction into the WB mode selector.
        flatfieldSelector = new FlatfieldMethodSelector(this::refreshBackgroundStatusVisibility);
        grid.add(flatfieldSelector, 0, row, 2, 1);
        row++;

        // This run only: no flat-field correction at all. Unticked on every open, never saved.
        saveRawTilesBox = new CheckBox(qupath.ext.qpsc.ui.background.RawTilesWarning.CHECKBOX_TEXT);
        saveRawTilesBox.setTooltip(new Tooltip(qupath.ext.qpsc.ui.background.RawTilesWarning.CHECKBOX_TOOLTIP));
        saveRawTilesBox.selectedProperty().addListener((obs, was, now) -> refreshRawTilesState());
        grid.add(saveRawTilesBox, 0, row, 2, 1);
        row++;

        addHardwareRows(grid, row);

        hardwareContent = grid;
    }

    /** Seeds modality from the central state, keeps the two in sync, and fills the cascade. */
    protected void initializeHardwareSelections() {
        // Initial modality from the central state so this dialog agrees
        // with the wizard / Camera tab / other open surfaces.
        var modalityState = ModalityState.getInstance();
        String fromState = modalityState.getModality();
        Set<String> modalities = configManager.getSection("modalities").keySet();

        if (fromState != null && !fromState.isEmpty() && modalities.contains(fromState)) {
            modalityBox.setValue(fromState);
        } else if (!modalities.isEmpty()) {
            modalityBox.setValue(modalities.iterator().next());
        }
        // Push every change to the central state.
        modalityBox.valueProperty().addListener((obs, oldV, newV) -> {
            if (newV != null) modalityState.setModality(newV);
        });
        // Mirror external changes (Camera tab, Wizard, etc.) back into the combo.
        javafx.beans.value.ChangeListener<String> stateListener = (obs, oldV, newV) -> {
            if (newV != null
                    && !newV.equals(modalityBox.getValue())
                    && modalityBox.getItems().contains(newV)) {
                modalityBox.setValue(newV);
            }
        };
        modalityState.modalityProperty().addListener(stateListener);
        // Drop the listener when the dialog's scene goes away.
        modalityBox.sceneProperty().addListener((s, oldScene, newScene) -> {
            if (newScene == null) {
                modalityState.modalityProperty().removeListener(stateListener);
            }
        });
    }

    private String hardwareDisplayItem(String friendlyName, String id) {
        boolean named = friendlyName != null && !friendlyName.isEmpty();
        return named ? friendlyName + " (" + id + ")" : id;
    }

    private void updateObjectivesForModality(String modality) {
        Set<String> objectiveIds = configManager.getAvailableObjectives();
        Map<String, String> objectiveNames = configManager.getObjectiveFriendlyNames(objectiveIds);

        List<String> objectiveDisplayItems = objectiveIds.stream()
                .map(id -> hardwareDisplayItem(objectiveNames.get(id), id))
                .sorted()
                .collect(Collectors.toList());

        objectiveBox.getItems().clear();
        objectiveBox.getItems().addAll(objectiveDisplayItems);

        // Try to restore last used objective via the shared state
        String lastObjective = ObjectiveState.getInstance().getObjective();
        if (lastObjective == null) lastObjective = "";
        boolean restored = false;
        if (!lastObjective.isEmpty()) {
            for (String displayItem : objectiveDisplayItems) {
                if (extractIdFromDisplayString(displayItem).equals(lastObjective)) {
                    objectiveBox.setValue(displayItem);
                    restored = true;
                    break;
                }
            }
        }

        if (!restored && !objectiveDisplayItems.isEmpty()) {
            objectiveBox.setValue(objectiveDisplayItems.get(0));
        }
    }

    private void updateDetectorsForObjective(String modality, String objectiveDisplay) {
        String objectiveId = extractIdFromDisplayString(objectiveDisplay);
        Set<String> detectorIds = configManager.getAvailableDetectors();
        Map<String, String> detectorNames = configManager.getDetectorFriendlyNames(detectorIds);

        List<String> detectorDisplayItems = detectorIds.stream()
                .map(id -> hardwareDisplayItem(detectorNames.get(id), id))
                .sorted()
                .collect(Collectors.toList());

        detectorBox.getItems().clear();
        detectorBox.getItems().addAll(detectorDisplayItems);

        // Try to restore last used detector
        String lastDetector = PersistentPreferences.getLastDetector();
        boolean restored = false;
        if (!lastDetector.isEmpty()) {
            for (String displayItem : detectorDisplayItems) {
                if (extractIdFromDisplayString(displayItem).equals(lastDetector)) {
                    detectorBox.setValue(displayItem);
                    restored = true;
                    break;
                }
            }
        }

        if (!restored && !detectorDisplayItems.isEmpty()) {
            detectorBox.setValue(detectorDisplayItems.get(0));
        }
    }

    // ==================== Modality panel ====================

    /** Current dialog selection for the modality panel's "what will be used" readout. */
    private AcquisitionReadout.Context currentReadoutContext() {
        String modality = modalityBox != null ? modalityBox.getValue() : null;
        String objective = extractIdFromDisplayString(objectiveBox != null ? objectiveBox.getValue() : null);
        String detector = extractIdFromDisplayString(detectorBox != null ? detectorBox.getValue() : null);
        return new AcquisitionReadout.Context(modality, objective, detector, currentWbModeProtocol());
    }

    /** Refresh the current modality panel's resolved-values readout, if it has one. */
    private void refreshModalityReadout() {
        if (modalityUI != null) {
            modalityUI.refreshReadout();
        }
    }

    /** Swaps in the modality's panel and wires its MDA export button and readout. */
    private void updateModalityUI(String modality) {
        ModalityHandler handler = ModalityRegistry.getHandler(modality);
        Optional<ModalityHandler.BoundingBoxUI> uiOpt =
                ModalityRegistry.getUi(handler).createBoundingBoxUI(modality);

        modalityContent.getChildren().clear();

        if (uiOpt.isPresent()) {
            modalityUI = uiOpt.get();
            modalityContent.getChildren().add(modalityUI.getNode());
            AcquisitionRailLayout.keepLabelsWhole(modalityUI.getNode());
            javafx.beans.value.ObservableValue<?> selection = modalityUI.selectionObservable();
            if (selection != null) {
                selection.addListener((obs, was, now) -> triggerPreviewUpdate());
            }
            modalityHasOptions = true;
            onModalityOptionsChanged(true);
            logger.debug("Added modality UI for: {}", modality);
            // Wire the "Save as MicroManager MDA..." button on the panel
            // so it can build an export context from this dialog's live state.
            java.util.function.Supplier<MdaExportContext> supplier = this::buildMdaExportContext;
            if (modalityUI instanceof qupath.ext.qpsc.service.mda.MdaExportable exportable) {
                exportable.installMdaExportContext(supplier);
            }
            // Live "what will be used" readout, for the panels that have one.
            modalityUI.installReadoutContext(this::currentReadoutContext);
        } else {
            modalityUI = null;
            Label noOptions = new Label("No additional options for " + modality + " modality.");
            noOptions.getStyleClass().add("q-note");
            modalityContent.getChildren().add(noOptions);
            modalityHasOptions = false;
            onModalityOptionsChanged(false);
        }

        // Update white balance visibility based on current detector and modality
        updateWhiteBalanceVisibility();

        // Refresh the loop-order toggle: labels swap between widefield and PPM, the disable
        // binding picks up the new modalityUI's hasMultipleChannelsSelected property (or the row
        // hides for non-participating modalities), and the saved pick for this family is restored.
        updateLoopOrderToggle(modality);
        refreshRail();
    }

    /** What the operator chose on the modality panel, for the dialog's result. */
    protected ModalityPanelSelections readModalityPanelSelections() {
        if (modalityUI == null) {
            return new ModalityPanelSelections(null, Map.of(), null, null, Set.of(), List.of());
        }
        Map<String, Double> angleOverrides = modalityUI.getAngleOverrides();
        if (angleOverrides != null) {
            logger.info("User specified angle overrides: {}", angleOverrides);
        }
        Map<String, Double> channelIntensityOverrides = modalityUI.getChannelIntensityOverrides();
        if (channelIntensityOverrides == null) {
            channelIntensityOverrides = Map.of();
        }
        if (!channelIntensityOverrides.isEmpty()) {
            logger.info("User specified channel intensity overrides: {}", channelIntensityOverrides);
        }
        String focusChannelId = modalityUI.getFocusChannelId();
        if (focusChannelId != null) {
            logger.info("User specified focus channel: {}", focusChannelId);
        }
        ModalityHandler.BoundingBoxUI.FocusChannelOverride dedicatedFocusChannel =
                modalityUI.getDedicatedFocusChannel();
        if (dedicatedFocusChannel != null) {
            logger.info("User specified a dedicated focus channel: {}", dedicatedFocusChannel);
        }
        Set<String> splitChannelIds = modalityUI.getSplitChannelIds();
        if (splitChannelIds == null) {
            splitChannelIds = Set.of();
        }
        if (!splitChannelIds.isEmpty()) {
            logger.info("User chose to split channels into separate files: {}", splitChannelIds);
        }
        List<String> alignmentChannelIds = modalityUI.getAlignmentChannelIds();
        if (alignmentChannelIds == null) {
            alignmentChannelIds = List.of();
        }
        if (!alignmentChannelIds.isEmpty()) {
            logger.info("User chose tile-alignment channel(s): {}", alignmentChannelIds);
        }
        return new ModalityPanelSelections(
                angleOverrides,
                channelIntensityOverrides,
                focusChannelId,
                dedicatedFocusChannel,
                splitChannelIds,
                alignmentChannelIds);
    }

    // ==================== Autofocus and advanced sections ====================

    /** Creates the autofocus strategy combo and a grid holding it in row 0. */
    protected GridPane createAutofocusGrid() {
        // Overrides the per-modality strategy declared in autofocus_<scope>.yml for this one
        // acquisition. "Default" uses the YAML binding; the other values emit the --af-strategy
        // CLI flag, which the Python v2 loader respects.
        afStrategyCombo = new ComboBox<>();
        afStrategyCombo.getItems().addAll(AfStrategyChoice.displayOrder());
        afStrategyCombo.setValue(AfStrategyChoice.protocolToDisplay(PersistentPreferences.getLastAfStrategy()));
        afStrategyCombo.setTooltip(new Tooltip(AfStrategyChoice.TOOLTIP));

        GridPane afGrid = new GridPane();
        afGrid.setHgap(10);
        afGrid.setVgap(5);
        afGrid.setPadding(new Insets(5));
        // Label and combo wrap onto two lines in a narrow window instead of cutting the combo.
        javafx.scene.layout.FlowPane strategyRow =
                new javafx.scene.layout.FlowPane(10, 6, new Label("Autofocus:"), afStrategyCombo);
        strategyRow.setRowValignment(javafx.geometry.VPos.CENTER);
        afGrid.add(strategyRow, 0, 0, 2, 1);
        return afGrid;
    }

    static final String BACKGROUND_DRIFT_LCPS_NOTE =
            "Measures the retardance that builds up after the background was collected: on the glass"
                    + " in every tile and, at the interval, at the spot where the background was taken."
                    + " Corrected driftcorr_ images are stitched beside the originals, which are not"
                    + " changed. Needs a background collected after the latest calibration.";

    static final String BACKGROUND_DRIFT_FL_NOTE =
            "LC-PolScope only for now: fluorescence acquisitions do not correct background drift yet.";

    /**
     * Adds the background drift correction controls to the autofocus grid at {@code row}. They
     * show only for LC-PolScope, where the server corrects the drift, and for fluorescence,
     * where they are shown disabled until the server can.
     */
    protected void addBackgroundDriftRow(GridPane afGrid, int row) {
        backgroundDriftCheck = new CheckBox("Background drift correction");
        backgroundDriftCheck.setSelected(backgroundDriftChoice);
        backgroundDriftCheck.setTooltip(new Tooltip(BACKGROUND_DRIFT_LCPS_NOTE));
        backgroundDriftCheck.selectedProperty().addListener((obs, was, now) -> {
            if (!settingBackgroundDriftCheck) {
                backgroundDriftChoice = now;
                logger.info(
                        "Background drift correction box {} in the acquisition dialog (saved when a run starts)",
                        now ? "ticked" : "unticked");
            }
            refreshBackgroundDriftStatus();
        });

        backgroundDriftInterval = new Spinner<>(0.0, 240.0, PersistentPreferences.getBackgroundDriftIntervalMin(), 5.0);
        backgroundDriftInterval.setEditable(true);
        backgroundDriftInterval.setPrefWidth(80);
        backgroundDriftInterval.setTooltip(new Tooltip("Minutes between visits to the background spot during the"
                + " run. 0 measures only the glass inside the tiles."));
        backgroundDriftInterval.valueProperty().addListener((obs, was, now) -> refreshBackgroundDriftStatus());
        HBox intervalRow =
                new HBox(6, new Label("Revisit the background spot every"), backgroundDriftInterval, new Label("min"));
        intervalRow.setAlignment(Pos.CENTER_LEFT);
        intervalRow.setPadding(new Insets(0, 0, 0, 22));
        intervalRow
                .disableProperty()
                .bind(backgroundDriftCheck.selectedProperty().not());

        backgroundDriftNote = new Label(BACKGROUND_DRIFT_LCPS_NOTE);
        backgroundDriftNote.setWrapText(true);
        backgroundDriftNote.setMaxWidth(440);
        backgroundDriftNote.getStyleClass().add("q-note");
        backgroundDriftNote.setPadding(new Insets(0, 0, 0, 22));

        backgroundDriftBox = new VBox(4, backgroundDriftCheck, intervalRow, backgroundDriftNote);
        backgroundDriftBox.setPadding(new Insets(6, 0, 0, 0));
        afGrid.add(backgroundDriftBox, 0, row, 2, 1);

        backgroundDriftStatus.getStyleClass().add("q-strong");
        backgroundDriftStatus.setWrapText(true);
        backgroundDriftStatus.managedProperty().bind(backgroundDriftStatus.visibleProperty());
        updateBackgroundDriftForModality(modalityBox != null ? modalityBox.getValue() : null);
    }

    /** The run's drift setting as the dialog holds it: what a run started now would use. */
    String backgroundDriftSummary() {
        double interval = backgroundDriftInterval != null && backgroundDriftInterval.getValue() != null
                ? backgroundDriftInterval.getValue()
                : PersistentPreferences.getBackgroundDriftIntervalMin();
        return "Background drift correction: "
                + PersistentPreferences.describeBackgroundDrift(backgroundDriftChoice, interval);
    }

    private void refreshBackgroundDriftStatus() {
        backgroundDriftStatus.setText(backgroundDriftSummary());
        refreshRail();
    }

    /** True when the selected modality is one whose runs the drift setting changes (LC-PolScope). */
    private boolean backgroundDriftApplies() {
        String modality = modalityBox != null ? modalityBox.getValue() : null;
        return backgroundDriftBox != null
                && modality != null
                && BackgroundDriftDisplay.forHandler(ModalityRegistry.getHandler(modality))
                        == BackgroundDriftDisplay.ENABLED;
    }

    /**
     * Saves the dialog's drift choice; call when the operator starts a run (or saves one to run
     * later). Nothing is saved for a modality the setting does not apply to, and nothing at all
     * when the dialog is canceled.
     *
     * @param dialogName the dialog, for the log line that records a change
     */
    protected void commitBackgroundDriftChoice(String dialogName) {
        if (!backgroundDriftApplies()) {
            return;
        }
        double interval = backgroundDriftInterval.getValue() != null
                ? backgroundDriftInterval.getValue()
                : PersistentPreferences.getBackgroundDriftIntervalMin();
        PersistentPreferences.setBackgroundDriftCorrection(
                backgroundDriftChoice, interval, "the " + dialogName + " dialog's Background drift correction box");
    }

    /** Which modalities show the background drift correction: LC-PolScope, or fluorescence (disabled). */
    enum BackgroundDriftDisplay {
        HIDDEN,
        ENABLED,
        NOT_YET_AVAILABLE;

        static BackgroundDriftDisplay forHandler(ModalityHandler handler) {
            if (handler instanceof qupath.ext.qpsc.modality.lcpolscope.LCPolScopeModalityHandler) {
                return ENABLED;
            }
            if (handler instanceof qupath.ext.qpsc.modality.widefield.WidefieldFluorescenceModalityHandler) {
                return NOT_YET_AVAILABLE;
            }
            return HIDDEN;
        }
    }

    void updateBackgroundDriftForModality(String modality) {
        if (backgroundDriftBox == null) {
            return;
        }
        BackgroundDriftDisplay display = modality == null
                ? BackgroundDriftDisplay.HIDDEN
                : BackgroundDriftDisplay.forHandler(ModalityRegistry.getHandler(modality));
        boolean shown = display != BackgroundDriftDisplay.HIDDEN;
        backgroundDriftBox.setVisible(shown);
        backgroundDriftBox.setManaged(shown);
        boolean available = display == BackgroundDriftDisplay.ENABLED;
        // Unticked where it does nothing; this dialog's LC-PolScope choice comes back with LC-PolScope.
        settingBackgroundDriftCheck = true;
        try {
            backgroundDriftCheck.setSelected(available && backgroundDriftChoice);
        } finally {
            settingBackgroundDriftCheck = false;
        }
        backgroundDriftCheck.setDisable(!available);
        backgroundDriftNote.setText(available ? BACKGROUND_DRIFT_LCPS_NOTE : BACKGROUND_DRIFT_FL_NOTE);
        backgroundDriftStatus.setVisible(available);
        refreshBackgroundDriftStatus();
    }

    /**
     * The autofocus controls are their own section, since autofocus applies to every modality.
     * The rows under the strategy span the grid; they move into a column under it, where a long
     * check box can wrap (a GridPane gives a spanning row one line).
     */
    protected void createAutofocusPane(GridPane afGrid) {
        List<Node> below = new ArrayList<>(afGrid.getChildren().stream()
                .filter(n -> GridPane.getRowIndex(n) != null && GridPane.getRowIndex(n) > 0)
                .sorted(Comparator.comparingInt(GridPane::getRowIndex))
                .toList());
        afGrid.getChildren().removeAll(below);
        VBox content = new VBox(8, afGrid);
        content.getChildren().addAll(below);
        autofocusContent = content;
    }

    /** The modality options section. */
    protected void createAdvancedPane(VBox content) {
        modalityOptionsContent = content;
    }

    /**
     * Updates the "Default (from config)" item's label to show which
     * strategy the v2 YAML binding picks for the current modality. The
     * item still maps to {@code null} so the CLI emits no --af-strategy
     * flag; the label is a hint to the user, nothing more. Called when
     * the modality dropdown changes.
     */
    private void updateAfStrategyDefaultForModality(String modality) {
        if (afStrategyCombo == null) return;
        String boundStrategy = configManager.getAutofocusStrategyForModality(modality);
        String defaultLabel = boundStrategy != null && !boundStrategy.isBlank()
                ? AfStrategyChoice.DEFAULT_DISPLAY + " -> " + boundStrategy
                : AfStrategyChoice.DEFAULT_DISPLAY;
        int defaultIdx = -1;
        for (int i = 0; i < afStrategyCombo.getItems().size(); i++) {
            String item = afStrategyCombo.getItems().get(i);
            if (item != null && item.startsWith(AfStrategyChoice.DEFAULT_DISPLAY)) {
                defaultIdx = i;
                break;
            }
        }
        if (defaultIdx < 0) return;
        String currentValue = afStrategyCombo.getValue();
        boolean wasOnDefault = currentValue != null && currentValue.startsWith(AfStrategyChoice.DEFAULT_DISPLAY);
        afStrategyCombo.getItems().set(defaultIdx, defaultLabel);
        if (wasOnDefault) {
            afStrategyCombo.setValue(defaultLabel);
        }
    }

    /**
     * Saves the autofocus strategy override and returns its protocol name. Null means "use the
     * YAML per-modality binding" and produces no --af-strategy CLI flag.
     */
    protected String saveAfStrategyChoice() {
        String afStrategyProtocol = AfStrategyChoice.displayToProtocol(
                afStrategyCombo != null ? afStrategyCombo.getValue() : AfStrategyChoice.DEFAULT_DISPLAY);
        PersistentPreferences.setLastAfStrategy(afStrategyProtocol);
        if (afStrategyProtocol != null) {
            logger.info("User selected AF strategy override: {}", afStrategyProtocol);
        }
        return afStrategyProtocol;
    }

    // ==================== Time-lapse section ====================

    /** Fewest timepoints a time-lapse can be set to; one would repeat nothing. */
    static final int MIN_TIMEPOINTS = 2;

    /**
     * The time-lapse timepoint count: at least {@link #MIN_TIMEPOINTS}, digits only.
     *
     * <p>A time-lapse switched on at 1 timepoint sends only {@code --interval} and takes a single
     * pass, so 1 cannot be chosen, and a stored 1 is raised here so every reader of the
     * preference sees the value the dialog shows. Digits only because a Spinner reverts text it
     * cannot parse ("10.", "5 tp") to its previous value, without a word, when it loses focus.
     */
    static Spinner<Integer> newTimepointsSpinner() {
        Spinner<Integer> spinner = new Spinner<>(
                MIN_TIMEPOINTS, 10000, Math.max(MIN_TIMEPOINTS, PersistentPreferences.getTimeLapseTimepoints()), 1);
        if (PersistentPreferences.getTimeLapseTimepoints() < MIN_TIMEPOINTS) {
            PersistentPreferences.setTimeLapseTimepoints(spinner.getValue());
        }
        spinner.setEditable(true);
        spinner.getEditor()
                .setTextFormatter(new javafx.scene.control.TextFormatter<Integer>(
                        c -> c.getControlNewText().matches("\\d{0,5}") ? c : null));
        return spinner;
    }

    /**
     * Builds the time-lapse controls: timepoints, interval and timepoint projection. Shared by
     * Bounded and Existing Image acquisition, which read the same time-lapse preferences.
     */
    protected Node createTimeLapseSection() {
        timeLapseEnableCheck = new CheckBox("Enable time-lapse acquisition");
        timeLapseEnableCheck.setTooltip(
                new Tooltip("Repeat the full acquisition over multiple timepoints at a fixed interval. "
                        + "The interval is the time between the start of consecutive timepoints."));
        timeLapseEnableCheck.setSelected(PersistentPreferences.isTimeLapseEnabled());

        timeLapseTimepointsSpinner = newTimepointsSpinner();
        timeLapseTimepointsSpinner.setPrefWidth(100);
        timeLapseTimepointsSpinner.setTooltip(new Tooltip("Number of times the full acquisition is repeated."));

        timeLapseIntervalSpinner =
                new Spinner<>(0.0, Double.MAX_VALUE, PersistentPreferences.getTimeLapseIntervalSec(), 10.0);
        timeLapseIntervalSpinner.setEditable(true);
        timeLapseIntervalSpinner.setPrefWidth(100);
        timeLapseIntervalSpinner.setTooltip(
                new Tooltip("Seconds between the start of consecutive timepoints. If a timepoint takes "
                        + "longer than this, remaining timepoints start late and a warning is shown."));

        timeLapseTimepointsSpinner
                .disableProperty()
                .bind(timeLapseEnableCheck.selectedProperty().not());
        timeLapseIntervalSpinner
                .disableProperty()
                .bind(timeLapseEnableCheck.selectedProperty().not());

        timeLapseEnableCheck.selectedProperty().addListener((obs, o, n) -> {
            PersistentPreferences.setTimeLapseEnabled(n);
            updatePreviewPanel();
            refreshRail();
        });
        timeLapseTimepointsSpinner.valueProperty().addListener((obs, o, n) -> {
            if (n != null) {
                PersistentPreferences.setTimeLapseTimepoints(n);
                updatePreviewPanel();
            }
        });
        timeLapseIntervalSpinner.valueProperty().addListener((obs, o, n) -> {
            if (n != null) {
                PersistentPreferences.setTimeLapseIntervalSec(n);
                updatePreviewPanel();
            }
        });

        timeLapseProjectionCombo = new ComboBox<>(javafx.collections.FXCollections.observableArrayList(
                "None", "Mean", "Max Intensity", "Min Intensity", "Sum", "Std Deviation"));
        timeLapseProjectionCombo.setValue(PersistentPreferences.getTimeLapseProjection());
        timeLapseProjectionCombo.setTooltip(new Tooltip("How to combine the timepoints, as the Z projection "
                + "combines Z planes. None keeps every timepoint, and the stitched image is a time series. "
                + "Mean averages each tile over the timepoints (for example to reduce noise), and the "
                + "stitched image is one timepoint; with Save raw tiles the timepoints are kept in the "
                + "raw folder."));
        timeLapseProjectionCombo
                .disableProperty()
                .bind(timeLapseEnableCheck.selectedProperty().not());
        timeLapseProjectionCombo.valueProperty().addListener((obs, o, n) -> {
            if (n != null) {
                PersistentPreferences.setTimeLapseProjection(n);
            }
        });

        timeLapseOrderCombo = new ComboBox<>(
                javafx.collections.FXCollections.observableArrayList(qupath.ext.qpsc.model.TimeLapseOrder.values()));
        timeLapseOrderCombo.setValue(PersistentPreferences.getTimeLapseOrder());
        timeLapseOrderCombo.setTooltip(new Tooltip("Where the timepoints go relative to positions and Z planes.\n"
                + "Across the region: each timepoint visits every position and takes its Z-stack there, "
                + "then the next timepoint starts (for example a well plate's rounds).\n"
                + "Per position: each position runs all its timepoints, each a full Z-stack, then the "
                + "stage moves on. The interval counts from that position's first timepoint.\n"
                + "Per Z plane: each Z plane runs all its timepoints before Z moves to the next plane, so "
                + "no Z move falls between frames. Needs the Z projection set to None.\n"
                + "Only the first visit to a position autofocuses; later timepoints there image where it "
                + "focused. The stitched result is the same layout for all three."));
        timeLapseOrderCombo
                .disableProperty()
                .bind(timeLapseEnableCheck.selectedProperty().not());
        // The orders are sentences: the combo shows the name before the colon, the line under it
        // the whole sentence, so neither is cut in a narrow window. The list shows them whole.
        timeLapseOrderCombo.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(qupath.ext.qpsc.model.TimeLapseOrder item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : orderName(item));
            }
        });
        Label timeLapseOrderText = new Label();
        timeLapseOrderText.setWrapText(true);
        timeLapseOrderText.getStyleClass().add("q-note");
        timeLapseOrderText.setMinHeight(Region.USE_PREF_SIZE);
        timeLapseOrderText
                .textProperty()
                .bind(javafx.beans.binding.Bindings.createStringBinding(
                        () -> timeLapseOrderCombo.getValue() == null
                                ? ""
                                : timeLapseOrderCombo.getValue().label(),
                        timeLapseOrderCombo.valueProperty()));
        timeLapseOrderNote = new Label();
        timeLapseOrderNote.setWrapText(true);
        timeLapseOrderNote.setMaxWidth(420);
        timeLapseOrderNote.getStyleClass().add("q-tone-warn");
        timeLapseOrderNote.managedProperty().bind(timeLapseOrderNote.visibleProperty());
        timeLapseOrderCombo.valueProperty().addListener((obs, o, n) -> {
            if (n != null) {
                PersistentPreferences.setTimeLapseOrder(n);
            }
            refreshTimeLapseOrderNote();
            updatePreviewPanel();
        });
        timeLapseEnableCheck.selectedProperty().addListener((obs, o, n) -> refreshTimeLapseOrderNote());

        CheckBox timeLapseAfOffCheck = new CheckBox("Autofocus off for time-lapse");
        timeLapseAfOffCheck.setSelected(PersistentPreferences.isTimeLapseAutofocusOff());
        timeLapseAfOffCheck.setTooltip(new Tooltip("Run the time-lapse without autofocus, whatever the autofocus "
                + "settings say, so every timepoint is taken at the same Z. "
                + "Clear it to refocus during the time-lapse as the autofocus settings say."));
        timeLapseAfOffCheck
                .disableProperty()
                .bind(timeLapseEnableCheck.selectedProperty().not());
        timeLapseAfOffCheck.selectedProperty().addListener((obs, o, n) -> {
            PersistentPreferences.setTimeLapseAutofocusOff(n);
            updatePreviewPanel();
        });

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.setPadding(new Insets(10));
        grid.add(new Label("Timepoints:"), 0, 0);
        grid.add(timeLapseTimepointsSpinner, 1, 0);
        grid.add(new Label("Interval (s):"), 0, 1);
        grid.add(timeLapseIntervalSpinner, 1, 1);
        grid.add(new Label("Timepoint projection:"), 0, 2);
        grid.add(timeLapseProjectionCombo, 1, 2);
        // The order's items are long sentences: the combo gets the full width of its own row.
        grid.add(new Label("Order:"), 0, 3);
        grid.add(timeLapseOrderCombo, 1, 3);
        refreshTimeLapseOrderNote();

        VBox content =
                new VBox(8, timeLapseEnableCheck, grid, timeLapseOrderText, timeLapseAfOffCheck, timeLapseOrderNote);
        timeLapseContent = content;
        return content;
    }

    /** The name of a time-lapse order, the part of its label before the colon. */
    static String orderName(qupath.ext.qpsc.model.TimeLapseOrder order) {
        String label = order.label();
        int colon = label.indexOf(':');
        return colon > 0 ? label.substring(0, colon) : label;
    }

    /**
     * Shows why the chosen order cannot run as set: "Per Z plane" acquires one plane at a time,
     * so it needs a Z-stack with the projection None. Read from the saved preferences, which
     * both sections write as they change.
     */
    protected void refreshTimeLapseOrderNote() {
        if (timeLapseOrderNote == null || timeLapseOrderCombo == null) {
            return;
        }
        String note = timeLapseOrderNoteText(
                PersistentPreferences.isTimeLapseEnabled(),
                timeLapseOrderCombo.getValue(),
                PersistentPreferences.isZStackEnabled(),
                PersistentPreferences.getZStackProjection());
        timeLapseOrderNote.setText(note == null ? "" : note);
        timeLapseOrderNote.setVisible(note != null);
    }

    /** The note for {@link #refreshTimeLapseOrderNote}, or null. Package-visible for tests. */
    static String timeLapseOrderNoteText(
            boolean timeLapse, qupath.ext.qpsc.model.TimeLapseOrder order, boolean zStack, String zProjection) {
        if (!timeLapse || order != qupath.ext.qpsc.model.TimeLapseOrder.PLANE) {
            return null;
        }
        if (!zStack) {
            return "Per Z plane without a Z-stack runs each position's timepoints (as Per position).";
        }
        if (!"None".equals(zProjection)) {
            return "Per Z plane keeps every plane: set the Z-stack projection to None, or the run is refused.";
        }
        return null;
    }

    /** A Z field with its "current Z" button beside it. */
    private static HBox zRow(TextField field, Button button) {
        HBox row = new HBox(8, field, button);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /** A narrow text field for a stage Z in micrometers. */
    private static TextField zField(String tooltip) {
        TextField field = new TextField();
        field.setPrefWidth(100);
        field.setPromptText("um");
        field.setTooltip(new Tooltip(tooltip));
        return field;
    }

    /** The number typed in a Z field, or null when it is empty or not a number. */
    static Double parseZ(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            double z = Double.parseDouble(text.trim().replace(',', '.'));
            return Double.isFinite(z) ? z : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void setZFieldText(TextField field, Double z) {
        field.setText(z == null ? "" : String.format(java.util.Locale.ROOT, "%.2f", z));
    }

    /** Reads the stage's Z off the FX thread and writes it into {@code field}; no change when it cannot be read. */
    private static void fillWithStageZ(TextField field) {
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        MicroscopeController mc = MicroscopeController.getInstance();
                        return mc != null && mc.isConnected() ? mc.getStagePositionZ() : null;
                    } catch (Exception e) {
                        logger.debug("Could not read the stage Z for the Z-stack: {}", e.getMessage());
                        return null;
                    }
                })
                .thenAccept(z -> {
                    if (z != null) {
                        javafx.application.Platform.runLater(() -> setZFieldText(field, z));
                    }
                });
    }

    // ==================== Z-stack section ====================

    /** Builds the Z-stack controls, the stitched-output choice and the loop-order toggle. */
    protected Node createZStackSection() {
        zStackEnableCheck = new CheckBox("Enable Z-stack acquisition");
        zStackEnableCheck.setTooltip(
                new Tooltip("Acquire multiple Z-planes at each tile position and compute a projection. "
                        + "Essential for thick samples and SHG/multiphoton imaging."));
        zStackEnableCheck.setSelected(PersistentPreferences.isZStackEnabled());
        CheckBox enableCheck = zStackEnableCheck;

        double zMaxUm = zRangeMaxUm();
        Spinner<Double> rangeSpinner =
                new Spinner<>(0.1, zMaxUm / 2.0, PersistentPreferences.getZStackRange() / 2.0, 1.0);
        rangeSpinner.setEditable(true);
        rangeSpinner.setPrefWidth(100);
        rangeSpinner.setTooltip(new Tooltip("How far the stack reaches below and above its center, in micrometers. "
                + "Example: 10 um images from 10 um below the center to 10 um above it. "
                + String.format(
                        "At most %.0f um, half the stage's Z travel (stage.limits.z_um in the microscope config).",
                        zMaxUm / 2.0)));

        // How the stack is specified: a center and a distance each way, or its two ends.
        RadioButton centerModeRadio = new RadioButton("Center and distance");
        RadioButton endsModeRadio = new RadioButton("Top and bottom");
        ToggleGroup zModeGroup = new ToggleGroup();
        centerModeRadio.setToggleGroup(zModeGroup);
        endsModeRadio.setToggleGroup(zModeGroup);
        boolean endsMode = ZStackSelection.getMode() == ZStackSelection.Mode.TOP_BOTTOM;
        centerModeRadio.setSelected(!endsMode);
        endsModeRadio.setSelected(endsMode);
        centerModeRadio.setTooltip(
                new Tooltip("Give the Z of the middle of the stack and how far it reaches each way."));
        endsModeRadio.setTooltip(new Tooltip("Give the Z of the two ends of the stack. Either may be the higher one."));

        TextField centerField = zField(
                "Z of the middle of the stack, in micrometers. Empty: the Z the stage is at" + " when the run starts.");
        TextField topField = zField("Z of one end of the stack, in micrometers.");
        TextField bottomField = zField("Z of the other end of the stack, in micrometers.");
        Button centerCurrentButton = new Button("Use current Z");
        Button topCurrentButton = new Button("Set to current Z");
        Button bottomCurrentButton = new Button("Set to current Z");
        for (Button b : new Button[] {centerCurrentButton, topCurrentButton, bottomCurrentButton}) {
            b.setTooltip(new Tooltip("Read the stage's Z now and put it in this field."));
        }
        centerCurrentButton.setOnAction(e -> fillWithStageZ(centerField));
        topCurrentButton.setOnAction(e -> fillWithStageZ(topField));
        bottomCurrentButton.setOnAction(e -> fillWithStageZ(bottomField));
        setZFieldText(topField, ZStackSelection.getTopUm());
        setZFieldText(bottomField, ZStackSelection.getBottomUm());
        // The center starts at the stage's Z, as the bounding box starts at its XY.
        fillWithStageZ(centerField);

        CheckBox afOffCheck = new CheckBox("Autofocus off for Z-stacks");
        afOffCheck.setSelected(ZStackSelection.isAutofocusOffForZStacks());
        afOffCheck.setTooltip(new Tooltip("Run Z-stacks without autofocus, whatever the autofocus settings say. "
                + "An autofocus before a stack moves its center away from the Z set here. "
                + "Clear it to center each stack on the focus found at its tile."));

        Spinner<Double> stepSpinner = new Spinner<>(0.1, 50.0, PersistentPreferences.getZStackStep(), 0.5);
        stepSpinner.setEditable(true);
        stepSpinner.setPrefWidth(100);
        stepSpinner.setTooltip(new Tooltip(
                "Distance between Z-planes in micrometers. " + "Smaller steps give finer Z sampling but more planes."));

        ComboBox<String> projectionCombo = new ComboBox<>();
        projectionCombo
                .getItems()
                .addAll(
                        "Max Intensity",
                        "Min Intensity",
                        "Sum",
                        "Mean",
                        "Std Deviation",
                        "Extended Depth of Field",
                        "None");
        projectionCombo.setValue(PersistentPreferences.getZStackProjection());
        projectionCombo.setTooltip(new Tooltip("How to combine Z-planes for stitching. "
                + "Max intensity is standard for fluorescence and SHG. "
                + "Extended Depth of Field takes each pixel from the plane where it is "
                + "sharpest -- use it for brightfield, and wherever one field spans more "
                + "than a depth of field in Z (a tilted sample, or thick/uneven tissue), "
                + "which no amount of autofocus can fix because autofocus picks a single "
                + "Z for the whole field. "
                + "Choose \"None\" to preserve the full Z-stack (and time series, if any) "
                + "as a single multi-dimensional stitched image instead of projecting to 2D."));

        // EDF is the only projection with settings, so the button appears
        // beside the dropdown and enables only for it.
        Button edfSettingsButton = new Button("EDF settings...");
        edfSettingsButton.setTooltip(
                new Tooltip("Sharpness metric, averaging window and focal-surface smoothing for the "
                        + "Extended Depth of Field projection. Only available when that projection "
                        + "is selected; the others have nothing to tune."));
        edfSettingsButton.setOnAction(e -> EdfSettingsDialog.show(
                edfSettingsButton.getScene() == null
                        ? null
                        : edfSettingsButton.getScene().getWindow()));
        Runnable syncEdfButton = () -> edfSettingsButton.setDisable(
                !"Extended Depth of Field".equals(projectionCombo.getValue()) || projectionCombo.isDisabled());
        projectionCombo.valueProperty().addListener((obs, o, n) -> syncEdfButton.run());
        projectionCombo.disabledProperty().addListener((obs, o, n) -> syncEdfButton.run());
        syncEdfButton.run();

        Label infoLabel = new Label();
        infoLabel.getStyleClass().add("q-note");

        // Update info label dynamically
        infoLabel.setWrapText(true);
        Runnable updateInfo = () -> {
            String text = ZStackSelection.plan().describe(AutofocusPolicy.offForAcquisition());
            if (ZStackSelection.isTopBottomIncomplete()) {
                text = "Set the Z of both ends of the stack.";
            }
            infoLabel.setText(text);
        };
        centerField.textProperty().addListener((obs, o, n) -> {
            ZStackSelection.setCenterUm(parseZ(n));
            updateInfo.run();
        });
        topField.textProperty().addListener((obs, o, n) -> {
            ZStackSelection.setTopUm(parseZ(n));
            updateInfo.run();
            triggerPreviewUpdate();
        });
        bottomField.textProperty().addListener((obs, o, n) -> {
            ZStackSelection.setBottomUm(parseZ(n));
            updateInfo.run();
            triggerPreviewUpdate();
        });
        zModeGroup.selectedToggleProperty().addListener((obs, o, n) -> {
            ZStackSelection.setMode(n == endsModeRadio ? ZStackSelection.Mode.TOP_BOTTOM : ZStackSelection.Mode.CENTER);
            updateInfo.run();
            triggerPreviewUpdate();
        });
        afOffCheck.selectedProperty().addListener((obs, o, n) -> {
            ZStackSelection.setAutofocusOffForZStacks(n);
            updateInfo.run();
        });
        rangeSpinner.valueProperty().addListener((obs, o, n) -> updateInfo.run());
        stepSpinner.valueProperty().addListener((obs, o, n) -> updateInfo.run());
        updateInfo.run();

        // Disable controls when unchecked
        rangeSpinner.disableProperty().bind(enableCheck.selectedProperty().not());
        stepSpinner.disableProperty().bind(enableCheck.selectedProperty().not());
        projectionCombo.disableProperty().bind(enableCheck.selectedProperty().not());

        // Save to preferences on change, and refresh the preview, whose image count and time include the Z planes.
        enableCheck.selectedProperty().addListener((obs, o, n) -> {
            PersistentPreferences.setZStackEnabled(n);
            updateInfo.run();
            refreshTimeLapseOrderNote();
            triggerPreviewUpdate();
            refreshRail();
        });
        rangeSpinner.valueProperty().addListener((obs, o, n) -> {
            if (n != null) PersistentPreferences.setZStackRange(2.0 * n);
            updateInfo.run();
            triggerPreviewUpdate();
        });
        stepSpinner.valueProperty().addListener((obs, o, n) -> {
            if (n != null) PersistentPreferences.setZStackStep(n);
            updateInfo.run();
            triggerPreviewUpdate();
        });
        projectionCombo.valueProperty().addListener((obs, o, n) -> {
            if (n != null) PersistentPreferences.setZStackProjection(n);
            refreshTimeLapseOrderNote();
        });

        // Stitched-output organization. Independent of Z-stack, so not
        // disabled with the rest of the section. "Single combined file"
        // merges all channels (and Z/T) into one image; "Separate file per
        // channel" writes each channel on its own. The per-channel "Split"
        // checkboxes give finer control between the two.
        outputOrganizationCombo = new ComboBox<>();
        outputOrganizationCombo.getItems().addAll(ORG_SINGLE, ORG_PER_CHANNEL);
        outputOrganizationCombo.setValue(
                PersistentPreferences.getStringPreference(PREF_STITCH_ORGANIZATION, ORG_SINGLE));
        outputOrganizationCombo.setTooltip(new Tooltip("How to group the stitched output. "
                + "\"Single combined file\" merges all channels (and any preserved Z/T) into one image; "
                + "\"Separate file per channel\" writes each channel as its own file. The per-channel "
                + "\"Split\" checkboxes give finer control."));
        outputOrganizationCombo.valueProperty().addListener((obs, o, n) -> {
            if (n != null) PersistentPreferences.setStringPreference(PREF_STITCH_ORGANIZATION, n);
        });

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.setPadding(new Insets(10));
        HBox zModeRow = new HBox(15, centerModeRadio, endsModeRadio);
        zModeRow.setAlignment(Pos.CENTER_LEFT);
        Label centerLabel = new Label("Center Z (um):");
        Label distanceLabel = new Label("Distance each way (um):");
        Label topLabel = new Label("Top Z (um):");
        Label bottomLabel = new Label("Bottom Z (um):");
        // Two columns: in three, the labels, fields and buttons were wider than the window.
        grid.add(new Label("Stack given as:"), 0, 0, 2, 1);
        grid.add(zModeRow, 0, 1, 2, 1);
        grid.add(centerLabel, 0, 2);
        grid.add(zRow(centerField, centerCurrentButton), 1, 2);
        grid.add(distanceLabel, 0, 3);
        grid.add(rangeSpinner, 1, 3);
        grid.add(topLabel, 0, 4);
        grid.add(zRow(topField, topCurrentButton), 1, 4);
        grid.add(bottomLabel, 0, 5);
        grid.add(zRow(bottomField, bottomCurrentButton), 1, 5);
        grid.add(new Label("Z step (um):"), 0, 6);
        grid.add(stepSpinner, 1, 6);
        grid.add(infoLabel, 0, 7, 2, 1);
        grid.add(afOffCheck, 0, 8, 2, 1);
        grid.add(new Label("Projection:"), 0, 9);
        grid.add(projectionCombo, 1, 9);
        grid.add(edfSettingsButton, 1, 10);
        grid.add(new Label("Stitched output:"), 0, 11);
        grid.add(outputOrganizationCombo, 1, 11);

        // Only the rows of the selected way of giving the stack are shown.
        for (javafx.scene.Node n : new javafx.scene.Node[] {
            centerLabel, centerField.getParent(), centerField, centerCurrentButton, distanceLabel, rangeSpinner
        }) {
            n.visibleProperty().bind(centerModeRadio.selectedProperty());
            n.managedProperty().bind(centerModeRadio.selectedProperty());
        }
        for (javafx.scene.Node n : new javafx.scene.Node[] {
            topLabel,
            topField.getParent(),
            topField,
            topCurrentButton,
            bottomLabel,
            bottomField.getParent(),
            bottomField,
            bottomCurrentButton
        }) {
            n.visibleProperty().bind(endsModeRadio.selectedProperty());
            n.managedProperty().bind(endsModeRadio.selectedProperty());
        }
        for (javafx.scene.Node n : new javafx.scene.Node[] {
            centerModeRadio,
            endsModeRadio,
            centerField,
            centerCurrentButton,
            topField,
            topCurrentButton,
            bottomField,
            bottomCurrentButton,
            afOffCheck
        }) {
            n.disableProperty().bind(enableCheck.selectedProperty().not());
        }

        // Loop-order toggle: lets the user flip the per-tile snap nest
        // between the "Z-inner" default (one channel sweeps all Z, then
        // switch channels -- fewer filter changes, fast for fixed slides)
        // and "channel-inner" (every channel at each Z -- slower but tightly
        // Z-registered for live samples). Labels swap for PPM (angle-inner
        // default vs Z-inner alternative).
        //
        // The toggle is only meaningful when Z-stack is on AND the
        // modality has 2+ outer-axis units (channels or angles) -- the
        // disable binding wired in updateLoopOrderToggle() reflects that.
        // The row is hidden for non-participating modalities (BF, LSM).
        ToggleGroup loopOrderGroup = new ToggleGroup();
        loopOrderInnerZRadio = new RadioButton();
        loopOrderInnerAltRadio = new RadioButton();
        loopOrderInnerZRadio.setToggleGroup(loopOrderGroup);
        loopOrderInnerAltRadio.setToggleGroup(loopOrderGroup);
        loopOrderInnerZRadio.setSelected(true);
        loopOrderInnerZRadio.setTooltip(new Tooltip("Loop order across Z and channels (widefield) or angles (PPM). "
                + "Default sweeps Z inner -- fewer filter / rotation changes, faster."));
        loopOrderInnerAltRadio.setTooltip(
                new Tooltip("Alternative loop order. Widefield: 'Channels per Z' re-images every "
                        + "channel at each Z -- slower but tightly Z-registered for live samples. "
                        + "PPM: 'Z per angle' sweeps Z per angle -- fewer rotation moves on z-stacks."));
        // Persist whichever radio is selected, keyed by the current modality family.
        loopOrderInnerAltRadio.selectedProperty().addListener((obs, oldV, newV) -> {
            String family = loopOrderFamily(modalityBox != null ? modalityBox.getValue() : null);
            if (family == null) return;
            String chosen;
            if (PersistentPreferences.LOOP_ORDER_FAMILY_WIDEFIELD.equals(family)) {
                chosen = newV ? "channel" : "z";
            } else {
                chosen = newV ? "z" : "angle";
            }
            PersistentPreferences.setAcqLoopOrder(family, chosen);
        });
        loopOrderLabel = new Label("Loop order:");
        loopOrderLabel.getStyleClass().add("q-strong");
        // One under the other: side by side, the PPM labels were wider than the window at 80 %.
        VBox loopOrderRadios = new VBox(6, loopOrderInnerZRadio, loopOrderInnerAltRadio);
        loopOrderRow = new VBox(4, loopOrderLabel, loopOrderRadios);
        loopOrderRow.setPadding(new Insets(8, 0, 0, 0));

        // Initial labels for the dialog's starting modality (refined by
        // updateLoopOrderToggle when the modality combo changes).
        updateLoopOrderToggle(modalityBox != null ? modalityBox.getValue() : null);

        VBox content = new VBox(8, enableCheck, grid, loopOrderRow);
        zStackContent = content;
        return content;
    }

    /**
     * Returns the {@link PersistentPreferences#LOOP_ORDER_FAMILY_WIDEFIELD}
     * / {@code LOOP_ORDER_FAMILY_PPM} key for the given modality string,
     * or {@code null} if the modality doesn't participate in the toggle.
     */
    private static String loopOrderFamily(String modality) {
        if (modality == null) {
            return null;
        }
        String norm = modality.toLowerCase(Locale.ROOT);
        if (norm.startsWith("ppm")) {
            return PersistentPreferences.LOOP_ORDER_FAMILY_PPM;
        }
        if (norm.startsWith("fl")
                || norm.startsWith("widefield")
                || norm.startsWith("epi")
                || norm.startsWith("fluorescence")) {
            return PersistentPreferences.LOOP_ORDER_FAMILY_WIDEFIELD;
        }
        return null;
    }

    /**
     * Update the loop-order radio labels, disable binding, and selection
     * for a new modality. Called once during section build and again from
     * {@link #updateModalityUI} whenever the modality combo flips.
     */
    private void updateLoopOrderToggle(String modality) {
        if (loopOrderInnerZRadio == null || loopOrderInnerAltRadio == null) {
            return; // Section not built yet.
        }
        String family = loopOrderFamily(modality);

        // Default radio binding: disabled when Z-stack is off; further
        // refined per family below. Bind off any previous binding first.
        loopOrderInnerZRadio.disableProperty().unbind();
        loopOrderInnerAltRadio.disableProperty().unbind();
        loopOrderLabel.setDisable(false);

        if (PersistentPreferences.LOOP_ORDER_FAMILY_PPM.equals(family)) {
            loopOrderInnerZRadio.setText("Angle per Z (current default)");
            loopOrderInnerAltRadio.setText("Z per angle (fast for thicker slides)");
            loopOrderInnerZRadio
                    .disableProperty()
                    .bind(zStackEnableCheck.selectedProperty().not());
            loopOrderInnerAltRadio
                    .disableProperty()
                    .bind(zStackEnableCheck.selectedProperty().not());
            String saved = PersistentPreferences.getAcqLoopOrder(family);
            boolean useAlt = "z".equalsIgnoreCase(saved);
            loopOrderInnerAltRadio.setSelected(useAlt);
            loopOrderInnerZRadio.setSelected(!useAlt);
            loopOrderRow.setVisible(true);
            loopOrderRow.setManaged(true);
        } else if (PersistentPreferences.LOOP_ORDER_FAMILY_WIDEFIELD.equals(family)) {
            loopOrderInnerZRadio.setText("Z per channel (fast, fixed slides)");
            loopOrderInnerAltRadio.setText("Channels per Z (drift-tolerant)");
            ObservableBooleanValue multipleChannels =
                    modalityUI != null ? modalityUI.hasMultipleChannelsSelectedProperty() : null;
            if (multipleChannels != null) {
                loopOrderInnerZRadio
                        .disableProperty()
                        .bind(zStackEnableCheck.selectedProperty().not().or(Bindings.not(multipleChannels)));
                loopOrderInnerAltRadio
                        .disableProperty()
                        .bind(zStackEnableCheck.selectedProperty().not().or(Bindings.not(multipleChannels)));
            } else {
                loopOrderInnerZRadio
                        .disableProperty()
                        .bind(zStackEnableCheck.selectedProperty().not());
                loopOrderInnerAltRadio
                        .disableProperty()
                        .bind(zStackEnableCheck.selectedProperty().not());
            }
            String saved = PersistentPreferences.getAcqLoopOrder(family);
            boolean useAlt = "channel".equalsIgnoreCase(saved);
            loopOrderInnerAltRadio.setSelected(useAlt);
            loopOrderInnerZRadio.setSelected(!useAlt);
            loopOrderRow.setVisible(true);
            loopOrderRow.setManaged(true);
        } else {
            // Modality doesn't participate in the toggle (BF, LSM, etc.)
            // -- hide the row so the dialog doesn't show a meaningless
            // control. Single-axis modalities have no inner-axis choice.
            loopOrderRow.setVisible(false);
            loopOrderRow.setManaged(false);
        }
    }

    /**
     * Resolves the per-tile inner axis from the loop-order toggle. Null means omit the flag and
     * let the server pick its per-modality default, which is also the answer when the toggle is
     * hidden or disabled (modality does not participate, Z-stack is off, or fewer than 2 channels).
     */
    protected String resolveInnerAxis(String modality) {
        String innerAxis = null;
        String family = loopOrderFamily(modality);
        if (family != null
                && loopOrderInnerAltRadio != null
                && !loopOrderInnerAltRadio.isDisabled()
                && loopOrderInnerAltRadio.isSelected()) {
            if (PersistentPreferences.LOOP_ORDER_FAMILY_WIDEFIELD.equals(family)) {
                innerAxis = "channel";
            } else if (PersistentPreferences.LOOP_ORDER_FAMILY_PPM.equals(family)) {
                innerAxis = "z";
            }
        }
        return innerAxis;
    }

    /** How the stitched output is grouped. Defaults to {@link OutputFormat#OME_SINGLE}. */
    protected OutputFormat selectedStitchingOrganization() {
        if (outputOrganizationCombo == null) {
            return OutputFormat.OME_SINGLE;
        }
        return ORG_PER_CHANNEL.equals(outputOrganizationCombo.getValue())
                ? OutputFormat.OME_PER_CHANNEL
                : OutputFormat.OME_SINGLE;
    }

    // ==================== Preview section ====================

    /**
     * Puts the preview figures ({@link #previewContentNodes} tiles) in the window's band and
     * returns the rest (an error line) to pin under the shown section.
     *
     * @param layout the dialog's layout
     * @return the nodes that are not figures, stacked
     */
    protected Node createPreviewSection(AcquisitionRailLayout layout) {
        List<Node> figures = new ArrayList<>();
        VBox rest = new VBox(4);
        for (Node n : previewContentNodes()) {
            if (n.getStyleClass().contains("q-stat")) {
                figures.add(n);
            } else {
                rest.getChildren().add(n);
            }
        }
        layout.showInBand(figures);
        rest.managedProperty().bind(Bindings.isNotEmpty(rest.getChildren()));
        return rest;
    }

    /** A time estimate without its "(based on ...)" note. */
    static String withoutBasis(String estimate) {
        int i = estimate == null ? -1 : estimate.indexOf(" (");
        return i > 0 ? estimate.substring(0, i) : estimate;
    }

    /** Routes the preview debounce timer to {@link #updatePreviewPanel}. */
    protected void setupPreviewUpdateListeners() {
        previewDebounce.setOnFinished(event -> updatePreviewPanel());
    }

    /** Restarts the debounce timer that schedules a preview refresh. */
    protected void triggerPreviewUpdate() {
        previewDebounce.playFromStart();
    }

    /** Planes per tile from the saved Z-stack settings; 1 when Z-stack is off. */
    protected int zPlaneCount() {
        int zPlanes = 1;
        if (PersistentPreferences.isZStackEnabled()) {
            double zRange = qupath.ext.qpsc.preferences.ZStackSelection.rangeUm();
            double zStep = PersistentPreferences.getZStackStep();
            if (zStep > 0) {
                zPlanes = (int) Math.ceil(zRange / zStep) + 1;
            }
        }
        return zPlanes;
    }

    /** Whether the modality takes one image per rotation angle, rather than per channel. */
    protected boolean isMultiAngle(String modality) {
        ModalityHandler handler = ModalityRegistry.getHandler(modality);
        return handler != null && handler.isMultiAngleModality();
    }

    /**
     * Images captured per tile position: the angles (PPM) or channels (fluorescence, BF-IF)
     * the run will take.
     *
     * @param modality The modality name
     * @return Images per tile (minimum 1)
     */
    protected int getImagesPerTileForModality(String modality) {
        if (modality == null) return 1;
        ModalityHandler handler = ModalityRegistry.getHandler(modality);
        boolean multiAngle = handler != null && handler.isMultiAngleModality();
        // The panel's selection: the ticked angles, or the ticked channels when "override"
        // is on (null means the defaults for every channel).
        Map<String, Double> selection = modalityUI != null ? modalityUI.getAngleOverrides() : null;
        int configured = 1;
        if (multiAngle) {
            configured = handler.getDefaultAngleCount();
        } else {
            try {
                List<Channel> channels = configManager.getModalityChannels(modality);
                if (channels != null && !channels.isEmpty()) {
                    configured = channels.size();
                }
            } catch (Exception e) {
                logger.debug("Could not read channels for modality {}: {}", modality, e.getMessage());
            }
        }
        return imagesPerTile(selection, configured);
    }

    /**
     * The panel's selection size when it has one, else the configured count; never below 1.
     * An empty selection (nothing ticked) is refused at Start, so it counts as the configured set.
     */
    static int imagesPerTile(Map<String, Double> selection, int configured) {
        if (selection != null && !selection.isEmpty()) {
            return selection.size();
        }
        return Math.max(1, configured);
    }

    /**
     * Seconds to acquire {@code images} files. Uses the per-file mean saved from previous
     * acquisitions, which already includes autofocus overhead at its actual frequency, else
     * a conservative 2 seconds per image.
     */
    /**
     * Whether a time-lapse cannot keep its interval: one timepoint takes longer than the
     * interval, so timepoints run back to back.
     */
    static boolean timeLapseFallsBehind(int timepoints, double intervalSec, double perTimepointSec) {
        return timepoints > 1 && !Double.isNaN(perTimepointSec) && perTimepointSec > intervalSec;
    }

    /**
     * Asks before starting when a time-lapse is on and one timepoint takes longer than its
     * interval. Call once {@link #startButton} exists. On 2026-11-13 a time-lapse left on from
     * an earlier run, 4 timepoints at 0.1 s, made a whole-slide acquisition take 17 hours,
     * with only a warning in the log after the first 4-hour timepoint.
     */
    protected void guardStartAgainstSlowTimeLapse() {
        startButton.addEventFilter(javafx.event.ActionEvent.ACTION, evt -> {
            if (!confirmZStackPlacement() || !confirmTimeLapseKeepsUp()) {
                evt.consume();
            }
        });
    }

    /**
     * Whether a stack's center is far enough from where the stage is to ask about it: more than
     * half a step, and never less than 0.2 um.
     */
    static boolean centerIsAwayFromStage(Double centerUm, Double stageZUm, double stepUm) {
        if (centerUm == null || stageZUm == null) {
            return false;
        }
        return Math.abs(centerUm - stageZUm) > Math.max(stepUm / 2.0, 0.2);
    }

    /**
     * Before a Z-stack starts: refuses a "top and bottom" stack that lacks an end, and asks when
     * the center typed in the dialog is not where the stage is now (the operator may have
     * refocused since the field was filled).
     */
    private boolean confirmZStackPlacement() {
        if (!PersistentPreferences.isZStackEnabled()) {
            return true;
        }
        javafx.stage.Window owner =
                startButton.getScene() != null ? startButton.getScene().getWindow() : null;
        if (ZStackSelection.isTopBottomIncomplete()) {
            javafx.scene.control.Alert alert =
                    new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
            alert.setTitle("Z-stack ends not set");
            alert.setHeaderText("Set the Z of both ends of the stack");
            alert.setContentText("The Z-stack is given as top and bottom, and one of the two is empty. "
                    + "Enter both under Z-STACK OPTIONS, or give the stack as a center and a distance.");
            qupath.ext.qpsc.ui.UIFunctions.showAlertOverParent(alert, owner);
            return false;
        }
        if (ZStackSelection.getMode() != ZStackSelection.Mode.CENTER || !AutofocusPolicy.offForAcquisition()) {
            return true;
        }
        Double center = ZStackSelection.getCenterUm();
        Double stageZ = null;
        try {
            MicroscopeController mc = MicroscopeController.getInstance();
            if (mc != null && mc.isConnected()) {
                stageZ = mc.getStagePositionZ();
            }
        } catch (Exception e) {
            logger.debug("Could not read the stage Z before the Z-stack: {}", e.getMessage());
        }
        if (!centerIsAwayFromStage(center, stageZ, PersistentPreferences.getZStackStep())) {
            return true;
        }
        javafx.scene.control.Alert alert =
                new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION);
        alert.setTitle("Z-stack center");
        alert.setHeaderText("The stage is not at the stack's center");
        alert.setContentText(String.format(
                java.util.Locale.ROOT,
                "The stage is at Z = %.2f um. The Z-stack is centered on Z = %.2f um, %.2f um away.%n%n"
                        + "Which Z should the stack be centered on?",
                stageZ,
                center,
                Math.abs(center - stageZ)));
        javafx.scene.control.ButtonType useStage = new javafx.scene.control.ButtonType(
                String.format(java.util.Locale.ROOT, "The stage's Z (%.2f)", stageZ),
                javafx.scene.control.ButtonBar.ButtonData.YES);
        javafx.scene.control.ButtonType keep = new javafx.scene.control.ButtonType(
                String.format(java.util.Locale.ROOT, "Keep %.2f", center),
                javafx.scene.control.ButtonBar.ButtonData.NO);
        javafx.scene.control.ButtonType change = new javafx.scene.control.ButtonType(
                "Change settings", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(useStage, keep, change);
        javafx.scene.control.ButtonType choice =
                qupath.ext.qpsc.ui.UIFunctions.showAlertOverParent(alert, owner).orElse(change);
        logger.info(
                "Z-stack center check: stage Z {}, center {} -- {}",
                stageZ,
                center,
                choice == useStage ? "using the stage's Z" : choice == keep ? "kept" : "back to the settings");
        if (choice == useStage) {
            ZStackSelection.setCenterUm(stageZ);
            return true;
        }
        return choice == keep;
    }

    private boolean confirmTimeLapseKeepsUp() {
        if (!PersistentPreferences.isTimeLapseEnabled()) {
            return true;
        }
        int timepoints = Math.max(1, PersistentPreferences.getTimeLapseTimepoints());
        double intervalSec = Math.max(0.0, PersistentPreferences.getTimeLapseIntervalSec());
        if (!timeLapseFallsBehind(timepoints, intervalSec, lastPerTimepointSec)) {
            return true;
        }
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
        alert.setTitle("Time-lapse cannot keep its interval");
        alert.setHeaderText("Each timepoint takes longer than the interval");
        alert.setContentText(String.format(
                "Each timepoint images the whole region, which takes %s. The interval is %s s, so the "
                        + "%d timepoints will run back to back and the run will take %s.%n%n"
                        + "If the time-lapse was left on from an earlier run, turn it off under "
                        + "TIME-LAPSE OPTIONS.",
                formatTime(lastPerTimepointSec),
                intervalSec < 10 ? String.format("%.1f", intervalSec) : String.format("%.0f", intervalSec),
                timepoints,
                formatTime(lastPerTimepointSec * timepoints)));
        javafx.scene.control.ButtonType change = new javafx.scene.control.ButtonType(
                "Change settings", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        javafx.scene.control.ButtonType start =
                new javafx.scene.control.ButtonType("Start anyway", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        alert.getButtonTypes().setAll(change, start);
        javafx.stage.Window owner =
                startButton.getScene() != null ? startButton.getScene().getWindow() : null;
        boolean go = qupath.ext.qpsc.ui.UIFunctions.showAlertOverParent(alert, owner)
                .map(b -> b == start)
                .orElse(false);
        logger.info(
                "Time-lapse interval check: {} timepoints, interval {} s, about {} s per timepoint -- {}",
                timepoints,
                intervalSec,
                Math.round(lastPerTimepointSec),
                go ? "started anyway" : "back to the settings");
        return go;
    }

    protected double estimatedAcquisitionSec(int images) {
        if (PersistentPreferences.hasTimingData()) {
            return PersistentPreferences.estimateAcquisitionTime(images) / 1000.0;
        }
        return images * 2.0;
    }

    /** Formats a time estimate and says what it is based on. */
    protected String formatTimeEstimate(double seconds) {
        String basis = PersistentPreferences.hasTimingData() ? " (based on previous acquisitions)" : " (estimate)";
        return formatTime(seconds) + basis;
    }

    private String formatTime(double seconds) {
        if (seconds < 60) {
            return String.format("~%.0f seconds", seconds);
        } else if (seconds < 3600) {
            return String.format("~%.0f minutes", seconds / 60.0);
        } else {
            return String.format("~%.1f hours", seconds / 3600.0);
        }
    }

    /** Formats a size in megabytes as MB or GB. */
    protected String formatStorage(double megabytes) {
        if (megabytes < 1024) {
            return String.format("~%.0f MB", megabytes);
        } else {
            return String.format("~%.1f GB", megabytes / 1024.0);
        }
    }

    // ==================== Validation ====================

    /**
     * Creates the hidden panel that lists validation errors. It is pinned above the preview, next
     * to the start button it explains; each error names its section and opens it on a click.
     */
    protected void createErrorSummaryPanel() {
        errorSummaryPanel = new VBox(4);
        errorSummaryPanel.getStyleClass().add("q-inline-warn");
        errorSummaryPanel.setVisible(false);
        errorSummaryPanel.setManaged(false);

        FontIcon warn = new FontIcon("ion4-md-warning");
        warn.getStyleClass().addAll("q-warn-icon", "q-icon-md");
        errorTitle = new Label("Fix these before starting:");
        errorTitle.getStyleClass().add("q-card-title");
        errorTitle.setWrapText(true);
        errorTitle.setMnemonicParsing(false);
        HBox head = new HBox(8, warn, errorTitle);
        head.setAlignment(Pos.CENTER_LEFT);

        errorListBox = new VBox(0);
        errorSummaryPanel.getChildren().addAll(head, errorListBox);
    }

    /**
     * A new project needs a folder to go in. Left empty, the project was created relative
     * to QuPath's working directory and the run stopped there with nothing on screen.
     */
    private void validateProjectsFolder() {
        boolean needsFolder = !hasOpenProject;
        String text = folderField != null ? folderField.getText().trim() : "";
        if (needsFolder && text.isEmpty()) {
            validationErrors.put("projectsFolder", "Choose a projects folder for the new project");
        } else if (needsFolder && !new File(text).isAbsolute()) {
            validationErrors.put("projectsFolder", "The projects folder must be a full path");
        } else {
            validationErrors.remove("projectsFolder");
        }
    }

    /** Checks every field, recording an error per invalid one, and updates the error summary. */
    protected void validateAll() {
        // Validate sample name
        String sampleName = sampleNameField.getText().trim();
        String sampleError = SampleNameValidator.getValidationError(sampleName);
        if (sampleError != null) {
            validationErrors.put("sampleName", sampleError);
        } else {
            validationErrors.remove("sampleName");
        }

        validateProjectsFolder();

        // Validate hardware
        if (modalityBox.getValue() == null) {
            validationErrors.put("modality", "Please select a modality");
        } else {
            validationErrors.remove("modality");
        }

        if (objectiveBox.getValue() == null) {
            validationErrors.put("objective", "Please select an objective");
        } else {
            validationErrors.remove("objective");
        }

        if (detectorBox.getValue() == null) {
            validationErrors.put("detector", "Please select a detector");
        } else {
            validationErrors.remove("detector");
        }

        validateWorkflowFields();

        updateErrorSummary();
    }

    /**
     * Shows the error list and disables Start while any validation error exists, and marks the
     * sections that hold an error in the rail.
     */
    protected void updateErrorSummary() {
        if (validationErrors.isEmpty()) {
            errorSummaryPanel.setVisible(false);
            errorSummaryPanel.setManaged(false);
            startButton.setDisable(false);
        } else {
            errorTitle.setText(startButton.getText().replace("...", "") + " stays off until these are fixed:");
            errorListBox.getChildren().clear();
            validationErrors.forEach((fieldId, errorMsg) -> {
                AcquisitionRailLayout.Entry section = layout != null ? layout.entryForError(fieldId) : null;
                Labeled line;
                if (section != null) {
                    Hyperlink link = new Hyperlink(section.title() + ": " + errorMsg);
                    link.setOnAction(e -> layout.select(section));
                    link.setTooltip(new Tooltip("Show " + section.title()));
                    line = link;
                } else {
                    line = new Label(errorMsg);
                    line.getStyleClass().add("q-label");
                }
                line.setWrapText(true);
                line.setMnemonicParsing(false);
                line.setMinHeight(Region.USE_PREF_SIZE);
                errorListBox.getChildren().add(line);
            });

            errorSummaryPanel.setVisible(true);
            errorSummaryPanel.setManaged(true);
            startButton.setDisable(true);
        }
        refreshRail();
    }

    /** Updates every rail item's state (error, check mark, On/Off) and the Summary page. */
    protected void refreshRail() {
        if (layout != null) {
            layout.refresh(validationErrors);
        }
    }

    // ==================== Rail sections ====================

    /** Adds the Project & Sample section; {@code extraErrorKeys} are the subclass's own keys for it. */
    protected AcquisitionRailLayout.Entry addProjectRailSection(String... extraErrorKeys) {
        List<String> keys = new ArrayList<>(List.of("sampleName", "projectsFolder"));
        keys.addAll(List.of(extraErrorKeys));
        var e = layout.addSection(
                "Project & Sample",
                "ion4-md-folder",
                projectContent,
                AcquisitionRailLayout.Kind.REQUIRED,
                keys.toArray(String[]::new));
        e.summary = this::projectSummary;
        return e;
    }

    /** Adds the Hardware Configuration section. */
    protected AcquisitionRailLayout.Entry addHardwareRailSection() {
        var e = layout.addSection(
                "Hardware Configuration",
                "ion4-md-construct",
                hardwareContent,
                AcquisitionRailLayout.Kind.REQUIRED,
                "modality",
                "objective",
                "detector");
        e.summary = this::hardwareSummary;
        return e;
    }

    /** Adds the Autofocus section. */
    protected AcquisitionRailLayout.Entry addAutofocusRailSection() {
        var e = layout.addSection("Autofocus", "ion4-md-locate", autofocusContent, AcquisitionRailLayout.Kind.REQUIRED);
        e.summary = () -> {
            String strategy = afStrategyCombo != null ? afStrategyCombo.getValue() : null;
            return backgroundDriftApplies() ? strategy + "; " + backgroundDriftSummary() : strategy;
        };
        return e;
    }

    /** Adds the Modality-Specific Options section; no check mark in the rail when the modality has none. */
    protected AcquisitionRailLayout.Entry addModalityRailSection() {
        var e = layout.addSection(
                "Modality-Specific Options",
                "ion4-md-options",
                modalityOptionsContent,
                AcquisitionRailLayout.Kind.REQUIRED);
        // No words: "None" beside the longest section name would not fit the rail.
        e.notApplicable = () -> modalityHasOptions ? null : "";
        // The modality panels are wide tables: their card gives them its padding back.
        e.section.getContent().getStyleClass().add("acq-flush");
        e.summary = this::modalitySummary;
        return e;
    }

    /** Adds the Z-Stack Options and Time-Lapse Options sections, "On" or "Off" in the rail. */
    protected void addZStackAndTimeLapseRailSections() {
        var z = layout.addSection(
                "Z-Stack Options", "ion4-md-albums", zStackContent, AcquisitionRailLayout.Kind.OPTIONAL);
        z.on = () -> zStackEnableCheck != null && zStackEnableCheck.isSelected();
        z.summary = this::zStackSummary;
        var t = layout.addSection(
                "Time-Lapse Options", "ion4-md-time", timeLapseContent, AcquisitionRailLayout.Kind.OPTIONAL);
        t.on = () -> timeLapseEnableCheck != null && timeLapseEnableCheck.isSelected();
        t.summary = this::timeLapseSummary;
    }

    /** The text before " (id)" in a "friendly name (id)" item, or the item itself. */
    static String shortName(String displayItem) {
        if (displayItem == null) {
            return null;
        }
        int i = displayItem.lastIndexOf(" (");
        return i > 0 && displayItem.endsWith(")") ? displayItem.substring(0, i) : displayItem;
    }

    private String projectSummary() {
        String name = sampleNameField != null ? sampleNameField.getText().trim() : "";
        if (hasOpenProject && existingProjectName != null) {
            return name + ", added to project " + existingProjectName;
        }
        String folder = folderField != null ? folderField.getText().trim() : "";
        return name + ", new project in " + (folder.isEmpty() ? "(no folder chosen)" : folder);
    }

    private String hardwareSummary() {
        List<String> parts = new ArrayList<>();
        for (ComboBox<String> box : List.of(modalityBox, objectiveBox, detectorBox)) {
            String v = box != null ? shortName(box.getValue()) : null;
            parts.add(v == null ? "(none)" : v);
        }
        if (wbModeComboBox != null && wbModeComboBox.isVisible() && wbModeComboBox.getValue() != null) {
            parts.add("WB " + wbModeComboBox.getValue());
        }
        return String.join(", ", parts);
    }

    private String modalitySummary() {
        String modality = modalityBox != null ? modalityBox.getValue() : null;
        if (modality == null) {
            return null;
        }
        if (!modalityHasOptions) {
            return "None for " + modality;
        }
        int n = getImagesPerTileForModality(modality);
        return n + (isMultiAngle(modality) ? (n == 1 ? " angle" : " angles") : (n == 1 ? " channel" : " channels"))
                + " per tile";
    }

    private String zStackSummary() {
        if (zStackEnableCheck == null || !zStackEnableCheck.isSelected()) {
            return "Off";
        }
        return String.format(
                Locale.ROOT,
                "%d planes, %.2f um step, projection %s",
                zPlaneCount(),
                PersistentPreferences.getZStackStep(),
                PersistentPreferences.getZStackProjection());
    }

    private String timeLapseSummary() {
        if (timeLapseEnableCheck == null || !timeLapseEnableCheck.isSelected()) {
            return "Off";
        }
        return String.format(
                Locale.ROOT,
                "%d timepoints, every %.0f s, projection %s, order %s",
                PersistentPreferences.getTimeLapseTimepoints(),
                PersistentPreferences.getTimeLapseIntervalSec(),
                PersistentPreferences.getTimeLapseProjection(),
                PersistentPreferences.getTimeLapseOrder());
    }

    // ==================== Result and MDA export ====================

    /**
     * Saves the sample and hardware choices. Modality and objective go through their central
     * state singletons so cross-dialog sync stays canonical.
     *
     * <p>Logs any divergence between the dialog combo and the global objective state that
     * accumulated while the dialog was open (a Live Viewer Camera tab pick, another dialog's
     * submit). The combo wins, as the user's explicit choice.
     *
     * @param dialogLabel names this dialog in the drift warning
     */
    protected void saveSelections(
            String dialogLabel, String sampleName, String modality, String objective, String detector) {
        String globalObjective = ObjectiveState.getInstance().getObjective();
        if (objective != null
                && !objective.isEmpty()
                && globalObjective != null
                && !globalObjective.isEmpty()
                && !globalObjective.equals(objective)) {
            logger.warn(
                    "{} objective drift: dialog combo='{}' but ObjectiveState='{}'. Using dialog value.",
                    dialogLabel,
                    objective,
                    globalObjective);
        }

        PersistentPreferences.setLastSampleName(sampleName);
        ModalityState.getInstance().setModality(modality);
        ObjectiveState.getInstance().setObjective(objective);
        PersistentPreferences.setLastDetector(detector);
    }

    /**
     * Builds the snapshot an MDA export needs. Called by the "Save as MicroManager MDA..." button
     * on the modality panel via a {@code Supplier}.
     *
     * @return the context, or {@link MdaExportContext#notReady(String)} when a precondition fails
     *     or an error occurs, so the panel can surface a friendly alert
     */
    protected final MdaExportContext buildMdaExportContext() {
        try {
            return prepareMdaExport();
        } catch (Exception ex) {
            logger.error("Could not build MDA export context: {}", ex.getMessage(), ex);
            return MdaExportContext.notReady("Could not prepare MDA export: "
                    + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
        }
    }

    /**
     * The sample name an MDA export uses. With a project open, the OK path derives the effective
     * sample name from the project's folder name; this does the same, so MDA files land inside
     * the open project and not in a sibling folder.
     */
    protected String mdaSampleName() {
        if (hasOpenProject && existingProjectName != null) {
            return existingProjectName;
        }
        return sampleNameField != null ? sampleNameField.getText().trim() : "";
    }

    /**
     * Builds the acquisition command for an MDA export, from the same sources the OK path uses,
     * so the exported files match what Start Acquisition would acquire.
     *
     * @param regionName region the command is built for
     * @return the command, or null when a channel-based modality has no channel selected; report
     *     that with {@link #MDA_NO_CHANNELS_MESSAGE}
     */
    protected AcquisitionCommandBuilder buildMdaCommand(
            SampleSetupResult sample,
            String configFileLocation,
            MicroscopeConfigManager mgr,
            String modalityFolder,
            String regionName) {
        String sampleName = sample.sampleName();
        String objective = sample.objective();
        String detector = sample.detector();

        // Per-region overrides (channel + angle + focus) read from the panel.
        Map<String, Double> angleOverrides = modalityUI != null ? modalityUI.getAngleOverrides() : null;
        String focusChannelId = modalityUI != null ? modalityUI.getFocusChannelId() : null;
        ModalityHandler.BoundingBoxUI.FocusChannelOverride dedicatedFocusChannel =
                modalityUI != null ? modalityUI.getDedicatedFocusChannel() : null;
        Map<String, Double> channelIntensityOverrides =
                modalityUI != null ? modalityUI.getChannelIntensityOverrides() : Map.of();
        if (channelIntensityOverrides == null) {
            channelIntensityOverrides = Map.of();
        }

        // Resolve angles + channels (mirrors AcquisitionManager.performSingleAnnotationAcquisition).
        String wbMode = currentWbModeProtocol();
        List<AngleExposure> angleExposures = AngleResolutionService.resolve(
                        modalityFolder, objective, detector, angleOverrides, wbMode)
                .join();
        List<ChannelExposure> channelExposures =
                ChannelResolutionService.resolve(modalityFolder, objective, detector, angleOverrides, focusChannelId);

        if (ChannelResolutionService.isEmptySelectionForChannelBasedModality(
                modalityFolder, objective, detector, angleOverrides)) {
            return null;
        }

        double pixelSize = mgr.getPixelSize(objective, detector);
        AcquisitionConfigurationBuilder.AcquisitionConfiguration config =
                AcquisitionConfigurationBuilder.buildConfiguration(
                        sample,
                        configFileLocation,
                        modalityFolder,
                        regionName,
                        angleExposures,
                        channelExposures,
                        sample.projectsFolder().getAbsolutePath(),
                        sampleName,
                        pixelSize,
                        wbMode,
                        saveRawTilesChosen());
        AcquisitionCommandBuilder cmdBuilder = config.commandBuilder();
        if (wbMode != null) {
            cmdBuilder.wbMode(wbMode);
        }
        if (!channelIntensityOverrides.isEmpty()) {
            cmdBuilder.channelIntensityOverrides(channelIntensityOverrides);
        }
        cmdBuilder.focusChannel(focusChannelId);
        if (dedicatedFocusChannel != null) {
            cmdBuilder.dedicatedFocusChannel(
                    dedicatedFocusChannel.channelId(),
                    dedicatedFocusChannel.exposureMs(),
                    dedicatedFocusChannel.intensity());
        }
        // Let the modality handler tweak the builder (e.g. disable debayer for LSM).
        ModalityRegistry.getHandler(sample.modality()).configureCommandBuilder(cmdBuilder);
        return cmdBuilder;
    }

    /** The modality's channels by id, empty when it has none. */
    protected Map<String, Channel> modalityChannelLibrary(MicroscopeConfigManager mgr, String modality) {
        Map<String, Channel> channelLibrary = new LinkedHashMap<>();
        try {
            for (Channel ch : mgr.getModalityChannels(modality)) {
                channelLibrary.put(ch.id(), ch);
            }
        } catch (Exception e) {
            logger.debug("No channel library for modality '{}': {}", modality, e.getMessage());
        }
        return channelLibrary;
    }
}
