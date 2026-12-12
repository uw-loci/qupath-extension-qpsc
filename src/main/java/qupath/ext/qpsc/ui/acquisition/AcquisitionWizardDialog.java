package qupath.ext.qpsc.ui.acquisition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.kordamp.ikonli.javafx.FontIcon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.QPScopeChecks;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.controller.QPScopeController;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.AcquireIcons;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.ui.background.BackgroundProfileSelector;
import qupath.ext.qpsc.ui.background.FlatfieldMethodSelector;
import qupath.ext.qpsc.ui.calibration.CalibrationChecker;
import qupath.ext.qpsc.ui.calibration.CalibrationChecker.Status;
import qupath.ext.qpsc.ui.calibration.CalibrationChecker.StepStatus;
import qupath.ext.qpsc.ui.components.ObjectiveSelector;
import qupath.ext.qpsc.ui.style.Card;
import qupath.ext.qpsc.ui.style.ModalityBand;
import qupath.ext.qpsc.ui.style.ModalityChip;
import qupath.ext.qpsc.ui.style.QpscStyle;
import qupath.ext.qpsc.utilities.DocumentationHelper;
import qupath.lib.gui.QuPathGUI;

/**
 * Acquisition Wizard - a checklist-style dashboard that guides users through
 * the full setup-to-acquisition pipeline.
 *
 * <p>The wizard shows all prerequisite steps with live status indicators.
 * Users can run calibration tools, check alignment, and launch the chosen
 * acquisition workflow from a single persistent window.
 *
 * <p>The dialog is non-modal and always-on-top so users can interact with
 * QuPath and other dialogs while the wizard remains accessible. A collapse
 * button shrinks it to a small floating pill that can be dragged out of the
 * way, then clicked to expand again.
 */
public class AcquisitionWizardDialog {

    private static final Logger logger = LoggerFactory.getLogger(AcquisitionWizardDialog.class);

    private static final double EXPANDED_WIDTH = 520;
    private static Stage wizardStage;
    private static AcquisitionWizardDialog activeInstance;

    // Root container that holds both expanded and collapsed views
    private StackPane rootPane;
    private VBox expandedContent;
    private HBox collapsedContent;
    private boolean collapsed;

    // Saved position/size for expand/collapse transitions
    private double expandedX, expandedY;

    // Drag support
    private double dragOffsetX, dragOffsetY;

    // Hardware selection controls
    private ComboBox<String> modalityCombo;
    private ComboBox<String> objectiveCombo;
    private ComboBox<String> detectorCombo;
    private BackgroundProfileSelector backgroundProfileSelector;
    private FlatfieldMethodSelector flatfieldSelector;

    // Step rows (for status updates)
    private final List<StepRow> stepRows = new ArrayList<>();

    // Step indices for targeted refresh
    private static final int STEP_CONNECTION = 0;
    private static final int STEP_WHITE_BALANCE = 1;
    private static final int STEP_BACKGROUND = 2;
    private static final int STEP_ALIGNMENT = 3;

    // Collapsed pill status icons (mirror the worst status of each step row)
    private final FontIcon[] pillIcons = new FontIcon[4];

    // Acquire buttons
    private Button boundedButton;
    private Button existingImageButton;

    // Read-only autofocus status. The on/off toggle lives in Preferences >
    // QuPath SCope > "Disable All Autofocus" (the single source of truth); this
    // label just reflects that preference and updates live via the listener below.
    private Label autofocusStatusLabel;
    private javafx.beans.value.ChangeListener<Boolean> autofocusStatusListener;

    /**
     * Refreshes calibration statuses on the open wizard, if any. No-op when
     * the wizard is not open. Sub-workflows (WhiteBalanceWorkflow,
     * BackgroundCollectionWorkflow, MicroscopeAlignmentWorkflow) call this
     * on completion so the wizard's status pills update without polling.
     * Safe to call from any thread.
     */
    public static void notifyCalibrationChanged() {
        AcquisitionWizardDialog inst = activeInstance;
        if (inst == null) return;
        javafx.application.Platform.runLater(inst::refreshAllStatuses);
    }

    /**
     * Shows the wizard dialog. If already open, brings it to front and expands.
     */
    public static void show() {
        if (wizardStage != null && wizardStage.isShowing()) {
            wizardStage.toFront();
            wizardStage.requestFocus();
            return;
        }

        new AcquisitionWizardDialog().createAndShow();
    }

    private void createAndShow() {
        wizardStage = new Stage();
        QpscWindows.track(wizardStage);
        // The wizard draws its own band; the styler adds the stylesheet and nothing else.
        QpscStyle.markOwnCue(wizardStage);
        wizardStage.initStyle(StageStyle.TRANSPARENT);
        wizardStage.setAlwaysOnTop(true);
        wizardStage.setTitle("Acquisition Wizard");

        // Build both views
        expandedContent = buildExpandedContent();
        collapsedContent = buildCollapsedContent();
        collapsedContent.setVisible(false);
        collapsedContent.setManaged(false);

        rootPane = new StackPane(expandedContent, collapsedContent);
        rootPane.getStyleClass().add("q-wbg-transparent-root");

        Scene scene = new Scene(rootPane);
        scene.setFill(Color.TRANSPARENT);
        wizardStage.setScene(scene);

        // Position near top-right of QuPath window
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && gui.getStage() != null) {
            Stage parent = gui.getStage();
            wizardStage.setX(parent.getX() + parent.getWidth() - EXPANDED_WIDTH - 20);
            wizardStage.setY(parent.getY() + 60);
        }

        wizardStage.show();

        // Auto-open companion windows (Live Viewer and Stage Map) if not already open.
        // Uses the same code paths as the menu items so Dialog Manager is triggered.
        try {
            qupath.ext.qpsc.controller.QPScopeController.getInstance().startWorkflow("liveViewer");
            logger.info("Auto-opened Live Viewer from Acquisition Wizard");
        } catch (Exception e) {
            logger.debug("Could not auto-open Live Viewer: {}", e.getMessage());
        }
        qupath.ext.qpsc.ui.stagemap.StageMapWindow.show();
        logger.info("Auto-opened Stage Map from Acquisition Wizard");

        // Auto-collapse when the wizard loses focus (user clicks on QuPath
        // or another window), and auto-refresh + expand when it regains focus.
        wizardStage.focusedProperty().addListener((obs, wasFocused, isFocused) -> {
            if (isFocused) {
                expand();
                refreshAllStatuses();
            } else {
                collapse();
            }
        });

        // Track the open instance so sub-workflows (WhiteBalanceWorkflow,
        // BackgroundCollectionWorkflow, MicroscopeAlignmentWorkflow) can push
        // a refresh on completion via notifyCalibrationChanged(). Clear on
        // hide so we don't keep a reference to a closed wizard.
        activeInstance = this;
        wizardStage.setOnHidden(ev -> {
            if (activeInstance == AcquisitionWizardDialog.this) {
                activeInstance = null;
            }
            // Detach the autofocus-status preference listener so a closed wizard
            // doesn't leak a reference via the static preference property.
            if (autofocusStatusListener != null) {
                QPPreferenceDialog.disableAllAutofocusProperty().removeListener(autofocusStatusListener);
                autofocusStatusListener = null;
            }
        });

        // A longer modality name can move the band's chip onto a second line.
        javafx.beans.value.ChangeListener<Object> onModality = (obs, o, n) -> Platform.runLater(this::resizeToContent);
        QpscStyle.currentModalityProperty().addListener(onModality);
        wizardStage.addEventHandler(
                javafx.stage.WindowEvent.WINDOW_HIDDEN,
                ev -> QpscStyle.currentModalityProperty().removeListener(onModality));

        // Initial status refresh
        refreshAllStatuses();
    }

    // ======================================================================
    // Collapse / Expand
    // ======================================================================

    private void collapse() {
        if (collapsed) return;
        collapsed = true;

        // Save expanded position
        expandedX = wizardStage.getX();
        expandedY = wizardStage.getY();

        expandedContent.setVisible(false);
        expandedContent.setManaged(false);
        collapsedContent.setVisible(true);
        collapsedContent.setManaged(true);

        wizardStage.sizeToScene();
    }

    private void expand() {
        if (!collapsed) return;
        collapsed = false;

        collapsedContent.setVisible(false);
        collapsedContent.setManaged(false);
        expandedContent.setVisible(true);
        expandedContent.setManaged(true);

        wizardStage.sizeToScene();

        // Restore position
        wizardStage.setX(expandedX);
        wizardStage.setY(expandedY);
    }

    // ======================================================================
    // Expanded content (full wizard)
    // ======================================================================

    private VBox buildExpandedContent() {
        VBox root = new VBox();
        root.getStyleClass().add("q-wbg-wizard");
        root.setPrefWidth(EXPANDED_WIDTH);

        VBox body = new VBox();
        body.getStyleClass().add("q-body");
        body.getChildren().addAll(createHardwareSection(), createChecklistCard(), createAcquireSection());

        root.getChildren().addAll(createHeader(), body, createBottomBar());
        return root;
    }

    /** The four prerequisite steps and the autofocus status, in one card. */
    private Card createChecklistCard() {
        VBox stepsBox = new VBox(6);
        stepsBox.getChildren()
                .add(createStepRow(
                        STEP_CONNECTION,
                        "ion4-md-link",
                        "Server Connection",
                        "Connect to microscope control server",
                        "Connect",
                        this::onConnect));

        stepsBox.getChildren()
                .add(createStepRow(
                        STEP_WHITE_BALANCE,
                        "ion4-md-options",
                        "White Balance",
                        "Calibrate per-channel camera exposures",
                        "Calibrate...",
                        this::onWhiteBalance));

        stepsBox.getChildren()
                .add(createStepRow(
                        STEP_BACKGROUND,
                        "ion4-md-grid",
                        "Background Correction",
                        "Acquire flat-field correction images",
                        "Collect...",
                        this::onBackgroundCollection));

        stepsBox.getChildren()
                .add(createStepRow(
                        STEP_ALIGNMENT,
                        "ion4-md-qr-scanner",
                        "Microscope Alignment",
                        "Align macro image to stage (for Existing Image workflow)",
                        "Align...",
                        this::onAlignment));

        // Reference-only tooltip on the alignment age indicator. Days-since
        // is the only signal we report; physical perturbations (bumping the
        // stage, swapping inserts, anything that changes pixel<->stage geometry)
        // invalidate alignment without the software being able to detect it.
        Tooltip alignmentAgeTooltip = new Tooltip("Reference only -- this is the time since the last full microscope\n"
                + "alignment. The software cannot detect physical changes that\n"
                + "would break the alignment (bumping the stage or table,\n"
                + "swapping inserts, changing optics, etc.). When in doubt,\n"
                + "re-run Microscope Alignment.");
        alignmentAgeTooltip.setShowDelay(javafx.util.Duration.millis(250));
        alignmentAgeTooltip.setShowDuration(javafx.util.Duration.seconds(20));
        Tooltip.install(stepRows.get(STEP_ALIGNMENT).statusBox, alignmentAgeTooltip);

        return new Card("Checklist", "ion4-md-list-box", stepsBox, createAutofocusOverrideSection());
    }

    // ======================================================================
    // Collapsed content (floating pill)
    // ======================================================================

    /**
     * The collapsed wizard: a pill in the current modality's band color with the modality named
     * in a chip, and one status icon per step (the worst status of that step).
     */
    private HBox buildCollapsedContent() {
        HBox pill = new HBox();
        pill.getStyleClass().add("q-wbg-pill");

        // Make pill draggable
        pill.setOnMousePressed(e -> {
            dragOffsetX = e.getScreenX() - wizardStage.getX();
            dragOffsetY = e.getScreenY() - wizardStage.getY();
        });
        pill.setOnMouseDragged(e -> {
            wizardStage.setX(e.getScreenX() - dragOffsetX);
            wizardStage.setY(e.getScreenY() - dragOffsetY);
        });

        Label titleLabel = new Label("Wizard");
        titleLabel.getStyleClass().add("q-wbg-pill-title");
        titleLabel.setMinWidth(Region.USE_PREF_SIZE);

        ModalityChip chip = new ModalityChip();

        // Step status icons on a card-colored track, so the status colors keep their contrast
        HBox statusTrack = new HBox();
        statusTrack.getStyleClass().add("q-wbg-pill-status");
        for (int i = 0; i < pillIcons.length; i++) {
            pillIcons[i] = new FontIcon();
            showStatusIcon(pillIcons[i], Status.NOT_APPLICABLE);
            statusTrack.getChildren().add(pillIcons[i]);
        }

        FontIcon expandIcon = new FontIcon("ion4-md-arrow-dropup");

        pill.getChildren().addAll(titleLabel, chip, statusTrack, expandIcon);
        Tooltip.install(pill, new Tooltip("Acquisition Wizard: click to expand, drag to move"));
        pill.setAccessibleText("Acquisition Wizard, collapsed. Click to expand.");

        // Click to expand
        pill.setOnMouseClicked(e -> {
            if (!e.isStillSincePress()) return; // ignore drag-end clicks
            expand();
        });

        return pill;
    }

    // ======================================================================
    // Header (draggable band with window controls)
    // ======================================================================

    private ModalityBand createHeader() {
        HBox controls = new HBox(6);
        controls.setAlignment(Pos.CENTER_RIGHT);
        controls.setMinWidth(Region.USE_PREF_SIZE);

        // Help button (opens documentation)
        Button helpBtn = DocumentationHelper.createHelpButton("acquisitionWizard");
        if (helpBtn != null) {
            controls.getChildren().add(helpBtn);
        }

        // Minimize (collapse) button
        Button collapseBtn = createWindowButton("ion4-md-remove", "Collapse to floating icon");
        collapseBtn.setOnAction(e -> collapse());

        // Close button
        Button closeBtn = createWindowButton("ion4-md-close", "Close wizard");
        closeBtn.setOnAction(e -> wizardStage.close());

        controls.getChildren().addAll(collapseBtn, closeBtn);

        ModalityBand header = new ModalityBand(
                "Acquisition Wizard", "Follow the steps below to prepare and start an acquisition.", controls);

        // Make header draggable
        header.setOnMousePressed(e -> {
            dragOffsetX = e.getScreenX() - wizardStage.getX();
            dragOffsetY = e.getScreenY() - wizardStage.getY();
        });
        header.setOnMouseDragged(e -> {
            wizardStage.setX(e.getScreenX() - dragOffsetX);
            wizardStage.setY(e.getScreenY() - dragOffsetY);
        });

        return header;
    }

    private Button createWindowButton(String iconLiteral, String tooltip) {
        Button btn = new Button();
        btn.setGraphic(new FontIcon(iconLiteral));
        btn.getStyleClass().add("q-wbg-winbtn");
        btn.setTooltip(new Tooltip(tooltip));
        btn.setAccessibleText(tooltip);
        return btn;
    }

    // ======================================================================
    // Hardware selection
    // ======================================================================

    private Card createHardwareSection() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(6);

        modalityCombo = hardwareCombo();
        modalityCombo.setOnAction(e -> onModalityChanged());
        objectiveCombo = hardwareCombo();
        objectiveCombo.setOnAction(e -> onObjectiveChanged());
        detectorCombo = hardwareCombo();
        detectorCombo.setOnAction(e -> onDetectorChanged());
        addHardwareRow(grid, 0, "Modality", modalityCombo);
        addHardwareRow(grid, 1, "Objective", objectiveCombo);
        addHardwareRow(grid, 2, "Detector", detectorCombo);

        // Background profile: the set the Background Correction step reports on and that
        // Collect... fills. The step row shows the status, so the selector's own label is hidden.
        backgroundProfileSelector = new BackgroundProfileSelector(
                () -> {
                    var cfg = qupath.ext.qpsc.config.MicroscopeConfigManager.getInstanceIfAvailable();
                    return cfg == null ? null : cfg.getBackgroundBaseFolder();
                },
                this::refreshCalibrationStatuses);
        backgroundProfileSelector.setStatusVisible(false);
        backgroundProfileSelector.setLabelAbove(true);
        flatfieldSelector = new FlatfieldMethodSelector(this::refreshCalibrationStatuses);

        ColumnConstraints labelCol = new ColumnConstraints();
        labelCol.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints fieldCol = new ColumnConstraints();
        fieldCol.setHgrow(Priority.ALWAYS);
        fieldCol.setMinWidth(0);
        grid.getColumnConstraints().addAll(labelCol, fieldCol);

        Card section = new Card(
                "Hardware Configuration", "ion4-md-construct", grid, backgroundProfileSelector, flatfieldSelector);

        // Populate modalities
        populateModalities();

        return section;
    }

    /** A hardware combo that fills its column and shortens a long name rather than widening the wizard. */
    private static ComboBox<String> hardwareCombo() {
        ComboBox<String> combo = new ComboBox<>();
        combo.setMaxWidth(Double.MAX_VALUE);
        combo.setMinWidth(0);
        combo.setPrefWidth(160);
        return combo;
    }

    private static void addHardwareRow(GridPane grid, int row, String label, ComboBox<String> combo) {
        Label l = new Label(label);
        l.setMinWidth(Region.USE_PREF_SIZE);
        l.setLabelFor(combo);
        grid.add(l, 0, row);
        grid.add(combo, 1, row);
    }

    private void populateModalities() {
        Set<String> modalities = CalibrationChecker.getAvailableModalities();
        modalityCombo.setItems(FXCollections.observableArrayList(modalities));
        if (!modalities.isEmpty()) {
            // Initial value comes from the central state so the wizard agrees
            // with any other open dialog / the Live Viewer Camera tab.
            String fromState = qupath.ext.qpsc.state.ModalityState.getInstance().getModality();
            if (fromState != null && modalities.contains(fromState)) {
                modalityCombo.setValue(fromState);
            } else {
                modalityCombo.getSelectionModel().selectFirst();
            }
            onModalityChanged();
        }
        // External changes (Camera tab, Background Collection, etc.) keep this
        // combo in sync; rebuilding objectives + refreshing statuses happens
        // via the modalityCombo.setOnAction path.
        var state = qupath.ext.qpsc.state.ModalityState.getInstance();
        javafx.beans.value.ChangeListener<String> stateListener = (obs, oldV, newV) -> {
            if (newV != null
                    && !newV.equals(modalityCombo.getValue())
                    && modalityCombo.getItems().contains(newV)) {
                modalityCombo.setValue(newV);
            }
        };
        state.modalityProperty().addListener(stateListener);
        // Append (not replace) the existing setOnHidden handler so the
        // activeInstance cleanup at line ~231 still fires.
        wizardStage.addEventHandler(
                javafx.stage.WindowEvent.WINDOW_HIDDEN,
                ev -> state.modalityProperty().removeListener(stateListener));
    }

    private void onModalityChanged() {
        String modality = modalityCombo.getValue();
        if (modality == null) return;

        // Central state owns persistence + cross-dialog broadcast + hardware
        // driving via ModalityActuator. Idempotent on identity-set.
        qupath.ext.qpsc.state.ModalityState.getInstance().setModality(modality);

        Set<String> objectives = CalibrationChecker.getAvailableObjectives();
        objectiveCombo.setItems(FXCollections.observableArrayList(objectives));
        if (!objectives.isEmpty()) {
            // Use the unified ObjectiveSelector so the wizard agrees with
            // the AF Config Editor / Camera tab on which objective is
            // currently mounted. Priority: live MM pixel-size match ->
            // last-used pref -> first entry. The previous "config
            // objective_in_use" priority went stale whenever the user
            // swapped objectives without updating the YAML.
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = (configPath == null || configPath.isEmpty())
                    ? null
                    : MicroscopeConfigManager.getInstance(configPath);
            ObjectiveSelector.autoSelect(objectiveCombo, mgr);
            onObjectiveChanged();
            // External changes (Camera tab, etc.) keep this combo in sync.
            // Listener is installed once per dialog -- guard against repeat
            // installs across multiple onModalityChanged() invocations.
            installObjectiveStateListener();
        } else {
            objectiveCombo.getItems().clear();
            detectorCombo.getItems().clear();
            refreshCalibrationStatuses();
        }
    }

    private javafx.beans.value.ChangeListener<String> objectiveStateListener;

    private void installObjectiveStateListener() {
        if (objectiveStateListener != null) return;
        var state = qupath.ext.qpsc.state.ObjectiveState.getInstance();
        objectiveStateListener = (obs, oldV, newV) -> {
            if (newV != null
                    && !newV.equals(objectiveCombo.getValue())
                    && objectiveCombo.getItems().contains(newV)) {
                objectiveCombo.setValue(newV);
            }
        };
        state.objectiveProperty().addListener(objectiveStateListener);
        wizardStage.addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, ev -> {
            state.objectiveProperty().removeListener(objectiveStateListener);
            objectiveStateListener = null;
        });
    }

    private void onObjectiveChanged() {
        String modality = modalityCombo.getValue();
        String objective = objectiveCombo.getValue();
        if (modality == null || objective == null) return;

        // Central state owns objective persistence -- this also fans the value
        // out to any other open dialogs (no-op if equal).
        qupath.ext.qpsc.state.ObjectiveState.getInstance().setObjective(objective);

        Set<String> detectors = CalibrationChecker.getAvailableDetectors();
        detectorCombo.setItems(FXCollections.observableArrayList(detectors));
        if (!detectors.isEmpty()) {
            // Try to restore last-used detector
            String lastDetector = PersistentPreferences.getLastDetector();
            if (!lastDetector.isEmpty() && detectors.contains(lastDetector)) {
                detectorCombo.setValue(lastDetector);
            } else {
                detectorCombo.getSelectionModel().selectFirst();
            }
        }
        refreshCalibrationStatuses();
    }

    private void onDetectorChanged() {
        String detector = detectorCombo.getValue();
        if (detector != null) {
            PersistentPreferences.setLastDetector(detector);
        }
        refreshCalibrationStatuses();
    }

    private String getSelectedModality() {
        return modalityCombo.getValue();
    }

    private String getSelectedObjective() {
        return objectiveCombo.getValue();
    }

    private String getSelectedDetector() {
        return detectorCombo.getValue();
    }

    /**
     * Read the current objective from microscope config (microscope.objective_in_use).
     * Returns null if not configured or unavailable.
     */
    private String getConfigObjectiveInUse() {
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
            String objective = mgr.getString("microscope", "objective_in_use");
            return (objective != null && !objective.isEmpty()) ? objective : null;
        } catch (Exception e) {
            logger.debug("Could not read objective_in_use from config", e);
            return null;
        }
    }

    // ======================================================================
    // Step rows
    // ======================================================================

    /**
     * One prerequisite row's status widgets.
     *
     * <p>The status box holds one line PER reported status, because some steps report several
     * independent things. Background correction is checked per white-balance mode, and with
     * per-angle valid and simple stale, a single indicator has to pick one state for two
     * different answers -- it went amber, and the operator could not tell that the mode they
     * were about to use was fine. So the row carries one icon and one colored line per reported
     * status, and steps that report a single status simply get one line.
     */
    private static class StepRow {
        final int index;
        final VBox statusBox;
        final Button actionButton;

        /**
         * The roll-up of this row's statuses, for the questions that are genuinely
         * single-valued. Held as the status itself rather than recovered from how a status is
         * drawn, which is how "is the server connected" used to be answered -- a boolean
         * round-tripped through a color, silently wrong the moment a shade changed.
         */
        Status worstStatus = Status.NOT_APPLICABLE;

        StepRow(int index, VBox statusBox, Button actionButton) {
            this.index = index;
            this.statusBox = statusBox;
            this.actionButton = actionButton;
        }
    }

    private HBox createStepRow(
            int index, String iconLiteral, String title, String description, String buttonText, Runnable action) {
        HBox row = new HBox();
        row.getStyleClass().add("q-wbg-step");

        // Icon disc
        FontIcon icon = new FontIcon(iconLiteral);
        icon.getStyleClass().add("q-icon-md");
        StackPane iconPane = new StackPane(icon);
        iconPane.getStyleClass().add("q-disc");
        iconPane.setMinSize(32, 32);
        iconPane.setMaxSize(32, 32);

        // Text: title, description, then one line per status
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("q-wbg-step-title");
        titleLabel.setWrapText(true);
        titleLabel.setMinHeight(Region.USE_PREF_SIZE);

        Label descLabel = new Label(description);
        descLabel.getStyleClass().add("q-wbg-step-desc");
        descLabel.setWrapText(true);
        descLabel.setMinHeight(Region.USE_PREF_SIZE);

        VBox statusBox = new VBox(2);
        statusBox.setPadding(new Insets(2, 0, 0, 0));
        statusBox.getChildren().add(statusLine(Status.NOT_APPLICABLE, "Checking..."));

        VBox textBox = new VBox(1, titleLabel, descLabel, statusBox);
        textBox.setMinWidth(0);
        HBox.setHgrow(textBox, Priority.ALWAYS);

        // Action button
        Button btn = new Button(buttonText);
        btn.setMinWidth(Region.USE_PREF_SIZE);
        btn.setOnAction(e -> action.run());

        row.getChildren().addAll(iconPane, textBox, btn);

        StepRow stepRow = new StepRow(index, statusBox, btn);
        stepRows.add(stepRow);

        return row;
    }

    /** One status line: an icon whose shape tells the state, and the words in the state's color. */
    private static HBox statusLine(Status status, String text) {
        FontIcon icon = new FontIcon();
        showStatusIcon(icon, status);
        Label label = new Label(text);
        label.getStyleClass().addAll("q-wbg-status", statusTextClass(status));
        label.setWrapText(true);
        label.setMinWidth(0);
        label.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(label, Priority.ALWAYS);
        HBox line = new HBox(5, icon, label);
        line.setAlignment(Pos.TOP_LEFT);
        return line;
    }

    /** Sets a status icon's shape and color class for one status. */
    private static void showStatusIcon(FontIcon icon, Status status) {
        icon.setIconLiteral(
                switch (status) {
                    case READY -> "ion4-md-checkmark-circle";
                    case WARNING -> "ion4-md-alert";
                    case NOT_READY -> "ion4-md-close-circle";
                    case NOT_APPLICABLE -> "ion4-md-remove-circle";
                });
        icon.getStyleClass().removeAll("q-ok-icon", "q-warn-icon", "q-err-icon");
        if (!icon.getStyleClass().contains("q-icon-sm")) {
            icon.getStyleClass().add("q-icon-sm");
        }
        switch (status) {
            case READY -> icon.getStyleClass().add("q-ok-icon");
            case WARNING -> icon.getStyleClass().add("q-warn-icon");
            case NOT_READY -> icon.getStyleClass().add("q-err-icon");
            case NOT_APPLICABLE -> {
                // the default icon color (secondary text)
            }
        }
    }

    /** Text color class for one status (qpsc.css). */
    private static String statusTextClass(Status status) {
        return switch (status) {
            case READY -> "q-wbg-ok-text";
            case WARNING -> "q-wbg-warn-text";
            case NOT_READY -> "q-wbg-err-text";
            case NOT_APPLICABLE -> "q-wbg-na-text";
        };
    }

    private void updateStepStatus(int stepIndex, StepStatus status) {
        updateStepStatus(
                stepIndex,
                java.util.List.of(new CalibrationChecker.ModeStatus(null, status.status(), status.message())));
    }

    /**
     * Renders one step row from a list of INDEPENDENT statuses, each with its own icon and its
     * own text color.
     *
     * <p>The list is what a step actually reports. Background correction reports one entry per
     * white-balance mode, and those entries disagree in the case that matters: per-angle valid,
     * simple stale. Rolling that into one state hides the half the operator needs -- so each
     * gets its own line, and the text names the mode ("Per-angle: valid") rather than describing
     * a combined state that is true of neither.
     *
     * <p>Two things are still necessarily single-valued, and both take the WORST status in the
     * list: the collapsed pill (one icon per step by construction) and whether the row's
     * action button is enabled. Both mean "does this step want attention", which is a question
     * about the step as a whole, so a roll-up is the right answer there.
     */
    private void updateStepStatus(int stepIndex, java.util.List<CalibrationChecker.ModeStatus> parts) {
        if (stepIndex < 0 || stepIndex >= stepRows.size()) return;
        if (parts == null || parts.isEmpty()) return;

        StepRow row = stepRows.get(stepIndex);

        Platform.runLater(() -> {
            row.statusBox.getChildren().clear();
            for (CalibrationChecker.ModeStatus part : parts) {
                String text = (part.label() == null) ? part.message() : part.label() + ": " + part.message();
                row.statusBox.getChildren().add(statusLine(part.status(), text));
            }

            Status worst = worstOf(parts);
            row.worstStatus = worst;
            row.actionButton.setDisable(worst == Status.NOT_APPLICABLE);

            // Mirror to the collapsed pill -- one icon per step, so it shows the worst.
            if (stepIndex < pillIcons.length && pillIcons[stepIndex] != null) {
                showStatusIcon(pillIcons[stepIndex], worst);
            }

            updateAcquireButtons();
            resizeToContent();
        });
    }

    /**
     * Fits the window to the expanded content again. A transparent stage keeps the size it was
     * shown at, and a status that gains a line, or a modality name that moves the chip onto a
     * second line, would otherwise be cut off at the bottom.
     */
    private void resizeToContent() {
        if (!collapsed && wizardStage != null && wizardStage.isShowing()) {
            wizardStage.sizeToScene();
        }
    }

    /**
     * The status a single-valued control should show for a multi-status step: the one most
     * in need of attention. NOT_APPLICABLE only wins when EVERY part is inapplicable -- one
     * usable mode alongside an inapplicable one is a usable step, and greying out its button
     * would stop the operator fixing the mode that is not.
     */
    private static Status worstOf(java.util.List<CalibrationChecker.ModeStatus> parts) {
        Status worst = null;
        for (CalibrationChecker.ModeStatus part : parts) {
            if (worst == null || rank(part.status()) > rank(worst)) {
                worst = part.status();
            }
        }
        return worst == null ? Status.NOT_APPLICABLE : worst;
    }

    private static int rank(Status status) {
        return switch (status) {
            case NOT_APPLICABLE -> 0;
            case READY -> 1;
            case WARNING -> 2;
            case NOT_READY -> 3;
        };
    }

    // ======================================================================
    // Autofocus override
    // ======================================================================

    private VBox createAutofocusOverrideSection() {
        // Status on its own line, buttons and the warning below it: on one line the status
        // was cut to "Autofocus: enabled (set in ..." once Cancel and the warning appeared.
        VBox section = new VBox(6);
        section.setPadding(new Insets(4, 0, 0, 0));
        section.setAlignment(Pos.CENTER_LEFT);

        // Read-only autofocus status. Toggling autofocus on/off is done in
        // Preferences > QuPath SCope > "Disable All Autofocus (Danger)" -- the
        // single source of truth. The label tracks the preference
        // live so it reflects changes made in the Preferences pane while the
        // wizard is open.
        autofocusStatusLabel = new Label();
        autofocusStatusLabel.setTooltip(new Tooltip("Autofocus on/off is controlled in Preferences > QuPath SCope >\n"
                + "'Disable All Autofocus (Danger)'. When disabled, focus drift is NOT\n"
                + "corrected during acquisition."));
        updateAutofocusStatusLabel();
        autofocusStatusListener = (obs, oldVal, newVal) -> updateAutofocusStatusLabel();
        QPPreferenceDialog.disableAllAutofocusProperty().addListener(autofocusStatusListener);

        Button validateAfButton = new Button("Validate AF");
        validateAfButton.setTooltip(new Tooltip("Test autofocus on current tissue position.\n\n"
                + "HOW TO USE:\n"
                + "  1. Navigate to tissue using the Live Viewer\n"
                + "  2. Manually focus on the tissue (scroll Z until sharp)\n"
                + "  3. Click this button\n\n"
                + "THE TEST:\n"
                + "  Phase 1: Sweep autofocus from your focused position\n"
                + "  Phase 2: Defocus 80%, then full autofocus recovery\n"
                + "  Results show pass/fail for each phase.\n\n"
                + "TO CHANGE SETTINGS:\n"
                + "  Extensions > QP Scope > Autofocus Configuration Editor\n"
                + "  Adjust search range, step count, or score metric there."));
        Label afWarningLabel = new Label();
        afWarningLabel.getStyleClass().addAll("q-err-text", "q-wbg-strong");
        afWarningLabel.setVisible(false);
        afWarningLabel.setManaged(false);

        // Blink animation for the warning
        javafx.animation.Timeline blinkTimeline = new javafx.animation.Timeline(
                new javafx.animation.KeyFrame(
                        javafx.util.Duration.millis(700), e2 -> afWarningLabel.setVisible(!afWarningLabel.isVisible())),
                new javafx.animation.KeyFrame(
                        javafx.util.Duration.millis(1400),
                        e2 -> afWarningLabel.setVisible(!afWarningLabel.isVisible())));
        blinkTimeline.setCycleCount(javafx.animation.Animation.INDEFINITE);

        // Shown only while a validation runs: sends ABORTAF, which stops the test between Z
        // steps; the server returns Z to where the test started.
        Button cancelAfButton = new Button("Cancel");
        cancelAfButton.setTooltip(new Tooltip("Stop the autofocus validation. Z returns to where it started."));
        cancelAfButton.setVisible(false);
        cancelAfButton.setManaged(false);
        cancelAfButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        cancelAfButton.setOnAction(e -> cancelAutofocusValidation(cancelAfButton));

        validateAfButton.setOnAction(e -> {
            afWarningLabel.setText("Do not interact with the microscope stage position");
            afWarningLabel.setVisible(true);
            afWarningLabel.setManaged(true);
            blinkTimeline.play();
            runAutofocusValidation(validateAfButton, cancelAfButton, afWarningLabel, blinkTimeline);
        });

        javafx.scene.layout.HBox afButtonRow = buttonWithWarningRow(validateAfButton, afWarningLabel);
        afButtonRow.getChildren().add(1, cancelAfButton);

        autofocusStatusLabel.setWrapText(true);
        autofocusStatusLabel.setMinHeight(Region.USE_PREF_SIZE);
        section.getChildren().addAll(autofocusStatusLabel, afButtonRow);
        return section;
    }

    /**
     * A button with a warning beside it. The warning takes the rest of the row and wraps, and
     * the button keeps its full width; otherwise a narrow wizard clipped the autofocus
     * warning to "Do not interact with the..." with no way to read the rest.
     */
    static javafx.scene.layout.HBox buttonWithWarningRow(Button button, Label warning) {
        warning.setWrapText(true);
        warning.setMinWidth(0);
        warning.setMaxWidth(Double.MAX_VALUE);
        // Without this a wrapped label still shrinks to one ellipsized line when its parent is short.
        warning.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        button.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        javafx.scene.layout.HBox row = new javafx.scene.layout.HBox(10, button, warning);
        javafx.scene.layout.HBox.setHgrow(warning, javafx.scene.layout.Priority.ALWAYS);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        return row;
    }

    private void runAutofocusValidation(
            Button button, Button cancelButton, Label warningLabel, javafx.animation.Timeline blinkTimeline) {
        try {
            if (!MicroscopeController.getInstance().isConnected()) {
                blinkTimeline.stop();
                warningLabel.setVisible(false);
                warningLabel.setManaged(false);
                UserErrors.show(logger, "Connection Required", "Connect to the microscope server first.");
                return;
            }

            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath == null) {
                blinkTimeline.stop();
                warningLabel.setVisible(false);
                warningLabel.setManaged(false);
                UserErrors.show(logger, "Configuration Error", "No microscope configuration file set.");
                return;
            }

            // Get current objective from wizard selection
            String objective = getSelectedObjective();
            if (objective == null || objective.isEmpty()) {
                blinkTimeline.stop();
                warningLabel.setVisible(false);
                warningLabel.setManaged(false);
                UserErrors.show(logger, "Selection Required", "Select an objective in the wizard first.");
                return;
            }

            String testOutputPath =
                    new java.io.File(configPath).getParent() + java.io.File.separator + "autofocus_tests";

            button.setDisable(true);
            button.setText("Testing...");
            cancelButton.setText("Cancel");
            cancelButton.setDisable(false);
            cancelButton.setVisible(true);
            cancelButton.setManaged(true);

            // Puts the row back the way it was; runs on the FX thread whatever the outcome.
            Runnable endValidation = () -> {
                blinkTimeline.stop();
                warningLabel.setVisible(false);
                warningLabel.setManaged(false);
                cancelButton.setVisible(false);
                cancelButton.setManaged(false);
                button.setDisable(false);
                button.setText("Validate AF");
            };

            java.util.concurrent.CompletableFuture.runAsync(() -> {
                        // Stop live viewing -- AF validation moves Z and snaps images
                        MicroscopeController mc = MicroscopeController.getInstance();
                        MicroscopeController.LiveViewState liveState = mc.stopAllLiveViewing();
                        try {
                            var socketClient = mc.getSocketClient();
                            var result = socketClient.testAutofocusValidation(configPath, testOutputPath, objective);

                            javafx.application.Platform.runLater(() -> {
                                endValidation.run();
                                if ("true".equals(result.get("cancelled"))) {
                                    logger.info("Autofocus validation canceled: {}", result.get("message"));
                                    qupath.fx.dialogs.Dialogs.showInfoNotification(
                                            "Autofocus Validation", "Canceled. Z is back where the test started.");
                                } else {
                                    qupath.ext.qpsc.controller.AutofocusEditorWorkflow.showValidationResultStatic(
                                            result);
                                }
                            });
                        } catch (Exception ex) {
                            logger.error("Autofocus validation failed", ex);
                            javafx.application.Platform.runLater(() -> {
                                endValidation.run();
                                UserErrors.show(
                                        logger,
                                        "Autofocus Validation Failed",
                                        "Error: " + ex.getMessage()
                                                + "\n\nMake sure you are focused on tissue before testing.");
                            });
                        } finally {
                            mc.restoreLiveViewState(liveState);
                        }
                    })
                    .exceptionally(ex -> {
                        javafx.application.Platform.runLater(endValidation);
                        return null;
                    });
        } catch (Exception ex) {
            UserErrors.show(logger, "Error", "Failed to start validation: " + ex.getMessage());
        }
    }

    /**
     * Asks the server to stop the running validation. ABORTAF goes out on the auxiliary
     * socket because the test holds the primary one until it returns.
     */
    private void cancelAutofocusValidation(Button cancelButton) {
        cancelButton.setDisable(true);
        cancelButton.setText("Canceling...");
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                MicroscopeController.getInstance().getSocketClient().abortStreamingFocus();
            } catch (Exception ex) {
                javafx.application.Platform.runLater(() -> {
                    cancelButton.setDisable(false);
                    cancelButton.setText("Cancel");
                    UserErrors.show(logger, "Autofocus Validation", "Could not send the cancel: " + ex.getMessage());
                });
            }
        });
    }

    private void updateAutofocusStatusLabel() {
        if (autofocusStatusLabel == null) {
            return;
        }
        if (QPPreferenceDialog.getDisableAllAutofocus()) {
            autofocusStatusLabel.setText("Autofocus: DISABLED (set in Preferences > QuPath SCope)");
            if (!autofocusStatusLabel.getStyleClass().contains("q-wbg-warn-text")) {
                autofocusStatusLabel.getStyleClass().addAll("q-wbg-warn-text", "q-wbg-strong");
            }
        } else {
            autofocusStatusLabel.setText("Autofocus: enabled (set in Preferences > QuPath SCope)");
            autofocusStatusLabel.getStyleClass().removeAll("q-wbg-warn-text", "q-wbg-strong");
        }
    }

    // ======================================================================
    // Acquire section
    // ======================================================================

    private VBox createAcquireSection() {
        Label heading = new Label("Start Acquisition");
        heading.getStyleClass().add("q-section-label");

        boundedButton = createAcquireButton(
                AcquireIcons.boundingBox(), "Bounded\nAcquisition", BOUNDED_DESCRIPTION, this::onBoundedAcquisition);

        existingImageButton = createAcquireButton(
                AcquireIcons.tissue(),
                "Existing Image\nAcquisition",
                EXISTING_IMAGE_DESCRIPTION,
                this::onExistingImageAcquisition);

        HBox tiles = new HBox(12, boundedButton, existingImageButton);
        return new VBox(8, heading, tiles);
    }

    private static final String BOUNDED_DESCRIPTION =
            "Acquire a rectangular region of the stage, given by its stage coordinates.";
    private static final String EXISTING_IMAGE_DESCRIPTION =
            "Acquire the annotated tissue regions of the image open in QuPath.";

    /**
     * A large acquire tile: an icon of what it acquires, a short title, and the longer
     * description as its tooltip.
     */
    private Button createAcquireButton(Node icon, String title, String description, Runnable action) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("q-wbg-acquire-title");
        titleLabel.setAlignment(Pos.CENTER);
        titleLabel.setWrapText(true);
        titleLabel.setMaxWidth(Double.MAX_VALUE);
        titleLabel.setMinHeight(Region.USE_PREF_SIZE);

        VBox content = new VBox(6, icon, titleLabel);
        content.setAlignment(Pos.CENTER);
        content.setMaxWidth(Double.MAX_VALUE);

        Button btn = new Button();
        btn.getStyleClass().add("q-wbg-acquire");
        btn.setGraphic(content);
        btn.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        btn.setMaxWidth(Double.MAX_VALUE);
        btn.setMinWidth(0);
        HBox.setHgrow(btn, Priority.ALWAYS);
        btn.setPrefHeight(88);
        btn.setMinHeight(Region.USE_PREF_SIZE);

        btn.setOnAction(e -> action.run());
        btn.setTooltip(new Tooltip(description));
        btn.setAccessibleText(title.replace('\n', ' ') + ". " + description);

        return btn;
    }

    private void updateAcquireButtons() {
        boolean connected = false;
        for (StepRow row : stepRows) {
            if (row.index == STEP_CONNECTION) {
                connected = row.worstStatus == Status.READY;
                break;
            }
        }

        // Bounded Acquisition: only needs server connection
        boundedButton.setDisable(!connected);

        // Existing Image: needs server connection AND an open image
        QuPathGUI gui = QuPathGUI.getInstance();
        boolean hasImage = gui != null && gui.getImageData() != null;
        existingImageButton.setDisable(!connected || !hasImage);

        // Update the existing image button tooltip to explain why it's disabled
        if (!hasImage && connected) {
            existingImageButton.setTooltip(
                    new Tooltip(EXISTING_IMAGE_DESCRIPTION + "\nOpen an image in QuPath first."));
        } else {
            existingImageButton.setTooltip(new Tooltip(EXISTING_IMAGE_DESCRIPTION));
        }
    }

    // ======================================================================
    // Bottom bar
    // ======================================================================

    private HBox createBottomBar() {
        HBox bar = new HBox();
        bar.getStyleClass().add("q-actions");

        Button refreshBtn = new Button("Refresh All");
        refreshBtn.setOnAction(e -> refreshAllStatuses());

        Button closeBtn = new Button("Close");
        closeBtn.setOnAction(e -> wizardStage.close());

        bar.getChildren().addAll(refreshBtn, closeBtn);
        return bar;
    }
    // ======================================================================
    // Status refresh
    // ======================================================================

    private void refreshAllStatuses() {
        CompletableFuture.runAsync(() -> {
            updateStepStatus(STEP_CONNECTION, CalibrationChecker.checkServerConnection());
        });
        refreshCalibrationStatuses();
    }

    private void refreshCalibrationStatuses() {
        if (backgroundProfileSelector != null) {
            backgroundProfileSelector.refreshProfiles();
        }
        String modality = getSelectedModality();
        String objective = getSelectedObjective();
        String detector = getSelectedDetector();
        if (flatfieldSelector != null) {
            flatfieldSelector.refresh(modality, detector);
        }

        CompletableFuture.runAsync(() -> {
            var wbByMode = CalibrationChecker.checkWhiteBalanceByMode(modality, objective, detector);
            if (wbByMode.isEmpty()) {
                updateStepStatus(
                        STEP_WHITE_BALANCE, CalibrationChecker.checkWhiteBalance(modality, objective, detector));
            } else {
                updateStepStatus(STEP_WHITE_BALANCE, wbByMode);
            }
            // Background correction is checked per white-balance mode, and the modes disagree
            // in exactly the case that matters -- per-angle valid, simple stale. Show each mode
            // its own dot and color rather than one amber row that is true of neither. An
            // empty breakdown means the split does not apply here (monochrome camera,
            // per-channel modality); the aggregate is the honest answer then.
            var byMode = CalibrationChecker.checkBackgroundsByMode(modality, objective, detector);
            if (byMode.isEmpty()) {
                updateStepStatus(
                        STEP_BACKGROUND, CalibrationChecker.checkBackgroundCorrection(modality, objective, detector));
            } else {
                updateStepStatus(STEP_BACKGROUND, byMode);
            }
            updateStepStatus(STEP_ALIGNMENT, CalibrationChecker.checkAlignment());
        });
    }

    // ======================================================================
    // Action handlers
    // ======================================================================

    private void onConnect() {
        try {
            if (MicroscopeController.getInstance().isConnected()) {
                refreshAllStatuses();
                return;
            }
            MicroscopeController.getInstance().userTriggeredConnect();
            refreshAllStatuses();
        } catch (IOException e) {
            logger.error("Failed to connect to microscope server", e);
            updateStepStatus(STEP_CONNECTION, new StepStatus(Status.NOT_READY, "Connection failed: " + e.getMessage()));
        }
    }

    /**
     * Re-assert the Wizard's current combo-box selections as the authoritative
     * global preference state immediately before launching a sub-workflow.
     *
     * Sub-dialogs (WhiteBalanceDialog, BackgroundCollectionController, etc.)
     * read `ModalityState` / `ObjectiveState` / `PersistentPreferences.getLastDetector()`
     * at init time to pre-select their own combo boxes. Between the moment the
     * user opens the Wizard and the moment they click a sub-workflow button,
     * something else (Live Viewer "Refresh from MM", another dialog's submit, a
     * stale shadow preference) may have written a different value into those
     * globals.
     *
     * The Wizard's own combo values are the user's *current stated intent*.
     * Reasserting them here guarantees that whatever the Wizard is showing is
     * what the downstream dialog sees. This is the single load-bearing line
     * that keeps the Wizard -> WB -> Background -> Acquire chain consistent.
     *
     * This defends against a stale shadow preference in WhiteBalanceDialog silently overriding the
     * Wizard's selection, which would save calibration exposures under the wrong objective slot.
     */
    private void syncWizardSelectionToPreferences() {
        String modality = getSelectedModality();
        String objective = getSelectedObjective();
        String detector = getSelectedDetector();
        if (modality != null && !modality.isEmpty()) {
            // Central state owns modality persistence -- this also fans the
            // value out to any other open dialogs (no-op if equal).
            qupath.ext.qpsc.state.ModalityState.getInstance().setModality(modality);
        }
        if (objective != null && !objective.isEmpty()) {
            // Central state owns objective persistence + cross-dialog broadcast.
            qupath.ext.qpsc.state.ObjectiveState.getInstance().setObjective(objective);
        }
        if (detector != null && !detector.isEmpty()) {
            PersistentPreferences.setLastDetector(detector);
        }
        logger.info(
                "Wizard asserting selection to preferences before sub-workflow launch: "
                        + "modality='{}', objective='{}', detector='{}'",
                modality,
                objective,
                detector);
    }

    private void onWhiteBalance() {
        syncWizardSelectionToPreferences();
        try {
            QPScopeController.getInstance().startWorkflow("whiteBalance");
        } catch (IOException e) {
            logger.error("Failed to launch white balance workflow", e);
        }
    }

    private void onBackgroundCollection() {
        syncWizardSelectionToPreferences();
        try {
            QPScopeController.getInstance().startWorkflow("backgroundCollection");
        } catch (IOException e) {
            logger.error("Failed to launch background collection workflow", e);
        }
    }

    private void onAlignment() {
        syncWizardSelectionToPreferences();
        try {
            QPScopeController.getInstance().startWorkflow("microscopeAlignment");
        } catch (IOException e) {
            logger.error("Failed to launch microscope alignment workflow", e);
        }
    }

    private void onBoundedAcquisition() {
        if (!confirmCalibrationStatus(false)) return;
        syncWizardSelectionToPreferences();
        try {
            QPScopeController.getInstance().startWorkflow("boundedAcquisition");
        } catch (IOException e) {
            logger.error("Failed to launch bounded acquisition", e);
        }
    }

    private void onExistingImageAcquisition() {
        if (!confirmCalibrationStatus(true)) return;
        syncWizardSelectionToPreferences();
        try {
            QPScopeController.getInstance().startWorkflow("existingImage");
        } catch (IOException e) {
            logger.error("Failed to launch existing image acquisition", e);
        }
    }

    /**
     * Checks current calibration status and warns the user before acquisition
     * if any steps are not READY. Returns true to proceed, false to cancel.
     */
    private boolean confirmCalibrationStatus(boolean needsAlignment) {
        String modality = modalityCombo.getValue();
        String objective = objectiveCombo.getValue();
        String detector = detectorCombo.getValue();

        List<String> warnings = new ArrayList<>();

        // Check server connection
        StepStatus connStatus = CalibrationChecker.checkServerConnection();
        if (connStatus.status() == Status.NOT_READY) {
            warnings.add("Server: " + connStatus.message());
        }

        // Live MM-vs-wizard validation: if the server is reachable, confirm the wizard's
        // objective/detector match what MicroManager actually reports (pixel size + sensor
        // ROI). A mismatch here is a hard block -- proceeding plans tiles at the wrong FOV
        // and silently mis-samples every captured tile. The checks short-circuit cleanly
        // when MM is not connected, so they are safe to call before the warnings dialog.
        // QPScopeChecks shows its own diagnostic dialog (parented to wizardStage so it
        // surfaces over the always-on-top wizard), so we return immediately on false.
        if (connStatus.status() != Status.NOT_READY) {
            try {
                String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
                double configPixelSize = configManager.getPixelSize(objective, detector);
                if (!QPScopeChecks.validateObjectivePixelSize(
                        objective, detector, modality, configPixelSize, wizardStage)) {
                    return false;
                }
                if (!QPScopeChecks.validateCameraRoi(detector, wizardStage)) {
                    return false;
                }
            } catch (Exception e) {
                logger.warn("Could not validate MM state against wizard selection: {}", e.getMessage());
                // Non-fatal at wizard time -- the workflow's pre-acquisition gate is a backstop.
            }
        }

        // White balance and backgrounds are NOT checked here. They depend on the white
        // balance mode, which the acquisition dialog chooses next, and a roll-up of every
        // mode warned operators about modes they were not using. The acquisition checks the
        // chosen mode once it is known (BackgroundIlluminationCheck.checkChosenWbModeAndWarn).

        // Alignment matters only when acquiring from an existing image.
        if (needsAlignment) {
            StepStatus alignStatus = CalibrationChecker.checkAlignment();
            if (alignStatus.status() == Status.NOT_READY) {
                warnings.add("Alignment: " + alignStatus.message());
            }
        }

        if (warnings.isEmpty()) {
            return true;
        }

        // Server not connected is a hard block
        if (connStatus.status() == Status.NOT_READY) {
            Alert alert = new Alert(Alert.AlertType.ERROR);
            alert.setTitle("Cannot Start Acquisition");
            alert.setHeaderText("Microscope server is not connected");
            alert.setContentText(connStatus.message());
            // Wizard is always-on-top; helper parents + raises the alert.
            UserErrors.logAlert(logger, alert);
            UIFunctions.showAlertOverParent(alert, wizardStage);
            return false;
        }

        // Other issues get a warning with proceed/cancel
        StringBuilder msg = new StringBuilder();
        msg.append("The following steps are not ready:\n\n");
        for (String w : warnings) {
            msg.append("  - ").append(w).append("\n");
        }
        msg.append("\nAcquiring from an existing image uses the alignment between that image ");
        msg.append("and the stage.\n\n");
        msg.append("Proceed anyway?");

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle("Alignment Warning");
        alert.setHeaderText("Microscope alignment is not ready");
        alert.getButtonTypes().setAll(ButtonType.YES, ButtonType.CANCEL);

        // Default Alert width truncates the wrapped content past the
        // "may produce" line. Match the sizing UIFunctions.notifyUserOfError
        // uses so the multi-line warning fits without clipping.
        alert.getDialogPane().setMinWidth(500);
        alert.getDialogPane().setPrefWidth(600);
        UIFunctions.setWrappedContent(alert, msg.toString(), 550);

        // Wizard is always-on-top; helper parents + raises the alert.
        var result = UIFunctions.showAlertOverParent(alert, wizardStage);
        if (result.isPresent() && result.get() == ButtonType.YES) {
            logger.warn("User proceeding with calibration warnings: {}", warnings);
            return true;
        }
        logger.info("User canceled acquisition due to calibration warnings");
        return false;
    }
}
