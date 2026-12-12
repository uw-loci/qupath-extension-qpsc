package qupath.ext.qpsc.ui.stagemap;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.config.YamlMaps;
import qupath.ext.qpsc.geometry.GreenBoxDetector;
import qupath.ext.qpsc.geometry.LightPathModel;
import qupath.ext.qpsc.geometry.MacroImageUtility;
import qupath.ext.qpsc.geometry.MacroOverlayPlacement;
import qupath.ext.qpsc.geometry.StageImageTransform;
import qupath.ext.qpsc.geometry.StagePolarity;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.ThemeColors;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.ext.qpsc.utilities.DocumentationHelper;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/**
 * Floating window displaying a visual map of the microscope stage.
 * <p>
 * Features:
 * <ul>
 *   <li>Non-modal window that stays above QuPath main window but allows dialogs on top</li>
 *   <li>Real-time crosshair showing current objective position</li>
 *   <li>Camera FOV rectangle display</li>
 *   <li>Switchable insert configurations (single slide, multi-slide)</li>
 *   <li>Double-click navigation with safety confirmation</li>
 * </ul>
 * <p>
 * Uses a singleton pattern to ensure only one window instance exists.
 * The window is owned by the QuPath main window, ensuring it stays visible above
 * the main window while allowing modal dialogs to appear on top when needed.
 */
public class StageMapWindow {

    private static final Logger logger = LoggerFactory.getLogger(StageMapWindow.class);

    // ========== Singleton ==========
    // volatile: read from background threads as well as the FX thread.
    private static volatile StageMapWindow instance;

    // ========== Window Components ==========
    private Stage stage;
    private StageMapCanvas canvas;
    private ComboBox<StageInsert> insertComboBox;
    /**
     * Source-microscope dropdown. Lists distinct source scanners that have a saved alignment
     * preset for the current target microscope. The selected source is what drives macro overlay
     * positioning and Apply-Flips orientation; we look up the most-recent matching preset under
     * the hood and store it in {@link #activePreset}.
     */
    private ComboBox<String> sourceComboBox;
    /** Active preset resolved from {sourceComboBox value, current target microscope}. */
    private AffineTransformManager.TransformPreset activePreset;
    /** Suppresses side effects (metadata write, persistent pref) when setting source programmatically. */
    private boolean suppressSourceSelectionWrite = false;

    private boolean suppressFlipCheckboxListener = false;
    /** Apply Flips checkbox -- promoted to a field so init/source-change paths can sync its state. */
    private CheckBox applyFlipsCheckbox;

    private ComboBox<String> insertCombo;

    // Orientation display factors seeded from the YAML light_path block. The Stage Map only lets the
    // operator toggle the slide-180 rotation (svSlideInsertion) -- the run-to-run variable. Stage View
    // = slideRotationFlipFlags(insertion) only; scope type and optical flip are set-once per-microscope
    // properties edited in Utilities (LightPathSetupDialog), not here. svOpticalFlip is still read
    // because it feeds Camera View (camera XOR optical), but it is not editable from this window.
    private String svSlideInsertion;
    private String svOpticalFlip;

    private Label positionLabel;
    private Label targetLabel;
    private Label statusLabel;
    private Label movementWarningLabel;
    /** Shown when the macro and the slide outline disagree about where the slide is. */
    private Label slideFrameWarningLabel;
    /** The last uncovered margin warned about, mm, so a resize does not log it again. */
    private long lastSlideFrameWarningMm = 0;

    /** A slide image leaving this much of the outline uncovered (um) is treated as misplaced. */
    static final double SLIDE_FRAME_WARNING_UM = 5000;

    // ========== State ==========
    private ScheduledExecutorService positionPoller;
    private volatile boolean isPolling = false;
    private volatile boolean dialogShowing = false; // Pause updates while dialogs are shown
    private volatile int consecutiveErrors = 0; // Track polling failures
    static final int MAX_CONSECUTIVE_ERRORS = 10; // Slow polling down after this many errors
    private static boolean movementWarningShownThisSession = false;
    // Once-per-session acknowledgement for clicking past the imaging well into
    // the surrounding dish body (inserts that declare an outer outline, e.g. a
    // 35mm petri dish around a 14/20mm well). Moving here is legitimate -- it is
    // needed to calibrate the well edge -- so we caution once, then allow it.
    private static boolean outsideApertureWarningShownThisSession = false;

    // ========== Macro Overlay State ==========
    private CheckBox macroOverlayCheckbox;
    private CheckBox showAcquisitionsCheckbox;
    /** Per-image visibility dropdown (one CheckMenuItem per loaded acquisition). */
    private MenuButton acquisitionVisibilityMenu;

    private BufferedImage currentMacroImage = null;
    private AffineTransform currentMacroTransform = null;
    /**
     * Stage um that refinements have moved this slide since its alignment was made, or null.
     * The overlay is placed from the scanner preset, which knows nothing of this slide; this is
     * what lines it up with where the slide was measured to be.
     */
    /** Where this slide's own alignment puts its image center, stage um; null without one. */
    private double[] currentMacroSlideCentreUm = null;
    /** Timestamp of the alignment that placed {@link #currentMacroSlideCentreUm}; null without one. */
    private String currentMacroAlignmentDate = null;
    /** Center of this slide's green box on the displayed macro, macro px; null if not found. */
    private double[] currentMacroGreenBoxCentre = null;

    private String currentMacroSampleName = null;
    private String currentMacroScannerName = null;
    /** Which side of the scanner's macro the label is on ({@code macro.label_side}); Ocus40 = right. */
    private boolean macroLabelOnRight = false;
    /** The macro's baseline sign {sX, sY} the last time the overlay was placed; null before that. */
    private double[] lastMacroSign = null;
    // Anchor metadata from the active preset (NaN for presets without anchors, in which
    // case StageMapCanvas falls back to its 4-corner / config-offset paths).
    private double currentMacroAnchorMacroX = Double.NaN;
    private double currentMacroAnchorMacroY = Double.NaN;
    private double currentMacroAnchorStageX = Double.NaN;
    private double currentMacroAnchorStageY = Double.NaN;
    private double currentMacroPresetPixelSizeUm = Double.NaN;
    private ChangeListener<ImageData<?>> imageChangeListener = null;

    // ========== Configuration ==========
    // Poll interval for position updates - lower = more responsive but more network traffic
    // 200ms provides smooth tracking without overwhelming the socket connection
    private static final long POLL_INTERVAL_MS = 200;
    private static final double WINDOW_WIDTH = 680;
    private static final double WINDOW_HEIGHT = 400;
    private static final double CANVAS_WIDTH = 600;
    private static final double CANVAS_HEIGHT = 260;

    private StageMapWindow() {
        buildUI();
        loadInsertConfigurations();
        loadOverviewImage();
        loadTransformPresets();
        // A reconnect: poll at full rate again at once rather than at the paused rate.
        qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.addConfiguredListener(this::resetPollingErrors);
    }

    /**
     * Shows the Stage Map window, creating it if necessary.
     * If already visible, brings it to front.
     */
    public static void show() {
        Platform.runLater(() -> {
            if (instance == null) {
                instance = new StageMapWindow();
            }

            if (!instance.stage.isShowing()) {
                instance.stage.show();
                instance.applyInitialFlipState();
                instance.startPositionPolling();
            } else {
                instance.stage.toFront();
            }
        });
    }

    /**
     * Multi-slide orientation check: show the Stage Map (opening/focusing it) and render the
     * given macros over their slots at the chosen rotations, driven by the Multi-Slide dialog.
     * This is a passive VIEWER call -- the controls live in the MS dialog. While a preview is
     * active, Apply Flips is forced OFF and grayed so the displayed macro is in its raw
     * orientation (what the software will store), and restored on {@link #clearSlotMacroPreviews}.
     */
    public static void previewSlotMacros(
            StageInsert carrier, java.util.List<StageMapCanvas.SlotMacroPreview> previews) {
        Platform.runLater(() -> {
            if (instance == null) {
                instance = new StageMapWindow();
            }
            if (!instance.stage.isShowing()) {
                instance.stage.show();
                instance.applyInitialFlipState();
                instance.startPositionPolling();
            } else {
                instance.stage.toFront();
            }
            instance.applySlotPreviews(carrier, previews);
        });
    }

    /**
     * Re-reads each previewed slide's measured stage center and redraws.
     *
     * <p>Call after a per-slide alignment is saved. Slot previews are drawn on the holder's
     * nominal slot centers until an alignment measures where a slide actually is, and a slide
     * sits where it was dropped rather than where the slot is -- the measured landing error on
     * the first alignment point of a multi-slide run was a median 613 um. Without this the map
     * would keep showing every slide at its nominal position for the whole run.
     *
     * <p>Only the placement changes; the macro rasters are reused, so this is cheap enough to
     * call on every alignment.
     */
    /**
     * Re-reads the macro overlay for the open image and redraws it. Call after a refinement
     * saves a new slide alignment, so the overlay follows the slide to its measured position.
     */
    public static void refreshMacroOverlay() {
        Platform.runLater(() -> {
            if (instance != null) {
                instance.checkMacroOverlayAvailability();
            }
        });
    }

    public static void refreshSlotMacroPlacement() {
        Platform.runLater(() -> {
            if (instance != null) {
                instance.refreshSlotMacroPlacementInternal();
            }
        });
    }

    private void refreshSlotMacroPlacementInternal() {
        if (retainedSlotPreviews == null || retainedSlotPreviews.isEmpty() || canvas == null) {
            return;
        }
        java.util.List<StageMapCanvas.SlotMacroPreview> refreshed =
                new java.util.ArrayList<>(retainedSlotPreviews.size());
        int newlyMeasured = 0;
        for (StageMapCanvas.SlotMacroPreview p : retainedSlotPreviews) {
            StageMapCanvas.SlotMacroPreview updated = p.withCentreRefreshedFromEntry();
            if (updated.hasMeasuredCentre() && !p.hasMeasuredCentre()) {
                newlyMeasured++;
            }
            refreshed.add(updated);
        }
        retainedSlotPreviews = refreshed;
        canvas.setSlotMacroPreviews(refreshed);
        if (newlyMeasured > 0) {
            logger.info(
                    "Stage Map: {} slide(s) moved from nominal slot centers to their measured positions",
                    newlyMeasured);
        }
    }

    /** Clears the multi-slide macro preview and restores the Apply Flips control. */
    public static void clearSlotMacroPreviews() {
        Platform.runLater(() -> {
            if (instance != null) {
                instance.clearSlotPreviews();
            }
        });
    }

    /**
     * Ends the orientation check but KEEPS the slot previews visible, so they remain as a
     * layout reference through the per-slide alignments that follow. Re-enables the Apply
     * Flips control (leaving it off, matching the raw-orientation previews).
     */
    public static void finishOrientationCheck() {
        Platform.runLater(() -> {
            if (instance != null) {
                instance.finishOrientationCheckInternal();
            }
        });
    }

    private void finishOrientationCheckInternal() {
        if (applyFlipsCheckbox != null) {
            applyFlipsCheckbox.setDisable(false);
        }
        // Leave savedApplyFlipsState cleared and the checkbox OFF -- the previews are drawn in
        // raw orientation and are not re-projected by Apply Flips, so keeping it off avoids a
        // preview/map desync during the alignment step. Previews stay visible.
        savedApplyFlipsState = null;
    }

    /** Prior Apply Flips state saved while a slot preview forces it off; null when inactive. */
    private Boolean savedApplyFlipsState;

    /**
     * Insert id the active multi-slide slot previews were built for; null when no previews are
     * active. Lets the insert-change handler clear the previews when the user switches the Stage
     * Map to a DIFFERENT carrier (the rotated previews are meaningless on another insert), while
     * keeping them if the same carrier is re-selected.
     */
    private String slotPreviewCarrierId;

    /**
     * The slot previews last applied, retained while active so that switching the Stage Map to a
     * different insert and back to the preview carrier RESTORES the macro layout (switch-away only
     * hides them). Nulled only by a full {@link #clearSlotPreviews()} (run end).
     */
    private java.util.List<StageMapCanvas.SlotMacroPreview> retainedSlotPreviews;

    private void applySlotPreviews(StageInsert carrier, java.util.List<StageMapCanvas.SlotMacroPreview> previews) {
        // Record which carrier these previews belong to BEFORE selecting it below, so the
        // insert-change handler that select() fires sees a matching id and does not clear the
        // previews we are about to draw.
        slotPreviewCarrierId = carrier != null ? carrier.getId() : null;
        retainedSlotPreviews = previews;
        // Sync the map to the carrier so slot indices/rects in the previews match what is
        // drawn. Prefer selecting the matching dropdown item (fires the canvas + overlay
        // update); fall back to setting the insert directly.
        if (carrier != null) {
            StageInsert match = null;
            if (insertComboBox != null) {
                for (StageInsert i : insertComboBox.getItems()) {
                    if (i != null && i.getId().equals(carrier.getId())) {
                        match = i;
                        break;
                    }
                }
            }
            if (match != null) {
                insertComboBox.getSelectionModel().select(match);
            } else if (canvas != null) {
                canvas.setInsert(carrier);
            }
        }
        // Save + force the view toggle to Stage View (grayed) once, on entering the orientation
        // check. Previews are authored in their own frame, so the whole-canvas flip must be
        // identity while they are shown -- resolveViewFlipAxes() short-circuits to (false,false)
        // whenever savedApplyFlipsState is non-null, which is set here.
        if (savedApplyFlipsState == null && applyFlipsCheckbox != null) {
            savedApplyFlipsState = applyFlipsCheckbox.isSelected();
            suppressFlipCheckboxListener = true;
            try {
                applyFlipsCheckbox.setSelected(false);
            } finally {
                suppressFlipCheckboxListener = false;
            }
            applyFlipsCheckbox.setDisable(true);
        }
        if (canvas != null) {
            canvas.setFlipsApplied(false, false, false); // previews are drawn in their own frame
            canvas.setSlotMacroPreviews(previews);
        }
    }

    private void clearSlotPreviews() {
        if (canvas != null) {
            canvas.clearSlotMacroPreviews();
        }
        // Restore the view toggle to its pre-check state and re-apply the REAL view axes. Clear
        // savedApplyFlipsState BEFORE re-applying so resolveViewFlipAxes() stops short-circuiting
        // to identity and returns the live camera/stage-view flip again.
        if (savedApplyFlipsState != null && applyFlipsCheckbox != null) {
            boolean restore = savedApplyFlipsState;
            savedApplyFlipsState = null;
            applyFlipsCheckbox.setDisable(false);
            suppressFlipCheckboxListener = true;
            try {
                applyFlipsCheckbox.setSelected(restore);
            } finally {
                suppressFlipCheckboxListener = false;
            }
            if (canvas != null) {
                boolean[] axes = resolveViewFlipAxes(restore);
                canvas.setFlipsApplied(axes[0] || axes[1], axes[0], axes[1]);
            }
        } else {
            savedApplyFlipsState = null;
        }
        slotPreviewCarrierId = null;
        retainedSlotPreviews = null;
    }

    /**
     * Hides the Stage Map window.
     */
    public static void hide() {
        Platform.runLater(() -> {
            if (instance != null) {
                instance.dispose();
            }
        });
    }

    /**
     * Checks if the Stage Map window is currently visible.
     */
    public static boolean isVisible() {
        return instance != null && instance.stage != null && instance.stage.isShowing();
    }

    /**
     * Shows a translucent rectangle on the Stage Map marking the bounding-box region
     * a workflow would acquire. No-op if the Stage Map window is not open.
     */
    public static void setBoundingBoxPreview(double minStageX, double minStageY, double maxStageX, double maxStageY) {
        Platform.runLater(() -> {
            if (isVisible() && instance.canvas != null) {
                instance.canvas.setBoundingBoxPreview(minStageX, minStageY, maxStageX, maxStageY);
            }
        });
    }

    /**
     * Forces the Stage Map into Camera View (checks the Camera View checkbox and applies
     * the camera flips), mirroring the internal orientation-check path. Used by the
     * multi-slide alignment step so the map shows what the operator is aligning against.
     * No-op if the window is not open. Safe to call from any thread.
     */
    public static void forceCameraView() {
        setCameraView(true);
    }

    /**
     * Sets the Stage Map into Camera View ({@code true}) or Stage View ({@code false}), mirroring
     * a manual toggle of the Camera View checkbox. Used by the multi-slide panel's mirror
     * checkbox to drive the map two-way. No-op if the window is not open. Safe to call from any
     * thread.
     */
    public static void setCameraView(boolean cameraView) {
        Platform.runLater(() -> {
            if (instance == null || instance.applyFlipsCheckbox == null) {
                // The Stage Map is not open. Callers treat this as best-effort, but silence here
                // reads to the operator as "Camera View stopped working", so say which it is.
                logger.debug("setCameraView({}) ignored: the Stage Map window is not open", cameraView);
                return;
            }
            if (instance.applyFlipsCheckbox.isSelected() != cameraView) {
                // Setting selected fires the checkbox listener, which resolves the live flip
                // axes and calls canvas.setFlipsApplied(cameraView, ...). Same path as a manual toggle.
                instance.applyFlipsCheckbox.setSelected(cameraView);
            } else if (cameraView && instance.canvas != null) {
                // Already Camera View -- re-apply in case the flip axes changed since it was set.
                boolean[] axes = instance.resolveViewFlipAxes(true);
                instance.canvas.setFlipsApplied(axes[0] || axes[1], axes[0], axes[1]);
            }
        });
    }

    /**
     * Zooms the Stage Map so the given stage-coordinate rectangle fills the view (with a
     * small margin). No-op if the window is not open. Safe to call from any thread.
     */
    public static void zoomToStageRegion(double minStageX, double minStageY, double maxStageX, double maxStageY) {
        Platform.runLater(() -> {
            if (isVisible() && instance.canvas != null) {
                instance.canvas.zoomToStageRegion(minStageX, minStageY, maxStageX, maxStageY);
            }
        });
    }

    /**
     * Best-effort zoom to whatever green bounding-box preview is currently displayed on the
     * Stage Map (the box set via {@link #setBoundingBoxPreview}). No-op if the window is not
     * open or no preview box is set. Safe to call from any thread.
     */
    public static void zoomToBoundingBoxPreview() {
        Platform.runLater(() -> {
            if (isVisible() && instance.canvas != null) {
                double[] box = instance.canvas.getBoundingBoxPreview();
                if (box != null && box.length >= 4) {
                    instance.canvas.zoomToStageRegion(box[0], box[1], box[2], box[3]);
                } else {
                    logger.info("zoomToBoundingBoxPreview: no bounding-box preview set; nothing to zoom to");
                }
            }
        });
    }

    /** Hides the bounding-box preview rectangle, if any. */
    public static void clearBoundingBoxPreview() {
        Platform.runLater(() -> {
            if (instance != null && instance.canvas != null) {
                instance.canvas.clearBoundingBoxPreview();
            }
        });
    }

    /**
     * Shows a translucent bright-orange dashed rectangle on the Stage Map marking
     * the area a SIFT auto-align is searching, pinned to the live crosshair so it
     * tracks stage motion during the alignment step. Sized by the given
     * half-extents (microns) and seeded at {@code seedCenterX/Y}. No-op if the
     * Stage Map window is not open.
     */
    public static void setSearchRangeFollow(
            double seedCenterX, double seedCenterY, double halfWidthUm, double halfHeightUm) {
        Platform.runLater(() -> {
            if (isVisible() && instance.canvas != null) {
                instance.canvas.setSearchRangeFollow(seedCenterX, seedCenterY, halfWidthUm, halfHeightUm);
            }
        });
    }

    /** Hides the SIFT search-range preview rectangle, if any. */
    public static void clearSearchRangePreview() {
        Platform.runLater(() -> {
            if (instance != null && instance.canvas != null) {
                instance.canvas.clearSearchRangePreview();
            }
        });
    }

    /**
     * Disposes of the window and resets the singleton for a clean re-open.
     * This prevents stale state issues when reopening after the microscope
     * disconnects or Live Mode is toggled.
     */
    private void dispose() {
        logger.debug("Disposing Stage Map window");

        // Unregister image change listener first
        unregisterImageChangeListener();

        // Stop polling
        stopPositionPolling();

        // Disable canvas rendering to prevent further texture operations
        if (canvas != null) {
            canvas.setRenderingEnabled(false);
        }

        // Hide and close the stage
        if (stage != null) {
            stage.hide();
            stage.close();
        }

        // Reset singleton so next show() creates a fresh instance
        instance = null;

        logger.info("Stage Map window disposed - will create fresh instance on next open");
    }

    private void buildUI() {
        stage = new Stage();
        qupath.ext.qpsc.ui.style.QpscStyle.markNeutral(stage);
        stage.setTitle("Stage Map");
        stage.initModality(Modality.NONE);

        // Set owner to QuPath main window - this keeps Stage Map above the main window
        // but allows modal dialogs to appear on top (unlike setAlwaysOnTop which blocks everything)
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && gui.getStage() != null) {
            stage.initOwner(gui.getStage());
            logger.debug("Stage Map window owner set to QuPath main window");
        } else {
            // Fallback to alwaysOnTop if QuPath stage not available (shouldn't normally happen)
            stage.setAlwaysOnTop(true);
            logger.warn("Could not get QuPath main stage, using alwaysOnTop as fallback");
        }

        stage.setResizable(true);
        stage.setMinWidth(300);
        stage.setMinHeight(280);

        // Main layout
        VBox root = new VBox(8);
        root.setPadding(new Insets(10));
        // This window is a viewer: its canvas is deliberately dark in BOTH themes so the stage
        // map reads like an image rather than a form. Redefining -fx-background (the looked-up
        // color, not the paint) for this subtree tells every ThemeColors ladder underneath it
        // that the ground here is dark, so the labels pick their light-on-dark variants even
        // while the rest of QuPath is in the light theme. Without it the ladders would key off
        // the application background and render dark gray text on this dark panel.
        root.setStyle("-fx-background-color: #2b2b2b; -fx-background: #2b2b2b;");

        // Top controls: Insert selector
        FlowPane topBar = buildTopBar();

        // Canvas for stage visualization (new WritableImage + Shapes implementation)
        canvas = new StageMapCanvas(CANVAS_WIDTH, CANVAS_HEIGHT);
        canvas.setClickHandler(this::handleCanvasClick);

        // Set minimum canvas size so the slide is always visible at a usable scale.
        // Below this size, scroll bars appear instead of shrinking further.
        canvas.setMinSize(350, 200);

        // The canvas is now a StackPane that resizes with its container
        // Just place it in a container that grows with the window
        StackPane canvasContainer = new StackPane(canvas);
        canvasContainer.setStyle("-fx-background-color: #1a1a1a; -fx-border-color: #555; -fx-border-width: 1;");

        // Wrap in ScrollPane so users can scroll when the window is too small
        ScrollPane scrollPane = new ScrollPane(canvasContainer);
        scrollPane.setFitToWidth(true);
        scrollPane.setFitToHeight(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.setStyle("-fx-background: #1a1a1a; -fx-background-color: #1a1a1a;");
        VBox.setVgrow(scrollPane, Priority.ALWAYS);

        // Notify canvas when container size changes
        canvasContainer.widthProperty().addListener((obs, oldVal, newVal) -> {
            if (Math.abs(newVal.doubleValue() - oldVal.doubleValue()) > 1) {
                canvas.onSizeChanged();
            }
        });
        canvasContainer.heightProperty().addListener((obs, oldVal, newVal) -> {
            if (Math.abs(newVal.doubleValue() - oldVal.doubleValue()) > 1) {
                canvas.onSizeChanged();
            }
        });

        // Bottom status bar
        HBox bottomBar = buildBottomBar();

        slideFrameWarningLabel = new Label();
        slideFrameWarningLabel.setWrapText(true);
        slideFrameWarningLabel.setStyle("-fx-text-fill: " + ThemeColors.WARNING + "; -fx-font-weight: bold;");
        slideFrameWarningLabel.setVisible(false);
        slideFrameWarningLabel.setManaged(false);
        canvas.setMacroCoverageListener(gap -> Platform.runLater(() -> updateSlideFrameWarning(gap)));

        root.getChildren().addAll(topBar, scrollPane, slideFrameWarningLabel, bottomBar);

        Scene scene = new Scene(root, WINDOW_WIDTH, WINDOW_HEIGHT);
        scene.getStylesheets()
                .add(
                        getClass().getResource("/qupath/ext/qpsc/ui/stagemap/stagemap.css") != null
                                ? getClass()
                                        .getResource("/qupath/ext/qpsc/ui/stagemap/stagemap.css")
                                        .toExternalForm()
                                : "");

        stage.setScene(scene);

        // Stop polling when window is closed
        stage.setOnCloseRequest(e -> dispose());

        // Register image change listener for macro overlay availability
        registerImageChangeListener();
    }

    private FlowPane buildTopBar() {
        // FlowPane (not HBox) so a toolbar wider than the window wraps to a second row instead of
        // squeezing every control until its label clips to "...".
        FlowPane topBar = new FlowPane();
        topBar.setHgap(8);
        topBar.setVgap(6);
        topBar.setPadding(new Insets(4, 6, 4, 6));
        topBar.setAlignment(Pos.CENTER_LEFT);

        Label insertLabel = new Label("Insert:");
        insertLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");
        insertLabel.setTooltip(new Tooltip("Stage insert / slide holder type.\n"
                + "Defines the aperture dimensions and slide positions.\n"
                + "Configured in the YAML config file."));

        insertComboBox = new ComboBox<>();
        insertComboBox.setPrefWidth(200);
        insertComboBox.setOnAction(e -> {
            StageInsert selected = insertComboBox.getValue();
            if (selected != null) {
                canvas.setInsert(selected);
                PersistentPreferences.setStageMapInsert(selected.getId());
                logger.debug("Switched to insert configuration: {}", selected.getId());
                // A vertical holder names the label's end, a horizontal one its side.
                refreshPlacementCaptionsForInsert(selected);
                // One background profile declares this insert and is not active: offer it.
                qupath.ext.qpsc.ui.background.BackgroundProfileHint.offerForInsert(
                        selected.getId(),
                        insertComboBox.getScene() == null
                                ? null
                                : insertComboBox.getScene().getWindow());
            }
            updateMovementWarning();
            // Re-evaluate macro overlay availability: multi-slot holders disable it (the
            // single-macro overlay would span all slots), single-slide inserts re-enable it.
            checkMacroOverlayAvailability();
            // Multi-slide slot previews (rotated macros over a specific carrier's slots) are
            // meaningless on another insert, so HIDE them when the user switches the Stage Map to
            // a different carrier -- but RETAIN the data so switching back to the preview carrier
            // RESTORES the macro layout (clearing them on switch-away would leave the macro gone
            // after e.g. single-slide -> back-to-quad_v-vertical mid-run). A true
            // discard only happens via clearSlotMacroPreviews() (run end). (applySlotPreviews sets
            // slotPreviewCarrierId + retainedSlotPreviews before it selects the carrier, so the
            // re-draw branch below does not fight it.)
            if (slotPreviewCarrierId != null) {
                boolean sameCarrier = selected != null && slotPreviewCarrierId.equals(selected.getId());
                if (sameCarrier) {
                    if (canvas != null && retainedSlotPreviews != null) {
                        logger.info(
                                "Insert re-selected preview carrier '{}' -- restoring multi-slide previews",
                                slotPreviewCarrierId);
                        canvas.setSlotMacroPreviews(retainedSlotPreviews);
                    }
                } else {
                    logger.info(
                            "Insert changed to '{}' away from slot-preview carrier '{}' -- hiding previews (retained)",
                            selected != null ? selected.getId() : "(none)",
                            slotPreviewCarrierId);
                    if (canvas != null) {
                        canvas.clearSlotMacroPreviews();
                    }
                }
            }
        });

        // Source microscope/scanner selector. Lists distinct source scanners that have an
        // alignment preset for the current target microscope. The dropdown drives macro overlay
        // orientation and the Apply-Flips toggle; the matching preset is resolved internally.
        Label presetLabel = new Label("Source:");
        presetLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");
        presetLabel.setTooltip(new Tooltip("Source scanner that produced the macro image.\n"
                + "Used to look up the matching alignment preset for\n"
                + "this microscope, and to stamp source_microscope\n"
                + "metadata on the open image when missing."));

        sourceComboBox = new ComboBox<>();
        sourceComboBox.setPrefWidth(180);
        sourceComboBox.setTooltip(new Tooltip("Scanner whose macro image to overlay on the Stage Map.\n"
                + "Auto-syncs to the macro-owning ancestor's source on open\n"
                + "(e.g. a PPM sub of an Ocus40-macro parent will resolve to\n"
                + "Ocus40 so the parent's macro is shown).\n\n"
                + "Picking a value uses the (source -> this microscope) preset\n"
                + "for macro placement and the Apply Flips macro component.\n\n"
                + "This dropdown drives macro display only; it does NOT relabel\n"
                + "the open entry's source_microscope when that metadata is\n"
                + "already set by the acquisition workflow."));
        sourceComboBox.setOnAction(e -> {
            if (suppressSourceSelectionWrite) {
                return;
            }
            String selected = sourceComboBox.getValue();
            if (selected == null || selected.isEmpty()) {
                return;
            }
            applySourceSelection(selected, /* writeMetadata */ true);
        });

        // Movement direction warning label - shows when Live View controls move opposite to expected
        movementWarningLabel = new Label();
        movementWarningLabel.setStyle(
                "-fx-text-fill: " + ThemeColors.WARNING + "; -fx-font-size: 10px; -fx-font-weight: bold;");
        movementWarningLabel.setVisible(false);
        movementWarningLabel.setManaged(false);

        // Update warning when Sample Movement checkbox is toggled in Live Viewer
        PersistentPreferences.stageControlSampleMovementProperty()
                .addListener((obs, oldVal, newVal) -> Platform.runLater(this::updateMovementWarning));

        // Button to open config folder for calibration
        Button configButton = new Button("Config");
        configButton.setStyle("-fx-font-size: 10; -fx-padding: 2 6;");
        configButton.setTooltip(new Tooltip("Open the configuration folder to edit calibration values.\n"
                + "Edit the YAML file to set aperture and slide reference points."));
        configButton.setOnAction(e -> openConfigFolder());

        // Calibrate button - drive-to-point capture of the selected insert's
        // reference points, written straight back to the YAML.
        Button calibrateButton = new Button("Calibrate...");
        calibrateButton.setStyle("-fx-font-size: 10; -fx-padding: 2 6;");
        calibrateButton.setTooltip(
                new Tooltip("Calibrate the selected insert's reference points; for the single slide\n"
                        + "drawn from the stage limits, set those limits from stage positions.\n"
                        + "Drive the stage to each point (e.g. a petri-dish well edge)\n"
                        + "in Live View and capture the position; values are saved\n"
                        + "back to the microscope YAML and the map reloads."));
        calibrateButton.setOnAction(e -> calibrateSelectedInsert());

        // Reload button - re-reads YAML config and updates display
        Button reloadButton = new Button("Reload");
        reloadButton.setStyle("-fx-font-size: 10; -fx-padding: 2 6;");
        reloadButton.setTooltip(new Tooltip("Reload the YAML configuration from disk.\n"
                + "Updates insert positions, slide dimensions,\n"
                + "and stage limits without restarting.\n\n"
                + "Use this after editing the config file."));
        reloadButton.setOnAction(e -> reloadConfiguration());

        Button stageLimitsButton = new Button("Stage Limits...");
        stageLimitsButton.setStyle("-fx-font-size: 10; -fx-padding: 2 6;");
        stageLimitsButton.setTooltip(new Tooltip("Set the stage's XY travel limits from stage positions.\n"
                + "They apply to every insert, and the microscope server refuses moves outside them.\n"
                + "Update them after the stage controller re-zeros (power cycle, re-home)."));
        stageLimitsButton.setOnAction(e -> openStageLimits());

        Button correctAlignmentButton = new Button("Correct Alignment...");
        correctAlignmentButton.setStyle("-fx-font-size: 10; -fx-padding: 2 6;");
        correctAlignmentButton.setTooltip(new Tooltip("Correct the scanner alignment for the selected Source from one"
                + " click:\ncenter the stage on a spot you can find on the slide overview, then\nShift+click it"
                + " there. Fixes every slide from that scanner after the\nstage's zero moved (power cycle,"
                + " re-home)."));
        correctAlignmentButton.setOnAction(e -> openAlignmentCorrection());

        // Reset View button - undo zoom/pan back to the fit-to-insert view.
        // Same action as right-click on the canvas, surfaced as a button for discoverability.
        Button resetViewButton = new Button("Reset View");
        resetViewButton.setStyle("-fx-font-size: 10; -fx-padding: 2 6;");
        resetViewButton.setTooltip(new Tooltip(
                "Reset zoom and pan back to the fit-to-insert view.\n" + "(Same as right-clicking the map.)"));
        resetViewButton.setOnAction(e -> {
            if (canvas != null) {
                canvas.resetView();
            }
        });

        // Help button - opens online documentation
        Button helpButton = DocumentationHelper.createHelpButton("stageMap");
        if (helpButton != null) {
            helpButton.setStyle("-fx-font-size: 10; -fx-padding: 2 6;");
            helpButton.setTooltip(new Tooltip("Open online documentation for the Stage Map.\n\n"
                    + "Quick reference:\n"
                    + "- Green crosshair: Current objective position\n"
                    + "- Orange rectangle: Camera field of view\n"
                    + "- Blue rectangles: Slide positions\n"
                    + "- Double-click to move the stage\n"
                    + "- Mouse wheel to zoom (on cursor), drag to pan,\n"
                    + "  right-click to reset the view"));
        }

        // Macro overlay checkbox
        macroOverlayCheckbox = new CheckBox("Overlay Macro");
        macroOverlayCheckbox.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");
        macroOverlayCheckbox.setTooltip(new Tooltip("Display the cropped macro image from alignment\n"
                + "over the stage map at its calibrated position.\n\n"
                + "This shows the slide-only portion of the macro\n"
                + "(with slide holder and background removed)\n"
                + "that was saved during Microscope Alignment.\n\n"
                + "Only available for images with saved alignments."));
        macroOverlayCheckbox.setDisable(true); // Initially disabled until macro is available
        macroOverlayCheckbox.selectedProperty().addListener((obs, oldVal, newVal) -> {
            logger.info("Overlay Macro checkbox toggled: {} -> {}", oldVal, newVal);
            if (canvas != null) {
                if (newVal && currentMacroImage != null && currentMacroTransform != null) {
                    logger.info(
                            "Applying macro overlay (image: {}x{}, sample: '{}')",
                            currentMacroImage.getWidth(),
                            currentMacroImage.getHeight(),
                            currentMacroSampleName);
                    applyMacroOverlayToCanvas();
                } else {
                    if (newVal) {
                        logger.info(
                                "Checkbox selected but no macro data available (image={}, transform={})",
                                currentMacroImage != null,
                                currentMacroTransform != null);
                    }
                    canvas.clearMacroOverlay();
                }
            }
        });

        // Apply Flips checkbox -- flips the map, overlay, and coordinate system.
        // Label reflects the resulting view rather than the mechanism: CHECKED = "Camera View"
        // (map oriented like the live camera / the acquisition entry), UNCHECKED = "Stage View"
        // (slides as they physically sit on the stage). Bound to the selected state so it stays
        // correct for both manual toggles and the programmatic setSelected paths.
        applyFlipsCheckbox = new CheckBox();
        applyFlipsCheckbox
                .textProperty()
                .bind(javafx.beans.binding.Bindings.when(applyFlipsCheckbox.selectedProperty())
                        .then("Camera View")
                        .otherwise("Stage View"));
        applyFlipsCheckbox.setStyle("-fx-text-fill: " + ThemeColors.ERROR + "; -fx-font-weight: bold; "
                + "-fx-border-color: #C62828; -fx-border-width: 1; -fx-border-radius: 2; "
                + "-fx-padding: 2 4;");
        applyFlipsCheckbox.setTooltip(new Tooltip("How the Stage Map is oriented:\n\n"
                + "  Camera View (checked) -- oriented like the Live Viewer\n"
                + "    and the acquisition image (what the camera sees).\n"
                + "  Stage View (unchecked) -- oriented like the slides as\n"
                + "    they physically sit on the stage.\n\n"
                + "Camera View applies the active scope's Camera Orientation only\n"
                + "(the map already applies Stage Polarity). The macro overlay's\n"
                + "per-scanner flipMacroX/Y is applied to the macro image itself,\n"
                + "not to this whole-canvas flip. Independent of which project\n"
                + "image is open."));

        // Initial checked state -- the whole-canvas flip is the active scope's
        // camera orientation only, so it is stable regardless of the (not-yet-
        // populated) Source dropdown. The macro overlay's own preset flip is
        // applied separately once applySourceSelection runs after show().
        boolean[] initialAxes = resolveCurrentFlipAxes();
        applyFlipsCheckbox.setSelected(initialAxes[0] || initialAxes[1]);

        applyFlipsCheckbox.selectedProperty().addListener((obs, oldVal, newVal) -> {
            // Programmatic setSelected from applySourceSelection / applyInitialFlipState
            // already calls canvas.setFlipsApplied directly with the resolved axes;
            // re-running here would just repeat the work and log an extra "toggled" line.
            if (suppressFlipCheckboxListener) return;
            logger.info("Stage Map view toggled to: {}", newVal ? "Camera View" : "Stage View");
            if (canvas != null) {
                // Camera View = camera-orientation flip only. Stage View = that XOR the operator's
                // Stage View orientation, which supplies the unencoded bench flip (inverted-vs-
                // upright scope + optical flip). Both fall back to identity when equal (default).
                boolean[] axes = resolveViewFlipAxes(newVal);
                canvas.setFlipsApplied(axes[0] || axes[1], axes[0], axes[1]);
            }
        });

        // Slide placement -- the ONE orientation control the Stage Map exposes, because it is the only
        // thing that changes run to run: the operator drops the slide in with the label on the left or
        // the right (an in-plane 180). Everything else about the light path (scope type upright/inverted,
        // optical flip) is a set-once per-microscope property edited in Utilities -> Microscope
        // Configuration -> Light Path Orientation, so it is deliberately NOT surfaced here. Stage View is
        // driven by this rotation only (LightPathModel.slideRotationFlipFlags); the physical scope
        // inversion is already carried by the stage polarity + alignment transform (the macro overlay's
        // baseline), so re-applying it here would double-count it.
        svSlideInsertion = currentSlidePlacement(); // PER-SLIDE placement of the open entry
        svOpticalFlip = LightPathModel.opticalFlip(); // read-only here; feeds Camera View

        Label slideLabel = new Label(LightPathModel.PLACEMENT_CAPTION + ":");
        insertCombo = new ComboBox<>();
        // Captions are renamed from the picture once the macro is placed (refreshPlacementCaptions);
        // until then the generic ones for the selected insert: the sides for a horizontal slot,
        // the ends for a vertical one. Item 0 is always placement A, item 1 placement B.
        String[] generic = LightPathModel.genericPlacementCaptions(insertComboBox != null
                && insertComboBox.getValue() != null
                && insertComboBox.getValue().slidesVertical());
        insertCombo.getItems().addAll(generic[0], generic[1]);
        insertCombo.getSelectionModel().select(LightPathModel.INSERT_B.equals(svSlideInsertion) ? 1 : 0);
        insertCombo.setTooltip(new Tooltip("How THIS slide sits on the stage: the two ways it drops in\n"
                + "differ by a 180 in the plane. Face the microscope and look at the\n"
                + "slide: is the label on your left or your right (a slide lying\n"
                + "across the stage), or away from you or toward you (a slide standing\n"
                + "in a vertical holder)? Pick that one.\n"
                + "Stored PER-SLIDE and baked into the corrected (Camera View) image so\n"
                + "it matches the live camera. Changing it marks the corrected image +\n"
                + "alignment stale.\n\n"
                + "Scope type, optical flip and the Stage View mirror live in Utilities ->\n"
                + "Microscope Configuration -> Light Path Orientation."));
        if (canvas != null) {
            canvas.setMacroSignListener(sign -> Platform.runLater(() -> refreshPlacementCaptions(sign)));
        }
        insertCombo.setOnAction(e -> {
            String newInsertion = insertCombo.getSelectionModel().getSelectedIndex() == 1
                    ? LightPathModel.INSERT_B
                    : LightPathModel.INSERT_A;
            if (newInsertion.equals(svSlideInsertion)) {
                return;
            }
            svSlideInsertion = newInsertion;
            PlacementChangeCoordinator.applyPlacementChange(newInsertion);
            reapplyStageViewFlip();
        });

        // Keep the Camera/Stage view label from clipping when the toolbar is tight.
        if (applyFlipsCheckbox != null) {
            applyFlipsCheckbox.setMinWidth(Region.USE_PREF_SIZE);
        }

        // NOTE: Initial flip state is applied in show() after the stage is visible.
        // Calling setScaleX/Y during construction doesn't take effect because the
        // StackPane isn't in the scene graph yet, and Platform.runLater from the
        // constructor fires before show() is called.

        topBar.getChildren()
                .addAll(
                        insertLabel,
                        insertComboBox,
                        presetLabel,
                        sourceComboBox,
                        applyFlipsCheckbox,
                        slideLabel,
                        insertCombo,
                        macroOverlayCheckbox,
                        configButton,
                        calibrateButton,
                        stageLimitsButton,
                        correctAlignmentButton,
                        reloadButton,
                        resetViewButton,
                        helpButton);
        return topBar;
    }

    /** Opens the stage limits window, whichever insert is selected. */
    private void openStageLimits() {
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        if (configPath == null || configPath.isEmpty()) {
            showWarning("No Config File", "No microscope configuration file is set.");
            return;
        }
        StageInsert selected = insertComboBox.getValue();
        if (selected == null) {
            selected = StageInsertRegistry.getDefaultInsert();
        }
        openSingleSlideCalibration(selected, configPath, MicroscopeConfigManager.getInstance(configPath));
    }

    /**
     * Opens {@link SingleSlideCalibrationDialog} for the insert drawn from {@code stage.limits}.
     */
    private void openSingleSlideCalibration(
            StageInsert selected, String configPath, MicroscopeConfigManager configManager) {
        Double xLow = configManager.getDouble("stage", "limits", "x_um", "low");
        Double xHigh = configManager.getDouble("stage", "limits", "x_um", "high");
        Double yLow = configManager.getDouble("stage", "limits", "y_um", "low");
        Double yHigh = configManager.getDouble("stage", "limits", "y_um", "high");
        Double zLow = configManager.getDouble("stage", "limits", "z_um", "low");
        Double zHigh = configManager.getDouble("stage", "limits", "z_um", "high");
        if (xLow == null || xHigh == null || yLow == null || yHigh == null) {
            showWarning(
                    "Not Calibratable",
                    "The microscope configuration has no stage.limits x_um / y_um block to calibrate.");
            return;
        }
        int[] slide = configManager.getSlideSize();
        String captionA = insertCombo != null && !insertCombo.getItems().isEmpty()
                ? insertCombo.getItems().get(0)
                : null;
        SingleSlideCalibrationDialog.show(
                stage,
                new SingleSlideCalibrationDialog.Context(
                        java.nio.file.Paths.get(configPath),
                        new SingleSlideCalibrationDialog.Limits(xLow, xHigh, yLow, yHigh),
                        zLow != null && zHigh != null ? new SingleSlideCalibrationDialog.ZRange(zLow, zHigh) : null,
                        otherZValues(configManager),
                        slide != null ? slide[0] : 0,
                        slide != null ? slide[1] : 0,
                        selected.isXAxisInverted(),
                        selected.isYAxisInverted(),
                        captionA,
                        () -> {
                            reloadConfiguration();
                            statusLabel.setText("Stage limits saved");
                            statusLabel.setStyle("-fx-text-fill: " + ThemeColors.SUCCESS + ";");
                        }));
    }

    /**
     * The absolute stage Z values the configuration holds besides {@code stage.limits.z_um}: the
     * scope's safe Z and each insert's safe Z (also per modality) and sample-side Z limit, named
     * for the Stage Limits window.
     */
    static java.util.Map<String, Double> otherZValues(MicroscopeConfigManager configManager) {
        java.util.Map<String, Double> values = new java.util.LinkedHashMap<>();
        Double scopeSafe = configManager.getDouble("stage", "safe_z_um");
        if (scopeSafe != null) {
            values.put("stage safe Z", scopeSafe);
        }
        java.util.Map<String, Object> inserts = configManager.getSection("stage", "inserts", "configurations");
        if (inserts == null) {
            return values;
        }
        for (String id : inserts.keySet()) {
            Double safe = configManager.getDouble("stage", "inserts", "configurations", id, "safe_z_um");
            if (safe != null) {
                values.put(id + " safe Z", safe);
            }
            java.util.Map<String, Object> byModality =
                    configManager.getSection("stage", "inserts", "configurations", id, "safe_z_um_by_modality");
            if (byModality != null) {
                for (String modality : byModality.keySet()) {
                    Double z = configManager.getDouble(
                            "stage", "inserts", "configurations", id, "safe_z_um_by_modality", modality);
                    if (z != null) {
                        values.put(id + " safe Z (" + modality + ")", z);
                    }
                }
            }
            Double limit = configManager.getDouble("stage", "inserts", "configurations", id, "z_limit_um");
            if (limit != null) {
                values.put(id + " sample-side Z limit", limit);
            }
        }
        return values;
    }

    /**
     * Opens {@link StageMapAlignmentCorrection} for the preset the map draws the macro with, after
     * checking that a click can mean something: a preset, a drawn macro, the slide in placement A
     * (as scanned, which is what the preset describes) and a connected microscope.
     */
    private void openAlignmentCorrection() {
        String title = "Correct Scanner Alignment - Error";
        if (activePreset == null) {
            UserErrors.show(
                    logger,
                    title,
                    "There is no scanner alignment for the selected Source on this microscope. Choose the"
                            + " Source the slide was scanned on, or align the scanner with Microscope Alignment.");
            return;
        }
        if (currentMacroImage == null || macroOverlayCheckbox == null || !macroOverlayCheckbox.isSelected()) {
            UserErrors.show(
                    logger,
                    title,
                    "Show the slide overview first: open the slide's image in QuPath and tick Overlay Macro.");
            return;
        }
        if (LightPathModel.INSERT_B.equals(svSlideInsertion)) {
            UserErrors.show(
                    logger,
                    title,
                    "This slide is in placement B, turned 180 degrees from how it was scanned. The scanner"
                            + " alignment describes placement A: put the slide in as scanned, or align this slide"
                            + " with Acquire from Existing Image.");
            return;
        }
        MicroscopeController mc = MicroscopeController.getInstance();
        if (mc == null || !mc.isConnected()) {
            UserErrors.show(logger, title, "Connect to the microscope first: the correction reads the stage position.");
            return;
        }
        String configDir = StageMapAlignmentCorrection.configDir(QPPreferenceDialog.getMicroscopeConfigFileProperty());
        QuPathGUI gui = QuPathGUI.getInstance();
        @SuppressWarnings("unchecked")
        Project<BufferedImage> project = gui != null ? (Project<BufferedImage>) gui.getProject() : null;
        String sample = currentMacroSampleName;
        boolean slideAlignment =
                project != null && sample != null && AffineTransformManager.loadSlideAlignment(project, sample) != null;
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
        String pair = activePreset.getSourceScanner() + " -> " + (mgr != null ? mgr.getMicroscopeName() : "?");
        StageMapAlignmentCorrection.show(new StageMapAlignmentCorrection.Context(
                activePreset.getName(),
                pair,
                configDir,
                project,
                sample,
                slideAlignment,
                this::checkMacroOverlayAvailability));
    }

    /**
     * Warns when the drawn macro leaves several mm of the slide outline uncovered. The outline
     * follows the stage limits in today's stage frame; the macro follows the slide's alignment
     * (or the preset), which is in the frame of the day it was saved. When the stage's zero has
     * moved since, by a power cycle or a re-home, the two separate and acquisitions from that
     * alignment go to the wrong place.
     */
    private void updateSlideFrameWarning(double[] gapUm) {
        if (slideFrameWarningLabel == null || gapUm == null) {
            return;
        }
        double gap = Math.max(gapUm[0], gapUm[1]);
        if (gap < SLIDE_FRAME_WARNING_UM) {
            slideFrameWarningLabel.setVisible(false);
            slideFrameWarningLabel.setManaged(false);
            lastSlideFrameWarningMm = 0;
            return;
        }
        String axis = gapUm[0] >= gapUm[1] ? "X" : "Y";
        String source = currentMacroSlideCentreUm != null
                ? "this slide's alignment"
                        + (currentMacroAlignmentDate != null ? " (saved " + currentMacroAlignmentDate + ")" : "")
                : "the preset '" + (activePreset != null ? activePreset.getName() : "?") + "'";
        String text = String.format(
                "The slide image is %.1f mm off the slide outline in %s. The outline comes from the stage "
                        + "limits; the image from %s. If the stage was powered off or re-homed since then, "
                        + "its coordinates have moved and acquisitions from that alignment will miss: "
                        + "use Correct Alignment..., realign the slide, or set the stage's zero back. If the"
                        + " outline itself is wrong, check the stage limits in the microscope configuration.",
                gap / 1000.0, axis, source);
        slideFrameWarningLabel.setText(text);
        slideFrameWarningLabel.setVisible(true);
        slideFrameWarningLabel.setManaged(true);
        long mm = Math.round(gap / 1000.0);
        if (mm != lastSlideFrameWarningMm) {
            lastSlideFrameWarningMm = mm;
            logger.warn(
                    "Stage Map: the macro leaves {} um of the slide outline uncovered in X and {} um in Y; "
                            + "placed from {}",
                    String.format("%.0f", gapUm[0]),
                    String.format("%.0f", gapUm[1]),
                    source);
        }
    }

    /**
     * Updates the movement direction warning label based on the current insert's
     * axis inversion settings and the Sample Movement checkbox state.
     *
     * Movement is "opposite" when Live View stage controls move the image in the
     * reverse direction from what the user expects:
     * - X is opposite when the X axis is inverted AND Sample Movement is enabled
     * - Y is opposite when the Y axis is inverted (regardless of Sample Movement)
     */
    private void updateMovementWarning() {
        StageInsert insert = insertComboBox.getValue();
        if (insert == null) {
            movementWarningLabel.setVisible(false);
            movementWarningLabel.setManaged(false);
            return;
        }

        boolean sampleMovement = PersistentPreferences.getStageControlSampleMovement();
        boolean xOpposite = insert.isXAxisInverted() && sampleMovement;
        boolean yOpposite = insert.isYAxisInverted();

        if (!xOpposite && !yOpposite) {
            movementWarningLabel.setVisible(false);
            movementWarningLabel.setManaged(false);
            return;
        }

        String axes;
        if (xOpposite && yOpposite) {
            axes = "X and Y";
        } else if (xOpposite) {
            axes = "X";
        } else {
            axes = "Y";
        }

        movementWarningLabel.setText("Movement in Live View in [" + axes + "] Opposite Live View Controls");
        movementWarningLabel.setVisible(true);
        movementWarningLabel.setManaged(true);
    }

    /**
     * Opens the folder containing the microscope configuration file.
     */
    private void openConfigFolder() {
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath == null || configPath.isEmpty()) {
                showWarning(
                        "No Config File",
                        "No microscope configuration file is set.\n" + "Please set one in QuPath preferences.");
                return;
            }

            File configFile = new File(configPath);
            File configFolder = configFile.getParentFile();

            if (configFolder == null || !configFolder.exists()) {
                showWarning("Folder Not Found", "Configuration folder not found:\n" + configPath);
                return;
            }

            if (!UIFunctions.revealInFileBrowser(configFile)) {
                // Last-resort fallback: show the path in a dialog if no
                // platform reveal mechanism is available.
                Alert alert = new Alert(Alert.AlertType.INFORMATION);
                alert.setTitle("Configuration Folder");
                alert.setHeaderText("Open this folder to edit calibration:");
                alert.setContentText(configFolder.getAbsolutePath());
                UIFunctions.showAlertOverParent(alert, stage);
            } else {
                logger.info("Revealed config file: {}", configFile.getAbsolutePath());
            }

        } catch (Exception e) {
            logger.error("Failed to open config folder: {}", e.getMessage(), e);
            showError("Error", "Failed to open configuration folder:\n" + e.getMessage());
        }
    }

    /**
     * Opens the calibration dialog for the currently-selected insert. Lets the
     * user capture the insert's reference points from the live stage and saves
     * them back to the YAML, then reloads so the Stage Map reflects them.
     */
    @SuppressWarnings("unchecked")
    private void calibrateSelectedInsert() {
        try {
            StageInsert selected = insertComboBox.getValue();
            if (selected == null) {
                showWarning("No Insert", "Select an insert to calibrate first.");
                return;
            }
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath == null || configPath.isEmpty()) {
                showWarning(
                        "No Config File",
                        "No microscope configuration file is set.\n" + "Please set one in QuPath preferences.");
                return;
            }

            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
            Map<String, Object> insertsConfig = configManager.getSection("stage", "inserts");
            Object configsObj = (insertsConfig != null) ? insertsConfig.get("configurations") : null;
            Map<String, Object> insertConfig = null;
            if (configsObj instanceof Map<?, ?> configs) {
                Object c = configs.get(selected.getId());
                if (c instanceof Map<?, ?> cm) {
                    insertConfig = (Map<String, Object>) cm;
                }
            }
            if (insertConfig == null) {
                // The single slide drawn from the stage limits: calibrate the limits themselves.
                openSingleSlideCalibration(selected, configPath, configManager);
                return;
            }

            // Non-modal: the window stays open so the user can keep driving the
            // stage to each point. The callback fires on each successful save.
            InsertCalibrationDialog.show(stage, configPath, selected.getId(), selected.getName(), insertConfig, () -> {
                reloadConfiguration();
                statusLabel.setText("Insert calibration saved");
                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.SUCCESS + ";");
            });
        } catch (Exception e) {
            logger.error("Insert calibration failed: {}", e.getMessage(), e);
            showError("Error", "Calibration failed:\n" + e.getMessage());
        }
    }

    /**
     * Reloads the YAML configuration from disk, updating insert layout,
     * slide positions, and stage limits without restarting.
     */
    private void reloadConfiguration() {
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath == null || configPath.isEmpty()) {
                statusLabel.setText("No config file set");
                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
                return;
            }

            MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
            configManager.reload(configPath);

            // Tell the Python server to re-read the YAML too, so its
            // stage limits and other config stay in sync with Java.
            boolean serverReconfigOk = true;
            try {
                MicroscopeController.getInstance().sendReconfig();
            } catch (Exception reconfigEx) {
                serverReconfigOk = false;
                logger.warn("Server config reload failed (non-fatal): {}", reconfigEx.getMessage());
            }

            // Reload insert registry
            StageInsertRegistry.loadFromConfig(configManager);

            // Preserve current selection by ID
            String previousId = (insertComboBox.getValue() != null)
                    ? insertComboBox.getValue().getId()
                    : null;

            List<StageInsert> inserts = StageInsertRegistry.getAvailableInserts();
            insertComboBox.setItems(javafx.collections.FXCollections.observableArrayList(inserts));

            StageInsert restored = (previousId != null) ? StageInsertRegistry.getInsert(previousId) : null;
            if (restored == null) restored = StageInsertRegistry.getDefaultInsert();
            if (restored != null) {
                insertComboBox.setValue(restored);
                canvas.setInsert(restored);
            }
            loadOverviewImage();

            updateMovementWarning();
            loadTransformPresets();

            if (macroOverlayCheckbox.isSelected() && currentMacroImage != null) {
                applyMacroOverlayToCanvas();
            }

            if (serverReconfigOk) {
                statusLabel.setText("Config reloaded");
                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.SUCCESS + ";");
            } else {
                statusLabel.setText("Config reloaded (server reconfig failed)");
                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
            }
            logger.info("Configuration reloaded from: {}", configPath);

        } catch (Exception e) {
            logger.error("Failed to reload configuration: {}", e.getMessage(), e);
            statusLabel.setText("Reload failed");
            statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
        }
    }

    /**
     * Scans all project images for alignment transforms and loads thumbnails
     * on a background thread. Updates the canvas on the FX thread when done.
     *
     * <p>Only images this microscope actually acquired are painted. Having a
     * pixel-to-stage transform is not sufficient: an imported scanner macro has
     * one too (that is what aligning it produces), as do its {@code (flipped X|Y|XY)}
     * and {@code (Camera View)} companions, and none of them is an acquisition.
     * Images acquired on a DIFFERENT microscope are excluded as well, because
     * their stage coordinates live in that scope's frame and mean nothing on this
     * stage. The macro image has its own overlay ("Show macro"), so nothing is
     * lost by keeping it out of the acquisition list.
     */
    @SuppressWarnings("unchecked")
    private void loadAndPaintAcquisitions() {
        statusLabel.setText("Loading acquisitions...");
        statusLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");

        Thread loader = new Thread(
                () -> {
                    try {
                        QuPathGUI gui = QuPathGUI.getInstance();
                        if (gui == null || gui.getProject() == null) {
                            Platform.runLater(() -> {
                                statusLabel.setText("No project open");
                                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
                                showAcquisitionsCheckbox.setSelected(false);
                            });
                            return;
                        }

                        Project<java.awt.image.BufferedImage> project =
                                (Project<java.awt.image.BufferedImage>) gui.getProject();

                        MicroscopeConfigManager acqMgr = MicroscopeConfigManager.getInstanceIfAvailable();
                        String activeScopeName = (acqMgr != null) ? acqMgr.getMicroscopeName() : null;

                        List<StageMapCanvas.AcquisitionThumbnail> thumbnails = new ArrayList<>();
                        int count = 0;
                        int skippedNotAcquired = 0;
                        int skippedOtherScope = 0;

                        for (ProjectImageEntry<java.awt.image.BufferedImage> entry : project.getImageList()) {
                            String imageName = entry.getImageName();
                            String strippedName = qupath.lib.common.GeneralTools.stripExtension(imageName);

                            // Filter before the thumbnail read: readImageData + readRegion is the
                            // expensive part of this scan, and there is no point paying it for an
                            // entry that will not be painted.
                            String acquiredOn = ImageMetadataManager.getAcquiredOnMicroscope(entry);
                            if (acquiredOn == null || acquiredOn.isBlank()) {
                                skippedNotAcquired++;
                                continue;
                            }
                            // A blank active name means the config could not be read; rather than
                            // hide everything, fall back to "acquired by some microscope".
                            if (activeScopeName != null
                                    && !activeScopeName.isBlank()
                                    && !activeScopeName.equals(acquiredOn)) {
                                skippedOtherScope++;
                                continue;
                            }

                            // Three-tier fallback to find a pixel->stage transform for this entry:
                            //   1. Macro-frame per-slide JSON (alignmentFiles/) -- hand-saved
                            //      via ManualAlignmentPath / ExistingAlignmentPath.
                            //   2. Sub-frame per-slide JSON (alignmentFiles/derived/) -- auto-
                            //      registered by StitchingHelper.autoRegisterBoundsTransformIfAvailable
                            //      for bounded acquisitions with stage-bounds in metadata.
                            //   3. STAGE_BOUNDS_* + STITCHER_FLIP_* stamped directly on the
                            //      project entry -- the self-contained record that survives
                            //      alignment-directory restructures. Catches annotation-based
                            //      acquisitions whose JSON wasn't written but whose stitched
                            //      output knows its stage rectangle.
                            // Without all three, Show Acquisitions reports 0 even when every
                            // entry has a perfectly good stage record.
                            AffineTransform alignment =
                                    AffineTransformManager.loadSlideAlignment(project, strippedName);
                            if (alignment == null) {
                                alignment = AffineTransformManager.loadDerivedAlignment(project, strippedName);
                            }

                            try (var server = entry.readImageData().getServer()) {
                                int imgW = server.getWidth();
                                int imgH = server.getHeight();
                                if (alignment == null) {
                                    alignment = ImageMetadataManager.buildBoundingBoxPixelToStageTransform(
                                            entry, imgW, imgH);
                                }
                                if (alignment == null) continue;
                                double downsample = Math.max(1.0, Math.max(imgW, imgH) / 200.0);

                                var request = qupath.lib.regions.RegionRequest.createInstance(
                                        server.getPath(), downsample, 0, 0, imgW, imgH);
                                java.awt.image.BufferedImage thumb = server.readRegion(request);
                                if (thumb == null) continue;

                                thumb = normalizeImage(thumb);

                                // Compute stage bounds from all 4 corners
                                double[] corners = {0, 0, imgW, 0, imgW, imgH, 0, imgH};
                                double[] stageCorners = new double[8];
                                alignment.transform(corners, 0, stageCorners, 0, 4);

                                double minX = Math.min(
                                        Math.min(stageCorners[0], stageCorners[2]),
                                        Math.min(stageCorners[4], stageCorners[6]));
                                double maxX = Math.max(
                                        Math.max(stageCorners[0], stageCorners[2]),
                                        Math.max(stageCorners[4], stageCorners[6]));
                                double minY = Math.min(
                                        Math.min(stageCorners[1], stageCorners[3]),
                                        Math.min(stageCorners[5], stageCorners[7]));
                                double maxY = Math.max(
                                        Math.max(stageCorners[1], stageCorners[3]),
                                        Math.max(stageCorners[5], stageCorners[7]));

                                thumbnails.add(new StageMapCanvas.AcquisitionThumbnail(
                                        imageName, thumb, minX, minY, maxX, maxY));
                                count++;
                            } catch (Exception e) {
                                logger.debug("Failed to load thumbnail for '{}': {}", imageName, e.getMessage());
                            }
                        }

                        final int finalCount = count;
                        final int totalEntries = project.getImageList().size();
                        final List<StageMapCanvas.AcquisitionThumbnail> finalThumbs = thumbnails;
                        logger.info(
                                "Show Acquisitions scan complete: {}/{} project entries painted "
                                        + "(usable alignment from macro-frame JSON, sub-frame JSON, or STAGE_BOUNDS_* "
                                        + "metadata). Skipped {} not acquired on a microscope (imported macros and "
                                        + "their flipped / Camera View companions) and {} acquired on another "
                                        + "microscope (active='{}')",
                                finalCount,
                                totalEntries,
                                skippedNotAcquired,
                                skippedOtherScope,
                                activeScopeName);

                        // An empty result reads as a failure unless we say why. The common
                        // innocent cause is a project that holds only imported slides which
                        // have not been acquired yet.
                        final int finalSkippedOther = skippedOtherScope;
                        final boolean nothingButImports = finalCount == 0 && skippedNotAcquired > 0;
                        final String activeForStatus = activeScopeName;

                        Platform.runLater(() -> {
                            canvas.setAcquisitionThumbnails(finalThumbs);
                            canvas.setAcquisitionOverlayVisible(true);
                            populateAcquisitionVisibilityMenu(finalThumbs);
                            if (finalCount == 0 && finalSkippedOther > 0) {
                                statusLabel.setText("No acquisitions from "
                                        + (activeForStatus == null ? "this microscope" : activeForStatus)
                                        + " (" + finalSkippedOther + " from another microscope)");
                                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");
                            } else if (nothingButImports) {
                                statusLabel.setText("No acquisitions yet (imported slides only)");
                                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");
                            } else {
                                statusLabel.setText(finalCount + " acquisitions loaded");
                                statusLabel.setStyle("-fx-text-fill: " + ThemeColors.SUCCESS + ";");
                            }
                        });

                    } catch (Exception e) {
                        logger.error("Failed to load acquisition thumbnails: {}", e.getMessage(), e);
                        Platform.runLater(() -> {
                            statusLabel.setText("Load failed");
                            statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
                            showAcquisitionsCheckbox.setSelected(false);
                        });
                    }
                },
                "StageMap-AcquisitionLoader");
        loader.setDaemon(true);
        loader.start();
    }

    /**
     * Per-image brightness normalization: stretches min/max to 0-255 range
     * so thumbnails from different modalities and exposures are all visible.
     */
    private static java.awt.image.BufferedImage normalizeImage(java.awt.image.BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();

        int globalMin = 255;
        int globalMax = 0;

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                int avg = (r + g + b) / 3;
                globalMin = Math.min(globalMin, avg);
                globalMax = Math.max(globalMax, avg);
            }
        }

        if (globalMax <= globalMin) return img;

        double scale = 255.0 / (globalMax - globalMin);

        java.awt.image.BufferedImage out =
                new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = img.getRGB(x, y);
                int nr = (int) Math.min(255, Math.max(0, (((rgb >> 16) & 0xFF) - globalMin) * scale));
                int ng = (int) Math.min(255, Math.max(0, (((rgb >> 8) & 0xFF) - globalMin) * scale));
                int nb = (int) Math.min(255, Math.max(0, ((rgb & 0xFF) - globalMin) * scale));
                out.setRGB(x, y, (255 << 24) | (nr << 16) | (ng << 8) | nb);
            }
        }
        return out;
    }

    private HBox buildBottomBar() {
        HBox bottomBar = new HBox(10);
        bottomBar.setAlignment(Pos.CENTER_LEFT);
        bottomBar.setPadding(new Insets(5, 0, 0, 0));

        positionLabel = new Label("Position: -- , --");
        positionLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + "; -fx-font-family: monospace;");

        targetLabel = new Label("");
        targetLabel.setStyle("-fx-text-fill: " + ThemeColors.INFO + "; -fx-font-family: monospace;");

        // Acquisition overlay controls. Explicit text-fill is required: without it,
        // JavaFX's default checkbox label color is near-black, which disappears
        // against the dark stage-map background in dark mode.
        showAcquisitionsCheckbox = new CheckBox("Show Acquisitions");
        showAcquisitionsCheckbox.setStyle("-fx-text-fill: " + ThemeColors.MUTED + "; -fx-font-size: 10;");
        showAcquisitionsCheckbox.setTooltip(new Tooltip("Show / hide the acquisition overlay.\n"
                + "First check scans the project for per-slide alignments\n"
                + "and paints a translucent thumbnail at each acquired\n"
                + "image's stage position. Only images acquired on this\n"
                + "microscope are shown -- imported slides are not\n"
                + "acquisitions, and another scope's stage coordinates\n"
                + "do not apply here. Unchecking hides the overlay\n"
                + "but keeps the cached thumbnails and the Images list\n"
                + "so re-checking is instant. Use Clear to drop the cache\n"
                + "and force a fresh project rescan next time."));
        showAcquisitionsCheckbox.selectedProperty().addListener((obs, oldVal, newVal) -> {
            if (Boolean.TRUE.equals(newVal)) {
                if (canvas.hasLoadedAcquisitionThumbnails()) {
                    logger.info("Show Acquisitions toggled ON -- re-showing cached overlay (no rescan)");
                    canvas.setAcquisitionOverlayVisible(true);
                } else {
                    logger.info("Show Acquisitions toggled ON -- scanning project for per-slide alignments");
                    loadAndPaintAcquisitions();
                }
            } else {
                logger.info("Show Acquisitions toggled OFF -- hiding overlay (cache retained)");
                canvas.setAcquisitionOverlayVisible(false);
            }
        });

        // Per-image visibility dropdown: one CheckMenuItem per loaded thumbnail.
        // Right-click on the button surface offers Select All / Select None.
        acquisitionVisibilityMenu = new MenuButton("Images");
        acquisitionVisibilityMenu.setStyle("-fx-font-size: 10; -fx-padding: 1 4;");
        acquisitionVisibilityMenu.setTooltip(new Tooltip("Toggle visibility of individual acquired images.\n"
                + "Lists only what this microscope acquired; imported\n"
                + "slides and other scopes' acquisitions are excluded.\n"
                + "Right-click for Select All / Select None."));
        acquisitionVisibilityMenu.setDisable(true);
        ContextMenu visibilityCtx = new ContextMenu();
        MenuItem selectAllItem = new MenuItem("Select All");
        selectAllItem.setOnAction(e -> setAllVisibilityChecks(true));
        MenuItem selectNoneItem = new MenuItem("Select None");
        selectNoneItem.setOnAction(e -> setAllVisibilityChecks(false));
        visibilityCtx.getItems().addAll(selectAllItem, selectNoneItem);
        acquisitionVisibilityMenu.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (e.getButton() == MouseButton.SECONDARY) {
                visibilityCtx.show(acquisitionVisibilityMenu, e.getScreenX(), e.getScreenY());
                e.consume();
            }
        });

        Button clearAcqButton = new Button("Clear");
        clearAcqButton.setStyle("-fx-font-size: 10; -fx-padding: 1 4;");
        clearAcqButton.setTooltip(new Tooltip("Drop the cached acquisition thumbnails and Images list.\n"
                + "Unlike unchecking Show Acquisitions (which just hides\n"
                + "the overlay and keeps the cache), Clear frees memory\n"
                + "and forces a fresh project rescan the next time you\n"
                + "re-enable Show Acquisitions. Use this after acquiring\n"
                + "new images that should appear in the overlay."));
        clearAcqButton.setOnAction(e -> {
            canvas.clearAcquisitionOverlay();
            showAcquisitionsCheckbox.setSelected(false);
            acquisitionVisibilityMenu.getItems().clear();
            acquisitionVisibilityMenu.setDisable(true);
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        statusLabel = new Label("");
        statusLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");

        bottomBar
                .getChildren()
                .addAll(
                        positionLabel,
                        targetLabel,
                        showAcquisitionsCheckbox,
                        acquisitionVisibilityMenu,
                        clearAcqButton,
                        spacer,
                        movementWarningLabel,
                        statusLabel);
        return bottomBar;
    }

    /**
     * Toggle every CheckMenuItem in the acquisition visibility menu. Used by the
     * right-click Select All / Select None affordance on the dropdown.
     */
    private void setAllVisibilityChecks(boolean selected) {
        for (MenuItem mi : acquisitionVisibilityMenu.getItems()) {
            if (mi instanceof CheckMenuItem cmi) cmi.setSelected(selected);
        }
        publishVisibilityToCanvas();
    }

    /**
     * Rebuild the per-image visibility menu from the freshly-loaded thumbnails.
     * Defaults all entries to selected so existing behavior (everything visible)
     * is preserved on first load.
     */
    private void populateAcquisitionVisibilityMenu(List<StageMapCanvas.AcquisitionThumbnail> thumbnails) {
        acquisitionVisibilityMenu.getItems().clear();
        if (thumbnails == null || thumbnails.isEmpty()) {
            acquisitionVisibilityMenu.setDisable(true);
            return;
        }
        for (StageMapCanvas.AcquisitionThumbnail t : thumbnails) {
            CheckMenuItem item = new CheckMenuItem(t.imageName);
            item.setSelected(true);
            item.selectedProperty().addListener((obs, was, now) -> publishVisibilityToCanvas());
            acquisitionVisibilityMenu.getItems().add(item);
        }
        acquisitionVisibilityMenu.setDisable(false);
        // Push the (all-selected) initial state so the canvas filter is in sync.
        publishVisibilityToCanvas();
    }

    /**
     * Push the current per-image visibility selection from the dropdown to the
     * canvas. Empty selection hides everything; full selection clears the filter
     * (null = "no filter, show all").
     */
    private void publishVisibilityToCanvas() {
        Set<String> visible = new LinkedHashSet<>();
        int total = 0;
        for (MenuItem mi : acquisitionVisibilityMenu.getItems()) {
            if (mi instanceof CheckMenuItem cmi) {
                total++;
                if (cmi.isSelected()) visible.add(cmi.getText());
            }
        }
        canvas.setVisibleAcquisitionImages(visible.size() == total ? null : visible);
    }

    /**
     * Shows the microscope config's {@code stage_map.overview_image}, if it has one: a picture of
     * the slide area with its own stage geometry ({@code file}, relative to the config's folder;
     * {@code pixel_size_um}; {@code x_min_um} and {@code y_min_um}, the stage position of the
     * image's top-left corner, with columns along +X and rows along +Y). The demo microscope ships
     * one rendered from its virtual slide.
     */
    private void loadOverviewImage() {
        canvas.clearOverviewImage();
        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath == null || configPath.isBlank()) {
                return;
            }
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
            String file = mgr.getString("stage_map", "overview_image", "file");
            if (file == null || file.isBlank()) {
                return;
            }
            Double pixelSizeUm = mgr.getDouble("stage_map", "overview_image", "pixel_size_um");
            Double xMinUm = mgr.getDouble("stage_map", "overview_image", "x_min_um");
            Double yMinUm = mgr.getDouble("stage_map", "overview_image", "y_min_um");
            if (pixelSizeUm == null || xMinUm == null || yMinUm == null || pixelSizeUm <= 0) {
                logger.warn("stage_map.overview_image needs pixel_size_um, x_min_um and y_min_um; not shown");
                return;
            }
            java.nio.file.Path path = java.nio.file.Path.of(configPath)
                    .toAbsolutePath()
                    .getParent()
                    .resolve(file);
            if (!java.nio.file.Files.isRegularFile(path)) {
                logger.warn("Stage Map overview image not found: {}", path);
                return;
            }
            javafx.scene.image.Image image =
                    new javafx.scene.image.Image(path.toUri().toString());
            if (image.isError()) {
                logger.warn("Stage Map overview image could not be read: {}", path);
                return;
            }
            canvas.setOverviewImage(image, xMinUm, yMinUm, pixelSizeUm);
            logger.info(
                    "Stage Map overview: {} ({} x {} px at {} um/px, top-left at stage ({}, {}) um)",
                    path.getFileName(),
                    (int) image.getWidth(),
                    (int) image.getHeight(),
                    pixelSizeUm,
                    xMinUm,
                    yMinUm);
        } catch (Exception e) {
            logger.warn("Could not load the Stage Map overview image: {}", e.getMessage());
        }
    }

    private void loadInsertConfigurations() {
        try {
            // Load configurations from YAML
            MicroscopeConfigManager configManager =
                    MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());

            if (configManager != null) {
                StageInsertRegistry.loadFromConfig(configManager);
            }

            List<StageInsert> inserts = StageInsertRegistry.getAvailableInserts();
            insertComboBox.setItems(FXCollections.observableArrayList(inserts));

            // Restore the last-used insert (persisted), falling back to the config default.
            String savedId = PersistentPreferences.getStageMapInsert();
            StageInsert initial =
                    (savedId != null && !savedId.isEmpty()) ? StageInsertRegistry.getInsert(savedId) : null;
            if (initial == null) {
                initial = StageInsertRegistry.getDefaultInsert();
            }
            if (initial != null) {
                insertComboBox.setValue(initial);
                canvas.setInsert(initial);
            }

            logger.info("Loaded {} insert configurations", inserts.size());

            // Set initial movement warning state based on default insert
            updateMovementWarning();

        } catch (Exception e) {
            logger.error("Error loading insert configurations: {}", e.getMessage(), e);
            statusLabel.setText("Config error");
            statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
        }
    }

    /**
     * Populates the Source dropdown with the distinct source scanners that have at least one
     * alignment preset for the current target microscope. Tries (in order) the open entry's
     * {@code source_microscope} metadata, then the persistent default, then the first listed
     * source as the initial selection.
     */
    private void loadTransformPresets() {
        if (sourceComboBox == null) return;

        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            logger.info("Source dropdown: loading from configPath='{}'", configPath);
            if (configPath == null || configPath.isEmpty()) {
                logger.info("Source dropdown: no microscope config -- disabled");
                sourceComboBox.setDisable(true);
                sourceComboBox.setTooltip(new Tooltip(
                        "No microscope configuration loaded.\n" + "Set a configuration file in QuPath preferences."));
                return;
            }

            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
            String targetMicroscope = (mgr != null) ? mgr.getMicroscopeName() : null;
            logger.info("Source dropdown: target microscope = '{}'", targetMicroscope);

            File configDir = new File(configPath).getParentFile();
            AffineTransformManager transformManager = new AffineTransformManager(configDir.getAbsolutePath());

            List<String> sources = new ArrayList<>();
            if (targetMicroscope != null && !"Unknown".equals(targetMicroscope)) {
                // The active microscope is itself a valid source: source==target means
                // identity (no pair preset, no flip). This is the default case for
                // images acquired on this scope. Prepend it so it's the natural
                // first choice; pair-preset scanners follow for genuine cross-scope.
                sources.add(targetMicroscope);
                transformManager.getDistinctSourceScannersForMicroscope(targetMicroscope).stream()
                        .filter(s -> !s.equals(targetMicroscope))
                        .forEach(sources::add);
            } else {
                transformManager.getAllTransforms().stream()
                        .map(AffineTransformManager.TransformPreset::getSourceScanner)
                        .filter(s -> s != null && !s.isEmpty())
                        .distinct()
                        .sorted()
                        .forEach(sources::add);
            }
            logger.info(
                    "Source dropdown: {} scanner(s) available for target '{}': {}",
                    sources.size(),
                    targetMicroscope,
                    sources);

            if (sources.isEmpty()) {
                sourceComboBox.setDisable(true);
                sourceComboBox.setTooltip(new Tooltip("No source scanners with an alignment for this microscope.\n"
                        + "Create one via Microscope Alignment workflow."));
                return;
            }

            sourceComboBox.setDisable(false);
            suppressSourceSelectionWrite = true;
            try {
                sourceComboBox.setItems(FXCollections.observableArrayList(sources));
            } finally {
                suppressSourceSelectionWrite = false;
            }

            String initial = pickInitialSource(sources);
            if (initial != null) {
                applySourceSelection(initial, /* writeMetadata */ false);
            }
        } catch (Exception e) {
            logger.error("Error loading source scanner list: {}", e.getMessage(), e);
            sourceComboBox.setDisable(true);
        }
    }

    /**
     * Picks the source to show on dropdown init. Priority:
     * <ol>
     *   <li>The persistent default
     *       ({@link PersistentPreferences#getSelectedScanner()}) -- the user's
     *       last explicit pick from a prior session. Wins so the dropdown is
     *       remembered across sessions.</li>
     *   <li>The macro-owning ancestor's {@code source_microscope} (walks
     *       {@code base_image} then {@code original_image_id} via
     *       {@link #resolveMacroSourceForEntry}); falls back to the open
     *       entry's own {@code source_microscope}</li>
     *   <li>The active microscope (same-scope identity is the natural default)</li>
     *   <li>First entry in {@code sources}</li>
     * </ol>
     *
     * <p>Reading the persistent default for display is safe; the hazard is
     * <i>stamping</i> the persistent default onto an entry. That stamp
     * path is gated on "entry has no existing source_microscope" in
     * {@link #applySourceSelection}, and {@link #onOpenedImageChanged}
     * does not auto-modify the dropdown.
     */
    private String pickInitialSource(List<String> sources) {
        String fromPref = PersistentPreferences.getSelectedScanner();
        if (fromPref != null && !fromPref.isEmpty() && sources.contains(fromPref)) {
            logger.info("pickInitialSource: persistent default '{}' wins", fromPref);
            return fromPref;
        }
        try {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui != null && gui.getProject() != null && gui.getImageData() != null) {
                @SuppressWarnings("unchecked")
                Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());
                if (entry != null) {
                    String fromEntry = resolveMacroSourceForEntry(project, entry);
                    if (fromEntry != null && sources.contains(fromEntry)) {
                        logger.info(
                                "pickInitialSource: macro-ancestor walk -> '{}' (no usable persistent default)",
                                fromEntry);
                        return fromEntry;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
        String activeScope = (mgr != null) ? mgr.getMicroscopeName() : null;
        if (activeScope != null && sources.contains(activeScope)) {
            logger.info("pickInitialSource: active microscope '{}' wins", activeScope);
            return activeScope;
        }
        return sources.isEmpty() ? null : sources.get(0);
    }

    /**
     * Resolve which scanner's macro should be displayed for the given entry.
     * For derived entries (sub-acquisitions, flipped siblings), walks up to
     * the macro-owning ancestor via {@code base_image} then
     * {@code original_image_id}, returning that ancestor's
     * {@code source_microscope}. If no ancestor chain resolves, returns the
     * entry's own {@code source_microscope}. May return null.
     *
     * <p>Note: the result is independent of the open entry's own
     * {@code source_microscope} when the entry is derived from a different-
     * scanner parent (e.g. PPM sub of an Ocus40 macro). Callers must not
     * write the returned value back as the entry's {@code source_microscope}
     * -- that metadata reflects acquisition origin, not display intent.
     */
    private String resolveMacroSourceForEntry(Project<BufferedImage> project, ProjectImageEntry<BufferedImage> entry) {
        if (project == null || entry == null) return null;
        // base_image: stable name reference written by acquisition workflows.
        // The base entry is identified by image name match.
        String baseImage = ImageMetadataManager.getBaseImage(entry);
        if (baseImage != null && !baseImage.isEmpty()) {
            for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
                if (baseImage.equals(e.getImageName()) || baseImage.equals(stripExt(e.getImageName()))) {
                    String src = e.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
                    if (src != null && !src.isEmpty()) {
                        logger.info(
                                "resolveMacroSourceForEntry: entry='{}' -> base_image='{}' -> source_microscope='{}'",
                                entry.getImageName(),
                                baseImage,
                                src);
                        return src;
                    }
                    break;
                }
            }
        }
        // original_image_id: direct parent for flipped siblings or other
        // single-step derivations. Resolved by entry ID, not name.
        String originalId = ImageMetadataManager.getOriginalImageId(entry);
        if (originalId != null && !originalId.isEmpty()) {
            for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
                if (originalId.equals(e.getID())) {
                    String src = e.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
                    if (src != null && !src.isEmpty()) {
                        logger.info(
                                "resolveMacroSourceForEntry: entry='{}' -> original_image_id='{}' -> source_microscope='{}'",
                                entry.getImageName(),
                                originalId,
                                src);
                        return src;
                    }
                    break;
                }
            }
        }
        // Fallback: the entry's own source_microscope (covers the
        // base-entry case where no ancestor chain exists).
        return entry.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
    }

    private static String stripExt(String name) {
        return name == null ? null : qupath.lib.common.GeneralTools.stripExtension(name);
    }

    /**
     * Apply a source-microscope selection: update the dropdown value (suppressing recursion),
     * resolve the matching preset, persist the default, optionally stamp metadata on the open
     * entry, and refresh dependent UI.
     *
     * @param source        source scanner name (must be one of the dropdown items)
     * @param writeMetadata when true, stamp {@code source_microscope} on the open entry and
     *                      sync the project; when false, only update UI state (used during
     *                      programmatic init / dropdown population)
     */
    private void applySourceSelection(String source, boolean writeMetadata) {
        suppressSourceSelectionWrite = true;
        try {
            sourceComboBox.setValue(source);
        } finally {
            suppressSourceSelectionWrite = false;
        }

        try {
            String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath != null && !configPath.isEmpty()) {
                MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
                String target = (mgr != null) ? mgr.getMicroscopeName() : null;
                AffineTransformManager mgr2 = new AffineTransformManager(new File(configPath).getParent());
                activePreset = mgr2.getBestPresetForPair(source, target);
            }
        } catch (Exception e) {
            logger.warn("Failed to resolve preset for source='{}': {}", source, e.getMessage());
            activePreset = null;
        }

        if (writeMetadata) {
            PersistentPreferences.setSelectedScanner(source);
            try {
                QuPathGUI gui = QuPathGUI.getInstance();
                if (gui != null && gui.getProject() != null && gui.getImageData() != null) {
                    @SuppressWarnings("unchecked")
                    Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                    ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());
                    if (entry != null) {
                        String existing = entry.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
                        if (existing == null || existing.isEmpty()) {
                            // Fresh-import path: no acquisition workflow ever set source_microscope,
                            // so picking from the dropdown is the user's way of marking origin.
                            entry.getMetadata().put(ImageMetadataManager.SOURCE_MICROSCOPE, source);
                            project.syncChanges();
                            logger.info(
                                    "Stamped source_microscope='{}' on open entry '{}' (was unset)",
                                    source,
                                    entry.getImageName());
                        } else if (!existing.equals(source)) {
                            // Entry already has an acquisition-set source_microscope. The dropdown
                            // is now a macro-display picker (it may resolve to an ancestor scanner
                            // distinct from the entry's own acquisition origin); we must not
                            // overwrite that origin from here. Re-stamping caused entry-origin
                            // corruption in the PPM-sub-of-Ocus40-parent case.
                            logger.info(
                                    "Source dropdown -> '{}' on entry '{}' (existing source_microscope='{}'); "
                                            + "leaving metadata untouched (Stage Map dropdown drives macro display only)",
                                    source,
                                    entry.getImageName(),
                                    existing);
                        }
                    }
                }
            } catch (Exception e) {
                logger.warn("Failed to stamp source_microscope on open entry: {}", e.getMessage());
            }
        }

        logger.info(
                "Source selection: '{}' -> preset '{}'",
                source,
                activePreset != null ? activePreset.getName() : "(none)");

        syncApplyFlipsFromHardware("source change to '" + source + "'");
        checkMacroOverlayAvailability();
    }

    /**
     * Called when the QuPath viewer image changes. No-op for the Source
     * dropdown: it stays at whatever the user picked (or where
     * {@link #pickInitialSource} placed it on Stage Map open). Auto-syncing
     * the dropdown on every image switch made the user's explicit choice
     * disappear when they switched to a derived entry whose ancestor walk
     * resolved to a different scanner.
     *
     * <p>To view a different macro source after switching images, pick it
     * manually from the dropdown -- that updates the persistent default so
     * subsequent sessions remember the choice.
     *
     * <p>Fresh-import WSI entries (no {@code source_microscope}) used to be
     * auto-stamped with the active scope here. That stamp now happens only
     * via explicit workflows (Microscope Alignment, ExistingImageWorkflow's
     * source-mismatch dialog) so the Stage Map can't silently corrupt
     * acquisition-origin metadata. Microscope-acquired images already have
     * {@code source_microscope} set at acquisition time, so they're
     * unaffected.
     */
    private void onOpenedImageChanged() {
        // Intentionally a no-op for the dropdown. The image-change listener
        // still fires (used for macro overlay refresh + movement-warning
        // updates via separately-wired paths -- see show()).
        logger.debug("onOpenedImageChanged: Source dropdown auto-sync disabled by design");
    }

    /**
     * Apply the initial flip state after the stage is shown.
     * Must be called after stage.show() so the StackPane scale transforms take effect.
     *
     * <p>Also attaches change listeners to the stage polarity (config) and the
     * CameraOrientation pref so the toggle keeps tracking the hardware
     * settings if the user edits them mid-session (e.g. via Calibrate
     * Directions). Listener attachment is one-shot.
     */
    private void applyInitialFlipState() {
        syncApplyFlipsFromHardware("initial");
        // One-shot listener attachment; weak references are not needed because
        // the StageMapWindow is a singleton tied to QuPath's lifetime.
        // Polarity is stage.polarity in the microscope config: a switch rebuilds the map, and
        // Calibrate Directions' manual override notifies here after writing it.
        StagePolarity.addChangeListener(() -> Platform.runLater(() -> syncApplyFlipsFromHardware("stage polarity")));
        qupath.ext.qpsc.geometry.CameraOrientationSetting.addChangeListener(
                () -> Platform.runLater(() -> syncApplyFlipsFromHardware("camera orientation")));
    }

    /**
     * Recompute the flip axes from hardware (active scope's polarity + camera
     * orientation, XOR'd with the active macro preset) and push the result to
     * the checkbox + canvas. Called on initial show, when the source dropdown
     * changes, and when StagePolarity / CameraOrientation prefs change.
     */
    private void syncApplyFlipsFromHardware(String reason) {
        // Preserve the operator's chosen view (Camera vs Stage) across hardware/source changes and
        // just recompute the canvas flip for that view. Forcing the checkbox to match the camera-flip
        // magnitude would yank the user out of Stage View on every source change; the Stage View
        // orientation carries the bench flip, so the view is sticky.
        boolean cameraView = applyFlipsCheckbox != null && applyFlipsCheckbox.isSelected();
        boolean[] axes = resolveViewFlipAxes(cameraView);
        boolean apply = axes[0] || axes[1];
        if (canvas != null) {
            canvas.setFlipsApplied(apply, axes[0], axes[1]);
            logger.info(
                    "syncApplyFlipsFromHardware({}): view={}, apply={}, flipX={}, flipY={}",
                    reason,
                    cameraView ? "Camera" : "Stage",
                    apply,
                    axes[0],
                    axes[1]);
        }
    }

    /**
     * Resolve the whole-canvas {flipX, flipY} for <b>Camera View</b> -- the flip that makes the map
     * match the Live Viewer / acquisition image. This is the active scope's camera orientation
     * ({@link StageImageTransform#cameraFlipFlags()}) composed with the per-microscope optical flip
     * ({@link LightPathModel#opticalFlipFlags(String)}, orientation-stack factor 2). The optical flip
     * is the reason Camera View differs from Stage View at all (e.g. PPM's objective inversion = XY).
     *
     * <p>The map geometry is drawn through {@code stageToScreen}, which already applies the insert's
     * axis inversion (= {@link qupath.ext.qpsc.geometry.StagePolarity}), so polarity must NOT be
     * folded in again -- {@code stitcherFlipFlags()} (stage+camera) double-counted polarity and made
     * the map 180 deg wrong on inverted-stage scopes (OWS3). The macro-preset flip
     * ({@code flipMacroX/Y}) is likewise NOT included here -- it applies to the macro overlay pixels
     * alone (see {@link #resolveMacroPresetFlip()}).
     *
     * @return a 2-element array {@code {flipX, flipY}}; never null
     */
    private boolean[] resolveCurrentFlipAxes() {
        boolean[] cam = StageImageTransform.current().cameraFlipFlags();
        boolean[] optical = LightPathModel.opticalFlipFlags(svOpticalFlip);
        boolean[] axes = {cam[0] ^ optical[0], cam[1] ^ optical[1]};
        logger.info(
                "resolveCurrentFlipAxes (Camera View): camera={},{} XOR optical={},{} = {},{}",
                cam[0],
                cam[1],
                optical[0],
                optical[1],
                axes[0],
                axes[1]);
        return axes;
    }

    /**
     * The canvas flip for <b>Stage View</b>, driven by the slide-placement drop-down
     * ({@link #svSlideInsertion}) only, via {@link LightPathModel#slideRotationFlipFlags(String)}.
     *
     * <p>Deliberately independent of scope type: on an inverted scope the physical inversion is
     * already carried by the stage polarity and the per-slide alignment transform, so the macro
     * overlay is already drawn in that inverted baseline. Re-applying the scope-face flip here would
     * double-count it and mirror an already-correct macro. The only run-to-run
     * variable -- which way the slide was dropped in (label left vs right, an in-plane 180) -- is the
     * one thing this reflects. Way A reduces to identity.
     *
     * @return {@code {flipX, flipY}}; never null
     */
    private boolean[] stageViewFlipFlags() {
        return LightPathModel.currentStageViewFlip(svSlideInsertion);
    }

    /**
     * Names the two placements after where the label sits on the stage, as drawn in Stage View:
     * the scanner's own label side ({@code macro.label_side}, right on the Ocus40) mirrored by
     * the macro's baseline sign on the map and the Stage View flip for A. Keeps the current
     * selection.
     */
    private void refreshPlacementCaptions(double[] sign) {
        if (insertCombo == null || sign == null || sign.length < 2) {
            return;
        }
        lastMacroSign = sign.clone();
        // The overlay is the raw macro with the active preset's macro flip applied
        // (prepareMacroOverlayImage), so the label has already changed sides when that flip
        // mirrors X. Both OWS3 presets record flipMacroX=true, and without this term
        // "Label on your right" would draw the label on the left there. The Y term
        // never moves a label that sits at an end of the raw macro.
        boolean[] presetFlip = activePresetMacroFlip();
        // A vertical slot takes the scan a quarter-turn (the companion's rotation), which moves
        // the scanner's label from a side to an end: the four-slide carrier's slides are placed
        // label away from you or toward you, not left or right. The flip is in the
        // raw frame, before the rotation, which is the order the overlay is built in.
        boolean[] side = LightPathModel.rotatedLabelSide(macroLabelOnRight ^ presetFlip[0], currentSlideRotation());
        boolean[] viewMirror = LightPathModel.currentStageViewFlip(LightPathModel.INSERT_A);
        String[] captions;
        if (side[0]) {
            // The label is at an end: +y in the drawn macro is the bottom of Stage View, which
            // shows the stage as the operator sees it from the front, so the bottom is near.
            boolean bottomForA = side[1] ^ (sign[1] < 0) ^ viewMirror[1];
            captions = LightPathModel.placementCaptions(true, !bottomForA);
        } else {
            boolean rightForA = side[1] ^ (sign[0] < 0) ^ viewMirror[0];
            captions = LightPathModel.placementCaptions(false, rightForA);
        }
        applyPlacementCaptions(captions, "from the map");
        // So the background profiles and placement warnings name the same side.
        LightPathModel.rememberPlacementCaptions(PersistentPreferences.getStageMapInsert(), captions);
    }

    /**
     * Captions for the selected insert before the macro is placed: the ends for a vertical
     * holder, the sides for a horizontal one. Replaced from the picture once there is one.
     */
    private void refreshPlacementCaptionsForInsert(StageInsert insert) {
        if (lastMacroSign != null) {
            refreshPlacementCaptions(lastMacroSign);
            return;
        }
        boolean vertical = insert != null && insert.slidesVertical();
        applyPlacementCaptions(LightPathModel.genericPlacementCaptions(vertical), "for the insert");
    }

    private void applyPlacementCaptions(String[] captions, String why) {
        if (insertCombo == null) {
            return;
        }
        int selected = insertCombo.getSelectionModel().getSelectedIndex();
        if (!insertCombo.getItems().isEmpty()
                && captions[0].equals(insertCombo.getItems().get(0))) {
            return;
        }
        insertCombo.getItems().setAll(captions[0], captions[1]);
        insertCombo.getSelectionModel().select(Math.max(0, selected));
        logger.info("Slide in holder captions {}: A = '{}', B = '{}'", why, captions[0], captions[1]);
    }

    /**
     * The companion rotation of the open entry ({@code lp_rotation_deg}: 0, 90, 180, 270), which
     * is how far the drawn macro has been turned from the scan; 0 without an open project entry.
     */
    @SuppressWarnings("unchecked")
    private static int currentSlideRotation() {
        try {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui != null && gui.getProject() != null && gui.getImageData() != null) {
                Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());
                if (entry != null) {
                    return ImageMetadataManager.getRotationDeg(entry);
                }
            }
        } catch (Exception ignored) {
            // no open entry: the scan's own orientation
        }
        return 0;
    }

    /**
     * The PER-SLIDE placement of the currently open entry ({@code A}/{@code B}),
     * or the scope-wide default when there is no open project entry.
     */
    @SuppressWarnings("unchecked")
    private static String currentSlidePlacement() {
        try {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui != null && gui.getProject() != null && gui.getImageData() != null) {
                Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());
                if (entry != null) {
                    return ImageMetadataManager.getSlideInsertion(entry);
                }
            }
        } catch (Exception ignored) {
            // fall through to the scope default
        }
        return LightPathModel.slideInsertion();
    }

    /** Re-apply the canvas flip when a slide-placement drop-down changes and Stage View is showing. */
    private void reapplyStageViewFlip() {
        if (canvas != null && applyFlipsCheckbox != null && !applyFlipsCheckbox.isSelected()) {
            boolean[] axes = resolveViewFlipAxes(false);
            canvas.setFlipsApplied(axes[0] || axes[1], axes[0], axes[1]);
        }
    }

    /**
     * Resolve the whole-canvas {flipX, flipY} for a given view. Camera View and Stage View are two
     * independent absolute orientations of the map:
     *
     * <ul>
     *   <li><b>Camera View</b> -- {@link #resolveCurrentFlipAxes()} (camera orientation XOR optical
     *       flip), matching the Live Viewer / acquisition image.</li>
     *   <li><b>Stage View</b> -- {@link #stageViewFlipFlags()} (the slide-180 rotation only),
     *       matching the slide as it physically sits on the stage.</li>
     * </ul>
     *
     * <p>While slot previews are shown (orientation check), returns identity -- the previews are
     * authored in their own frame and must not be re-flipped.
     *
     * @param cameraView {@code true} for Camera View, {@code false} for Stage View
     * @return {@code {flipX, flipY}}; never null
     */
    private boolean[] resolveViewFlipAxes(boolean cameraView) {
        if (savedApplyFlipsState != null) {
            return new boolean[] {false, false};
        }
        return cameraView ? resolveCurrentFlipAxes() : stageViewFlipFlags();
    }

    /**
     * The active preset's macro flip, {@code {flipX, flipY}}; identity when no preset or the
     * preset predates the flip state. Quiet: {@link #resolveMacroPresetFlip()} is the overlay
     * path and says when it falls back.
     */
    private boolean[] activePresetMacroFlip() {
        if (activePreset != null && activePreset.hasFlipState()) {
            return new boolean[] {
                Boolean.TRUE.equals(activePreset.getFlipMacroX()), Boolean.TRUE.equals(activePreset.getFlipMacroY())
            };
        }
        return new boolean[] {false, false};
    }

    /**
     * Resolve the {flipX, flipY} optical flip for the macro overlay <em>image</em>
     * from the active source preset ({@code flipMacroX/Y}).
     *
     * <p>This is the macro image's orientation relative to the stage frame and is
     * applied to the macro pixels only; the whole-canvas camera flip
     * ({@link #resolveCurrentFlipAxes()}) then carries the placed overlay into the
     * displayed frame. Kept separate from the camera flip because optical flip and
     * stage/camera orientation are independent (see the module CLAUDE.md
     * "Coordinate system terminology"); conflating them via XOR was the prior bug.
     *
     * @return {@code {flipMacroX, flipMacroY}} from {@link #activePreset}, or
     *         {@code {false, false}} when no preset with flip state is selected
     */
    private boolean[] resolveMacroPresetFlip() {
        if (activePreset != null && activePreset.hasFlipState()) {
            return activePresetMacroFlip();
        }
        // Falling through to no-flip is only correct when the scope genuinely has no optical flip.
        // On a flip-needing scope it silently renders the macro mirrored against the camera, which
        // looks exactly like a broken Camera View checkbox rather than a missing preset -- so say
        // which of the two situations produced the (false, false).
        logger.warn(
                "Macro overlay: no macro flip resolved -- activePreset={}, hasFlipState={}. "
                        + "The macro will render UNFLIPPED. If this scope has an optical flip "
                        + "(any preset with flipMacroX/Y set), the macro will not match the camera; "
                        + "pick the source scanner in the Stage Map Source dropdown, or re-save the "
                        + "preset so it records both flipMacroX and flipMacroY.",
                activePreset != null ? activePreset.getName() : "(none)",
                activePreset != null && activePreset.hasFlipState());
        return new boolean[] {false, false};
    }

    private void startPositionPolling() {
        if (isPolling) {
            return;
        }

        // Use a daemon thread so it won't prevent JVM shutdown
        positionPoller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "StageMap-PositionPoller");
            t.setDaemon(true);
            return t;
        });
        positionPoller.scheduleAtFixedRate(this::pollPosition, 0, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
        isPolling = true;

        logger.debug("Started position polling ({}ms interval)", POLL_INTERVAL_MS);
    }

    private void stopPositionPolling() {
        if (positionPoller != null && !positionPoller.isShutdown()) {
            positionPoller.shutdownNow();
            isPolling = false;
            logger.debug("Stopped position polling");
        }
    }

    private void pollPosition() {
        // Skip updates if window is not visible or dialogs are showing
        if (dialogShowing || stage == null || !stage.isShowing()) {
            return;
        }

        // After too many consecutive errors (microscope off or disconnected), try only every few
        // seconds instead of every tick, so polling comes back by itself when the microscope does.
        if (!shouldPoll(consecutiveErrors, ++pollTick)) {
            return;
        }

        try {
            MicroscopeController controller = MicroscopeController.getInstance();
            double[] pos = controller.getStagePositionXY();

            if (pos != null && pos.length >= 2) {
                // Reset error counter on success
                if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                    logger.info("Stage Map position polling resumed: the stage answers again");
                }
                consecutiveErrors = 0;

                Platform.runLater(() -> {
                    // Double-check state on FX thread
                    if (dialogShowing || stage == null || !stage.isShowing()) {
                        return;
                    }
                    canvas.updatePosition(pos[0], pos[1]);
                    positionLabel.setText(String.format("Pos: %.1f, %.1f um", pos[0], pos[1]));
                    statusLabel.setText("");
                    statusLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");

                    // Update target label based on mouse position
                    double[] target = canvas.getTargetPosition();
                    if (target != null) {
                        StageInsert insert = insertComboBox.getValue();
                        boolean isLegal = insert != null && insert.isPositionLegal(target[0], target[1]);
                        targetLabel.setText(String.format("Target: %.1f, %.1f", target[0], target[1]));
                        targetLabel.setStyle(
                                isLegal
                                        ? "-fx-text-fill: " + ThemeColors.INFO + ";"
                                        : "-fx-text-fill: " + ThemeColors.WARNING + ";");
                    } else {
                        targetLabel.setText("");
                    }
                });

                // Update FOV if available
                if (!dialogShowing && stage != null && stage.isShowing()) {
                    updateFOV();
                }
            } else {
                // null position is also an error
                handlePollingError(null);
            }

        } catch (Exception e) {
            handlePollingError(e);
        }
    }

    private void handlePollingError(Exception e) {
        // Aux reconnect cooldown is a transient back-off imposed by the
        // socket client when the auxiliary channel is contended (e.g. during
        // an active acquisition). It is not a disconnection -- don't let it
        // trip the Disconnected state. Just skip this cycle and retry later.
        if (e != null && isCooldownError(e)) {
            return;
        }
        consecutiveErrors++;

        // Only update UI once when we hit the error threshold
        if (consecutiveErrors == MAX_CONSECUTIVE_ERRORS) {
            // Include the actual cause so failures are diagnosable. The per-call
            // path logs at debug only (to avoid flood), so without this the user
            // has no signal about WHY polling failed -- common case is aux
            // socket down while primary stays up (green status is misleading).
            if (e != null) {
                logger.warn(
                        "Stage Map polling paused after {} consecutive errors - last error: {}: {}",
                        MAX_CONSECUTIVE_ERRORS,
                        e.getClass().getSimpleName(),
                        e.getMessage());
            } else {
                logger.warn(
                        "Stage Map polling paused after {} consecutive errors - microscope returned null position",
                        MAX_CONSECUTIVE_ERRORS);
            }
            Platform.runLater(() -> {
                if (stage != null && stage.isShowing() && !dialogShowing) {
                    // Do NOT hide the canvas. StageMapCanvas now uses
                    // WritableImage+Shape and explicitly does not suffer the
                    // texture-corruption class of bug the prior Canvas-based
                    // implementation did (see its class javadoc and
                    // isTextureCorrupted()), so there is no render loop to
                    // suppress. Hiding the canvas wiped the macro overlay,
                    // slide rect, and insert outline -- exactly what the user
                    // wants to keep seeing when live position polling breaks.
                    statusLabel.setText("Stage not answering - retrying every few seconds");
                    statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
                }
            });
        }
    }

    private static boolean isCooldownError(Throwable t) {
        while (t != null) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("cooldown")) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    /** Polls between pauses: every tick while healthy, one tick in {@link #PAUSED_PROBE_EVERY} after them. */
    static boolean shouldPoll(int consecutiveErrors, long tick) {
        return consecutiveErrors < MAX_CONSECUTIVE_ERRORS || tick % PAUSED_PROBE_EVERY == 0;
    }

    /** Ticks between tries while paused (25 x 200 ms = 5 s). */
    static final int PAUSED_PROBE_EVERY = 25;

    private long pollTick = 0;

    /**
     * Resets the error counter and resumes polling at full rate. Called when the server accepts
     * the configuration again (a reconnect).
     */
    public void resetPollingErrors() {
        consecutiveErrors = 0;
        logger.info("Stage Map polling errors reset");
    }

    private void updateFOV() {
        try {
            MicroscopeConfigManager config =
                    MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());

            if (config == null) return;

            // Get current modality, objective, and detector to calculate FOV
            String modality = config.getString("microscope", "modality");
            String objective = config.getString("microscope", "objective_in_use");
            String detector = config.getString("microscope", "detector_in_use");

            if (modality != null && objective != null && detector != null) {
                double[] fov = config.getModalityFOV(modality, objective, detector);
                if (fov != null && fov.length >= 2) {
                    Platform.runLater(() -> canvas.updateFOV(fov[0], fov[1]));
                }
            }
        } catch (Exception e) {
            // FOV display is optional, don't log errors
        }
    }

    /**
     * Makes the next Shift+click on the Stage Map (if it is open) report the stage point under the
     * cursor to {@code pick} rather than move there; double-clicks still move the stage. Used by the one-click rough alignment.
     */
    public static void armPositionPick(java.util.function.Consumer<double[]> pick) {
        Platform.runLater(() -> {
            StageMapWindow w = instance;
            if (w != null && w.canvas != null) {
                w.canvas.setPositionPick(pick);
                w.statusLabel.setText("Shift+click the spot the stage is on, on the slide overview");
                w.statusLabel.setStyle("-fx-text-fill: " + ThemeColors.WARNING + ";");
            }
        });
    }

    /** Clears a pick {@link #armPositionPick} set and not yet used. */
    public static void disarmPositionPick() {
        Platform.runLater(() -> {
            StageMapWindow w = instance;
            if (w != null && w.canvas != null) {
                w.canvas.setPositionPick(null);
                w.statusLabel.setText("");
                w.statusLabel.setStyle("");
            }
        });
    }

    private void handleCanvasClick(double stageX, double stageY) {
        // Block navigation during active acquisition. The local flag can
        // desync from the server if a cancellation path skips the cleanup
        // hook (e.g. a sync exception between setAcquisitionActive(true)
        // and the whenComplete registration). Verify against the server
        // before refusing -- this turns the local flag into an advisory
        // cache and makes the server's STATUS authoritative.
        if (MicroscopeController.getInstance().isAcquisitionActive()) {
            statusLabel.setText("Verifying acquisition state...");
            statusLabel.setStyle("-fx-text-fill: " + ThemeColors.WARNING + ";");
            new Thread(
                            () -> {
                                boolean stillActive;
                                try {
                                    stillActive =
                                            MicroscopeController.getInstance().isAcquisitionReallyActive();
                                } catch (Exception ex) {
                                    // STATUS check failed -- can't prove the flag is stale,
                                    // so honor the cached value and stay locked.
                                    logger.warn(
                                            "Could not verify acquisition state (treating as active): {}",
                                            ex.getMessage());
                                    stillActive = true;
                                }
                                final boolean blocked = stillActive;
                                Platform.runLater(() -> {
                                    if (blocked) {
                                        statusLabel.setText("Locked during acquisition");
                                        statusLabel.setStyle("-fx-text-fill: " + ThemeColors.WARNING + ";");
                                    } else {
                                        // Stale flag was cleared inside the controller. Re-fire
                                        // the click so the user's intended move actually happens.
                                        statusLabel.setText("");
                                        statusLabel.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");
                                        handleCanvasClick(stageX, stageY);
                                    }
                                });
                            },
                            "StageMap-AcqStateVerify")
                    .start();
            return;
        }

        StageInsert insert = insertComboBox.getValue();
        if (insert == null) {
            logger.warn("No insert selected for stage movement");
            return;
        }

        // Check if position is within the aperture/insert bounds.
        // Note: The aperture calibration points define the primary clickable area.
        // The stage.limits values in config are NOT accurate hardware limits.
        //
        // For inserts with an outer outline (a petri dish body around its imaging
        // well), the well is smaller than the dish. Limiting clicks to the well
        // makes edge calibration painful, so positions between the well and the
        // dish outline are ALLOWED with a once-per-session caution; only clicks
        // past the dish body are blocked. Plain slides (no outline) keep the
        // strict aperture gate.
        if (!insert.isPositionInInsert(stageX, stageY)) {
            boolean withinDishBody = insert.hasOutline() && insert.isPositionInOutline(stageX, stageY);
            if (withinDishBody) {
                logger.info(
                        "Click at ({}, {}) is outside the well but within the dish body of insert '{}'",
                        String.format("%.1f", stageX),
                        String.format("%.1f", stageY),
                        insert.getId());
                if (!outsideApertureWarningShownThisSession) {
                    boolean confirmed = showOutsideApertureWarning(stageX, stageY);
                    if (!confirmed) {
                        return;
                    }
                    outsideApertureWarningShownThisSession = true;
                }
            } else {
                logger.warn(
                        "Invalid position clicked: ({}, {}) - outside {} for insert '{}'",
                        String.format("%.1f", stageX),
                        String.format("%.1f", stageY),
                        insert.hasOutline() ? "dish body" : "aperture",
                        insert.getId());
                showWarning(
                        "Invalid Position",
                        insert.hasOutline()
                                ? "The selected position is past the dish body outline.\n"
                                        + "Please select a position within the dish."
                                : "The selected position is outside the visible aperture.\n"
                                        + "Please select a position within the stage insert area.");
                return;
            }
        }

        // First movement warning
        if (!movementWarningShownThisSession) {
            boolean confirmed = showFirstMovementWarning(stageX, stageY);
            if (!confirmed) {
                return;
            }
            movementWarningShownThisSession = true;
        }

        // Execute the move
        executeMove(stageX, stageY);
    }

    /**
     * Caution shown the first time this session that the user clicks past the
     * imaging well into the surrounding dish body. Confirms once, then allows
     * subsequent out-of-well moves silently (needed for well-edge calibration).
     */
    private boolean showOutsideApertureWarning(double targetX, double targetY) {
        dialogShowing = true;
        try {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.setTitle("Outside Imaging Well");
            alert.setHeaderText("Moving Outside the Imaging Well");
            alert.setContentText(String.format(
                    "Target position: (%.1f, %.1f) um\n\n"
                            + "This position is outside the imaging well but still within the\n"
                            + "dish body. Moving here is allowed (e.g. to calibrate the well\n"
                            + "edge), but there may be no coverslip or sample under the\n"
                            + "objective. Watch clearance.\n\n"
                            + "This warning will not appear again this session.",
                    targetX, targetY));

            ButtonType moveButton = new ButtonType("Move Stage", ButtonBar.ButtonData.OK_DONE);
            ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
            alert.getButtonTypes().setAll(moveButton, cancelButton);

            // StageMap is always-on-top; helper parents + raises the alert.
            Optional<ButtonType> result = UIFunctions.showAlertOverParent(alert, stage);
            return result.isPresent() && result.get() == moveButton;
        } finally {
            dialogShowing = false;
        }
    }

    private boolean showFirstMovementWarning(double targetX, double targetY) {
        dialogShowing = true;
        try {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.setTitle("Confirm Stage Movement");
            alert.setHeaderText("First Stage Movement This Session");
            alert.setContentText(String.format(
                    "You are about to move the microscope stage.\n\n" + "Target position: (%.1f, %.1f) um\n\n"
                            + "IMPORTANT: Before moving, ensure:\n"
                            + "- The objective turret has adequate clearance\n"
                            + "- Lower-power objectives won't collide with the sample\n"
                            + "- The slide is properly secured in the insert\n\n"
                            + "This warning will not appear again this session.",
                    targetX, targetY));

            ButtonType moveButton = new ButtonType("Move Stage", ButtonBar.ButtonData.OK_DONE);
            ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
            alert.getButtonTypes().setAll(moveButton, cancelButton);

            // StageMap is always-on-top; helper parents + raises the alert.
            Optional<ButtonType> result = UIFunctions.showAlertOverParent(alert, stage);
            return result.isPresent() && result.get() == moveButton;
        } finally {
            dialogShowing = false;
        }
    }

    private void executeMove(double targetX, double targetY) {
        logger.info("Moving stage to ({}, {})", targetX, targetY);
        statusLabel.setText("Moving...");
        statusLabel.setStyle("-fx-text-fill: " + ThemeColors.WARNING + ";");

        // The move is sent from a background thread: on the FX thread it waited for
        // the auxiliary socket, which a slow or absent server holds for its whole
        // read timeout, and every window froze meanwhile. The position updates on
        // the next poll cycle.
        Thread mover = new Thread(
                () -> {
                    try {
                        MicroscopeController.getInstance().moveStageXY(targetX, targetY);
                    } catch (Exception e) {
                        logger.error("Failed to move stage: {}", e.getMessage(), e);
                        showError("Movement Failed", "Failed to move stage: " + e.getMessage());
                        Platform.runLater(() -> {
                            statusLabel.setText("Move failed");
                            statusLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
                        });
                    }
                },
                "StageMap-Move");
        mover.setDaemon(true);
        mover.start();
    }

    private void showWarning(String title, String message) {
        Platform.runLater(() -> {
            dialogShowing = true;
            try {
                Alert alert = new Alert(Alert.AlertType.WARNING);
                alert.setTitle(title);
                alert.setHeaderText(null);
                alert.setContentText(message);
                UIFunctions.showAlertOverParent(alert, stage);
            } finally {
                dialogShowing = false;
            }
        });
    }

    private void showError(String title, String message) {
        Platform.runLater(() -> {
            dialogShowing = true;
            try {
                Alert alert = new Alert(Alert.AlertType.ERROR);
                alert.setTitle(title);
                alert.setHeaderText(null);
                alert.setContentText(message);
                UserErrors.logAlert(logger, alert);
                UIFunctions.showAlertOverParent(alert, stage);
            } finally {
                dialogShowing = false;
            }
        });
    }

    /**
     * Resets the session warning flag. Primarily for testing.
     */
    public static void resetWarningFlag() {
        movementWarningShownThisSession = false;
        outsideApertureWarningShownThisSession = false;
    }

    // ========== Macro Overlay Methods ==========

    /**
     * Registers a listener for QuPath image changes to update macro overlay availability.
     */
    private void registerImageChangeListener() {
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null) {
            imageChangeListener = (obs, oldImage, newImage) -> {
                logger.info("Image changed in QuPath viewer - rechecking macro overlay availability");
                onOpenedImageChanged();
                checkMacroOverlayAvailability();
            };
            gui.imageDataProperty().addListener(imageChangeListener);
            logger.info("Registered image change listener for macro overlay updates");

            // Initial check
            logger.info("Running initial macro overlay availability check...");
            checkMacroOverlayAvailability();
        } else {
            logger.warn("QuPath GUI not available - cannot register image change listener for macro overlay");
        }
    }

    /**
     * Unregisters the image change listener to prevent memory leaks.
     */
    private void unregisterImageChangeListener() {
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && imageChangeListener != null) {
            gui.imageDataProperty().removeListener(imageChangeListener);
            imageChangeListener = null;
            logger.debug("Unregistered image change listener");
        }
    }

    /**
     * Checks if a macro overlay is available for the current QuPath image
     * and updates the checkbox state accordingly.
     */
    private void checkMacroOverlayAvailability() {
        Platform.runLater(() -> {
            logger.info("Checking macro overlay availability...");
            currentMacroImage = null;
            currentMacroSlideCentreUm = null;
            currentMacroAlignmentDate = null;
            currentMacroGreenBoxCentre = null;
            if (canvas != null) canvas.setNoAlignmentMessageVisible(false);
            currentMacroTransform = null;
            currentMacroSampleName = null;
            currentMacroScannerName = null;
            currentMacroAnchorMacroX = Double.NaN;
            currentMacroAnchorMacroY = Double.NaN;
            currentMacroAnchorStageX = Double.NaN;
            currentMacroAnchorStageY = Double.NaN;
            currentMacroPresetPixelSizeUm = Double.NaN;

            // Multi-slot slide holders (e.g. quad_v): a single macro belongs to ONE slot,
            // but the single-macro overlay is positioned/scaled as if the slide fills the
            // whole insert -- on a 4-slot holder it renders as one horizontal slide spanning
            // all four positions, which is wrong and misleading. The correct per-slot macro
            // rendering is the separate "macros at slots" Stage Map view; until that exists,
            // disable the single-macro overlay for multi-slot holders rather than draw the
            // spanning artifact. Single-slide inserts are unaffected.
            StageInsert selectedInsert = insertComboBox != null ? insertComboBox.getValue() : null;
            if (selectedInsert != null
                    && selectedInsert.getSlides() != null
                    && selectedInsert.getSlides().size() > 1) {
                logger.info(
                        "Macro overlay disabled for multi-slot holder '{}' ({} slots): "
                                + "single-macro overlay would span all slots",
                        selectedInsert.getName(),
                        selectedInsert.getSlides().size());
                macroOverlayCheckbox.setSelected(false);
                macroOverlayCheckbox.setDisable(true);
                macroOverlayCheckbox.setTooltip(new Tooltip("Macro overlay is disabled for multi-slot slide holders.\n"
                        + "A single macro belongs to one slot, but this overlay would\n"
                        + "stretch it across all slots as one horizontal slide.\n"
                        + "Per-slot macro display is handled separately."));
                if (canvas != null) canvas.clearMacroOverlay();
                return;
            }

            // Always refresh activePreset from disk so a recently-saved alignment is picked
            // up on the next overlay refresh. Without this, the in-memory preset object
            // cached at Stage Map open time would shadow newer anchor metadata that the
            // alignment workflow just wrote to saved_transforms.json.
            try {
                String src = sourceComboBox != null ? sourceComboBox.getValue() : null;
                String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                if (src != null && !src.isEmpty() && configPath != null && !configPath.isEmpty()) {
                    MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
                    String target = mgr != null ? mgr.getMicroscopeName() : null;
                    AffineTransformManager refreshed = new AffineTransformManager(new File(configPath).getParent());
                    AffineTransformManager.TransformPreset fresh = refreshed.getBestPresetForPair(src, target);
                    if (fresh != null) {
                        activePreset = fresh;
                    }
                }
            } catch (Exception e) {
                logger.debug("Could not refresh activePreset before macro overlay check: {}", e.getMessage());
            }

            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui == null) {
                logger.info("Macro overlay: QuPath GUI not available");
                macroOverlayCheckbox.setDisable(true);
                macroOverlayCheckbox.setSelected(false);
                if (canvas != null) canvas.clearMacroOverlay();
                return;
            }
            if (gui.getProject() == null) {
                logger.info("Macro overlay: no project open");
                macroOverlayCheckbox.setDisable(true);
                macroOverlayCheckbox.setSelected(false);
                if (canvas != null) canvas.clearMacroOverlay();
                return;
            }
            if (gui.getImageData() == null) {
                logger.info("Macro overlay: no image selected in viewer");
                macroOverlayCheckbox.setDisable(true);
                macroOverlayCheckbox.setSelected(false);
                if (canvas != null) canvas.clearMacroOverlay();
                return;
            }

            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();

            // Get sample name for lookup
            String sampleName = getSampleNameForCurrentImage(gui, project);

            if (sampleName == null || sampleName.isEmpty()) {
                macroOverlayCheckbox.setDisable(true);
                macroOverlayCheckbox.setSelected(false);
                if (canvas != null) canvas.clearMacroOverlay();
                logger.info("Macro overlay: no sample name resolved for current image - checkbox disabled");
                showNoAlignmentMessageIfMacro(gui);
                return;
            }

            logger.info("Macro overlay: resolved sample name '{}', loading data...", sampleName);
            currentMacroSlideCentreUm = AffineTransformManager.loadSlideCentre(project, sampleName);
            currentMacroAlignmentDate = AffineTransformManager.getSlideAlignmentDate(project, sampleName);

            // Re-resolve activePreset from disk: AffineTransformManager is not a
            // singleton, so the saved-transforms file can change underneath us
            // (e.g. after a Microscope Alignment run wrote a new preset with
            // anchor metadata). Reading the cached activePreset would otherwise
            // serve the pre-save copy and force the 4-corner placement
            // path even though the new preset has anchor data.
            try {
                String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                String selectedSource = sourceComboBox != null ? (String) sourceComboBox.getValue() : null;
                MicroscopeConfigManager mcm = MicroscopeConfigManager.getInstanceIfAvailable();
                String targetMicroscope = (mcm != null) ? mcm.getMicroscopeName() : null;
                if (configPath != null && !configPath.isEmpty() && selectedSource != null && targetMicroscope != null) {
                    AffineTransformManager fresh = new AffineTransformManager(new File(configPath).getParent());
                    AffineTransformManager.TransformPreset refreshed =
                            fresh.getBestPresetForPair(selectedSource, targetMicroscope);
                    if (refreshed != null) {
                        activePreset = refreshed;
                    }
                }
            } catch (Exception e) {
                logger.warn("Macro overlay: failed to refresh activePreset from disk: {}", e.getMessage());
            }

            // Use the preset resolved by the Source dropdown. activePreset is the
            // most-recent (sourceScanner -> currentMicroscope) match.
            AffineTransform overlayTransform = null;
            String scannerName = null;
            if (activePreset != null) {
                overlayTransform = activePreset.getTransform();
                scannerName = activePreset.getMountingMethod();
                logger.info(
                        "Macro overlay: using preset '{}' (scanner: {}, scale: {} um/px)",
                        activePreset.getName(),
                        scannerName,
                        String.format("%.4f", overlayTransform.getScaleX()));
            } else {
                logger.info("Macro overlay: no source selected / no matching preset for this microscope");
            }

            // Load macro image. Prefer raw macro from QuPath (process on-the-fly with
            // scanner-specific cropping + flip), fall back to saved _alignment.png.
            BufferedImage macroImage = null;
            if (overlayTransform != null) {
                macroImage = loadAndProcessMacroImage(gui, project, sampleName, scannerName);
            }

            logger.info(
                    "Macro overlay: macroImage={}, overlayTransform={}",
                    macroImage != null ? macroImage.getWidth() + "x" + macroImage.getHeight() : "null",
                    overlayTransform != null
                            ? String.format(
                                    "scale(%.4f, %.4f) translate(%.1f, %.1f)",
                                    overlayTransform.getScaleX(),
                                    overlayTransform.getScaleY(),
                                    overlayTransform.getTranslateX(),
                                    overlayTransform.getTranslateY())
                            : "null");

            if (macroImage != null && overlayTransform != null) {
                if (currentMacroSlideCentreUm != null) {
                    currentMacroGreenBoxCentre = findGreenBoxCentre(macroImage);
                }
                currentMacroImage = macroImage;
                currentMacroTransform = overlayTransform;
                currentMacroSampleName = sampleName;
                currentMacroScannerName = scannerName;
                // Pull the anchor metadata if the preset has it; presets without it
                // return NaN here, which causes StageMapCanvas to fall back to
                // the 4-corner placement path.
                if (activePreset != null && activePreset.hasOverlayAnchor()) {
                    currentMacroAnchorMacroX = activePreset.getGreenBoxDisplayCenterX();
                    currentMacroAnchorMacroY = activePreset.getGreenBoxDisplayCenterY();
                    currentMacroAnchorStageX = activePreset.getStageAnchorX();
                    currentMacroAnchorStageY = activePreset.getStageAnchorY();
                    currentMacroPresetPixelSizeUm = activePreset.getMacroPixelSizeUm();
                    logger.info(
                            "Macro overlay anchor from preset: macro=({}, {}), stage=({}, {}), pixelSize={} um",
                            String.format("%.2f", currentMacroAnchorMacroX),
                            String.format("%.2f", currentMacroAnchorMacroY),
                            String.format("%.2f", currentMacroAnchorStageX),
                            String.format("%.2f", currentMacroAnchorStageY),
                            String.format("%.4f", currentMacroPresetPixelSizeUm));
                } else {
                    currentMacroAnchorMacroX = Double.NaN;
                    currentMacroAnchorMacroY = Double.NaN;
                    currentMacroAnchorStageX = Double.NaN;
                    currentMacroAnchorStageY = Double.NaN;
                    currentMacroPresetPixelSizeUm = Double.NaN;
                    logger.info(
                            "Macro overlay anchor: preset has no anchor metadata (legacy preset) -- 4-corner placement will be used");
                }
                macroOverlayCheckbox.setDisable(false);
                logger.info("Macro overlay available for sample '{}' - checkbox enabled", sampleName);

                // Auto-select the overlay when a macro image is detected.
                // This fires the selectedProperty listener which calls applyMacroOverlayToCanvas().
                if (!macroOverlayCheckbox.isSelected()) {
                    logger.info("Macro overlay auto-enabled (macro image detected for '{}')", sampleName);
                    macroOverlayCheckbox.setSelected(true);
                } else {
                    // Already selected (e.g., user toggled manually) -- just refresh
                    logger.info("Macro overlay checkbox already selected - refreshing overlay");
                    applyMacroOverlayToCanvas();
                }
            } else {
                macroOverlayCheckbox.setDisable(true);
                macroOverlayCheckbox.setSelected(false);
                if (canvas != null) canvas.clearMacroOverlay();
                if (macroImage == null && overlayTransform == null) {
                    logger.info(
                            "Macro overlay: NEITHER macro image nor preset transform available - checkbox disabled");
                } else if (macroImage == null) {
                    logger.info(
                            "Macro overlay: preset transform found but NO macro image for '{}' - checkbox disabled",
                            sampleName);
                } else {
                    logger.info(
                            "Macro overlay: macro image found but NO preset transform available - checkbox disabled");
                }
                if (overlayTransform == null) {
                    showNoAlignmentMessageIfMacro(gui);
                }
            }
        });
    }

    /**
     * Shows the "No alignment found" message when the open slide has a macro image. A slide
     * without one has nothing to align, so the map stays quiet for it.
     */
    private void showNoAlignmentMessageIfMacro(QuPathGUI gui) {
        if (canvas == null || gui == null || gui.getImageData() == null) {
            return;
        }
        boolean hasMacro;
        try {
            hasMacro = MacroImageUtility.retrieveMacroImage(gui) != null;
        } catch (Exception e) {
            logger.debug("Macro overlay: could not check for a macro image: {}", e.getMessage());
            hasMacro = false;
        }
        canvas.setNoAlignmentMessageVisible(hasMacro);
        if (hasMacro) {
            logger.info(
                    "Macro overlay: the slide has a macro image but no alignment for source '{}' - "
                            + "showing the No alignment found message",
                    sourceComboBox != null ? sourceComboBox.getValue() : null);
        }
    }

    /**
     * Loads and processes the macro image for overlay display.
     *
     * <p>Prefers the raw macro from QuPath's associated images. Falls back to the saved
     * {@code _alignment.png} if no raw macro is available (e.g., flipped duplicate images
     * don't expose the original image's associated images).
     *
     * <p>Regardless of source, scanner-specific cropping and flip preferences are applied.
     * An already-cropped image (dimensions matching the expected crop result) will not be
     * double-cropped.
     *
     * @param gui         The QuPath GUI instance
     * @param project     The current project
     * @param sampleName  The sample name for fallback lookup
     * @param scannerName The scanner that produced the macro (from the preset), may be null
     * @return The processed macro image, or null if not available
     */
    private BufferedImage loadAndProcessMacroImage(
            QuPathGUI gui, Project<BufferedImage> project, String sampleName, String scannerName) {

        // Try to get the macro image from any available source.
        // For flipped entries (TransformedServer), associated images are not exposed,
        // so we trace back to the original entry and read its macro directly.
        // This ensures both base and flipped images use the exact same raw macro.
        BufferedImage macroImage = MacroImageUtility.retrieveMacroImage(gui);
        String source;

        if (macroImage != null) {
            source = "QuPath associated images";
            logger.info(
                    "Macro overlay: loaded raw macro ({}x{}) from {}",
                    macroImage.getWidth(),
                    macroImage.getHeight(),
                    source);
        } else {
            // Current image has no associated images (typical for flipped duplicates).
            // Look up the original entry via metadata and load its macro.
            macroImage = loadMacroFromOriginalEntry(gui, project);
            if (macroImage != null) {
                source = "original entry associated images";
                logger.info(
                        "Macro overlay: loaded raw macro ({}x{}) from {}",
                        macroImage.getWidth(),
                        macroImage.getHeight(),
                        source);
            } else {
                logger.info("Macro overlay: no macro image available");
                return null;
            }
        }

        // Apply scanner-specific cropping if scanner name is known.
        if (scannerName != null) {
            try {
                MacroImageUtility.CroppedMacroResult cropped =
                        MacroImageUtility.cropToSlideArea(macroImage, scannerName);
                macroImage = cropped.getCroppedImage();
                logger.info(
                        "Macro overlay: cropped to {}x{} (offset: {}, {})",
                        macroImage.getWidth(),
                        macroImage.getHeight(),
                        cropped.getCropOffsetX(),
                        cropped.getCropOffsetY());
            } catch (Exception e) {
                logger.warn("Macro overlay: failed to crop macro from {}: {}", source, e.getMessage());
            }
        }

        // Apply optical flip for Stage Map display.
        // The macro is always raw (from associated images, either current or original entry).
        //
        // Optical flip (preset.flipMacroX/Y) and stage axis inversion are INDEPENDENT --
        // see qupath-extension-qpsc/CLAUDE.md "Coordinate system terminology". Optical
        // flip changes which way the macro pixels render; stage axis inversion changes
        // which way stage commands move. Conflating them via XOR is only coincidence-correct on PPM (where both axes
        // are inverted AND both optical flips are set, so XOR cancels) and breaks as soon
        // as the entry's metadata doesn't line up with the inversion booleans (e.g. opening
        // an unflipped base would produce an unflipped macro overlay even though the preset
        // says flipMacroX=Y=true).
        // Macro IMAGE optical flip = the source preset's flipMacroX/Y ONLY (not
        // the camera flip). This orients the raw macro pixels into the stage
        // frame; the whole-canvas camera mirror (resolveCurrentFlipAxes) then
        // carries the placed overlay into the displayed frame. Using the
        // camera-XOR-macro composite here (the previous code) flipped the macro
        // twice and left it effectively unflipped even when the preset says
        // flipMacroX=Y=true (the PPM MetroHealth_142 case described above).
        boolean[] resolved = resolveMacroPresetFlip();
        boolean flipX = resolved[0];
        boolean flipY = resolved[1];
        logger.info("Macro overlay: optical flip from preset = ({}, {})", flipX, flipY);

        if (flipX || flipY) {
            macroImage = MacroImageUtility.flipMacroImage(macroImage, flipX, flipY);
        }

        return macroImage;
    }

    /**
     * Loads the raw macro image by tracing the current entry's metadata chain
     * back to the base (source) image that has associated images.
     *
     * <p>This handles flipped duplicates, sub-acquisitions, and any other derived
     * image entries that trace back to an original slide scan. The lookup uses:
     * <ol>
     *   <li>{@code base_image} metadata - the root source image name (covers all derived images)</li>
     *   <li>{@code original_image_id} metadata - direct parent for flipped entries</li>
     * </ol>
     *
     * @param gui     The QuPath GUI instance
     * @param project The current project
     * @return The raw macro image from the source entry, or null if not found
     */
    private BufferedImage loadMacroFromOriginalEntry(QuPathGUI gui, Project<BufferedImage> project) {
        ImageData<BufferedImage> imageData = gui.getImageData();
        if (imageData == null || project == null) {
            return null;
        }

        ProjectImageEntry<BufferedImage> currentEntry = project.getEntry(imageData);
        if (currentEntry == null) {
            return null;
        }

        // Strategy 1: Use base_image metadata (covers flipped entries AND sub-acquisitions)
        String baseImageName = ImageMetadataManager.getBaseImage(currentEntry);
        if (baseImageName != null && !baseImageName.isEmpty()) {
            logger.info("Macro overlay: tracing base_image='{}' for current entry", baseImageName);
            BufferedImage macro = findMacroByImageName(project, baseImageName);
            if (macro != null) {
                return macro;
            }
        }

        // Strategy 2: Use original_image_id (direct parent for flipped entries)
        String originalId = ImageMetadataManager.getOriginalImageId(currentEntry);
        if (originalId != null) {
            logger.info("Macro overlay: tracing original_image_id='{}' for current entry", originalId);
            for (ProjectImageEntry<BufferedImage> entry : project.getImageList()) {
                if (originalId.equals(entry.getID())) {
                    BufferedImage macro = MacroImageUtility.readMacroFromEntry(entry);
                    if (macro != null) {
                        return macro;
                    }
                    // The original might itself be derived; check its base_image
                    String origBase = ImageMetadataManager.getBaseImage(entry);
                    if (origBase != null && !origBase.isEmpty()) {
                        macro = findMacroByImageName(project, origBase);
                        if (macro != null) {
                            return macro;
                        }
                    }
                    break;
                }
            }
        }

        logger.debug("Macro overlay: no source entry with macro found for current image");
        return null;
    }

    /**
     * Finds an entry by image name (with or without extension) and reads its macro.
     */
    private BufferedImage findMacroByImageName(Project<BufferedImage> project, String targetName) {
        for (ProjectImageEntry<BufferedImage> entry : project.getImageList()) {
            String entryName = entry.getImageName();
            String strippedName = qupath.lib.common.GeneralTools.stripExtension(entryName);
            if (targetName.equals(entryName) || targetName.equals(strippedName)) {
                BufferedImage macro = MacroImageUtility.readMacroFromEntry(entry);
                if (macro != null) {
                    logger.info(
                            "Macro overlay: loaded raw macro ({}x{}) from entry '{}'",
                            macro.getWidth(),
                            macro.getHeight(),
                            entryName);
                    return macro;
                }
            }
        }
        return null;
    }

    /**
     * Applies the macro overlay to the canvas, loading scanner-specific positioning
     * parameters from the scanner config file (pixel_size_um, stagemap_overlay offsets).
     */
    /**
     * The stage shift that moves the preset-placed macro onto this slide's measured position, or
     * null when there is nothing to move it by: no alignment has recorded the slide's center, its
     * green box was not found on the macro, or the preset has no anchor (the
     * 4-corner placement has no single macro pixel to pin).
     */
    private double[] slideShift(double macroPixelSizeUm) {
        if (currentMacroSlideCentreUm == null || currentMacroGreenBoxCentre == null) {
            return null;
        }
        if (Double.isNaN(currentMacroAnchorMacroX)
                || Double.isNaN(currentMacroAnchorMacroY)
                || Double.isNaN(currentMacroAnchorStageX)
                || Double.isNaN(currentMacroAnchorStageY)
                || !(macroPixelSizeUm > 0)) {
            logger.info("Macro overlay: preset has no anchor; drawing it where the preset puts it, "
                    + "not where this slide's alignment does");
            return null;
        }
        double[] presetAt = MacroOverlayPlacement.presetStageOf(
                currentMacroGreenBoxCentre[0],
                currentMacroGreenBoxCentre[1],
                currentMacroAnchorMacroX,
                currentMacroAnchorMacroY,
                currentMacroAnchorStageX,
                currentMacroAnchorStageY,
                macroPixelSizeUm,
                currentMacroTransform.getScaleX(),
                currentMacroTransform.getScaleY());
        double[] shift = MacroOverlayPlacement.shiftOntoSlide(currentMacroSlideCentreUm, presetAt);
        logger.info(
                "Macro overlay: slide '{}' is at stage ({}, {}) um by its alignment; the preset puts its "
                        + "green-box center at ({}, {}); moving the overlay by ({}, {}) um",
                currentMacroSampleName,
                String.format("%.1f", currentMacroSlideCentreUm[0]),
                String.format("%.1f", currentMacroSlideCentreUm[1]),
                String.format("%.1f", presetAt[0]),
                String.format("%.1f", presetAt[1]),
                String.format("%.1f", shift[0]),
                String.format("%.1f", shift[1]));
        return shift;
    }

    /**
     * Center of this slide's green box (the scanned area) on the displayed macro, in its pixels,
     * or null when it is not found. Uses the preset's detection settings, as the alignment that
     * built the slide's transform did. Same frame as the preset's anchor: both are on the macro
     * cropped to the slide and flipped by the preset.
     */
    private double[] findGreenBoxCentre(BufferedImage macro) {
        try {
            GreenBoxDetector.DetectionParams params = activePreset != null && activePreset.getGreenBoxParams() != null
                    ? activePreset.getGreenBoxParams()
                    : new GreenBoxDetector.DetectionParams();
            GreenBoxDetector.DetectionResult found = GreenBoxDetector.detectGreenBox(macro, params);
            if (found == null || found.getDetectedBox() == null) {
                logger.info("Macro overlay: no green box found on the macro; the overlay stays where "
                        + "the preset puts it");
                return null;
            }
            var box = found.getDetectedBox();
            double cx = box.getBoundsX() + box.getBoundsWidth() / 2.0;
            double cy = box.getBoundsY() + box.getBoundsHeight() / 2.0;
            logger.info(
                    "Macro overlay: green box center at macro ({}, {}), confidence {}",
                    String.format("%.1f", cx),
                    String.format("%.1f", cy),
                    String.format("%.2f", found.getConfidence()));
            return new double[] {cx, cy};
        } catch (Exception e) {
            logger.warn("Macro overlay: green box detection failed: {}", e.getMessage());
            return null;
        }
    }

    private void applyMacroOverlayToCanvas() {
        if (canvas == null || currentMacroImage == null || currentMacroTransform == null) {
            return;
        }

        StageInsert insert = insertComboBox.getValue();
        boolean axInvX = insert != null && insert.isXAxisInverted();
        boolean axInvY = insert != null && insert.isYAxisInverted();

        // Load scanner-specific overlay positioning from config
        double pixelSizeUm = 0;
        double xOffsetUm = 0;
        double yOffsetUm = 0;

        if (currentMacroScannerName != null) {
            try {
                String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                File configDir = new File(configPath).getParentFile();
                File scannerConfigFile = new File(configDir, "config_" + currentMacroScannerName + ".yml");

                if (scannerConfigFile.exists()) {
                    Map<String, Object> scannerConfig = YamlMaps.loadYamlFile(scannerConfigFile.getAbsolutePath());

                    Double ps = YamlMaps.getYamlDouble(scannerConfig, "macro", "pixel_size_um");
                    if (ps != null && ps > 0) {
                        pixelSizeUm = ps;
                    }
                    Object macroBlock = scannerConfig.get("macro");
                    Object side = macroBlock instanceof Map<?, ?> m ? m.get("label_side") : null;
                    macroLabelOnRight = side != null
                            && "right".equalsIgnoreCase(side.toString().trim());

                    Double xOff = YamlMaps.getYamlDouble(scannerConfig, "macro", "stagemap_overlay", "x_offset_um");
                    if (xOff != null) {
                        xOffsetUm = xOff;
                    }

                    Double yOff = YamlMaps.getYamlDouble(scannerConfig, "macro", "stagemap_overlay", "y_offset_um");
                    if (yOff != null) {
                        yOffsetUm = yOff;
                    }

                    logger.info(
                            "Macro overlay config for '{}': pixelSize={} um, offset=({}, {}) um",
                            currentMacroScannerName,
                            pixelSizeUm,
                            xOffsetUm,
                            yOffsetUm);
                } else {
                    logger.warn(
                            "Scanner config not found for '{}' - using fit-to-slide fallback", currentMacroScannerName);
                }
            } catch (Exception e) {
                logger.warn(
                        "Failed to load scanner overlay config for '{}': {}", currentMacroScannerName, e.getMessage());
            }
        }

        // Prefer the preset's recorded macroPixelSize when available; this is
        // the value used at alignment time and removes any chance of config
        // drift between alignment and overlay render.
        double effectivePixelSizeUm = !Double.isNaN(currentMacroPresetPixelSizeUm) && currentMacroPresetPixelSizeUm > 0
                ? currentMacroPresetPixelSizeUm
                : pixelSizeUm;

        // Draw the slide where its own alignment says it is, not where the preset's slide lay:
        // move the overlay by the difference at the green-box center (see
        // MacroOverlayPlacement). Applied to both the anchor and the transform, as the canvas
        // uses the anchor and matches the slot with the transform.
        AffineTransform macroTransform = currentMacroTransform;
        double anchorStageX = currentMacroAnchorStageX;
        double anchorStageY = currentMacroAnchorStageY;
        double[] shift = slideShift(effectivePixelSizeUm);
        if (shift != null) {
            double dx = shift[0];
            double dy = shift[1];
            macroTransform = AffineTransform.getTranslateInstance(dx, dy);
            macroTransform.concatenate(currentMacroTransform);
            anchorStageX += dx;
            anchorStageY += dy;
        }

        canvas.setMacroOverlay(
                currentMacroImage,
                macroTransform,
                axInvX,
                axInvY,
                effectivePixelSizeUm,
                xOffsetUm,
                yOffsetUm,
                currentMacroAnchorMacroX,
                currentMacroAnchorMacroY,
                anchorStageX,
                anchorStageY);
    }

    /**
     * Gets the sample name to use for macro lookup.
     * Tries multiple sources: image file name, sample_name metadata, base_image metadata,
     * and follows original_image_id for flipped images.
     *
     * @param gui The QuPath GUI instance
     * @param project The current project
     * @return The sample name, or null if not found
     */
    private String getSampleNameForCurrentImage(QuPathGUI gui, Project<BufferedImage> project) {
        ImageData<BufferedImage> imageData = gui.getImageData();
        if (imageData == null) {
            logger.info("  Sample name lookup: imageData is null");
            return null;
        }

        // First try: actual image file name (how alignments are typically saved)
        String imageName = QPProjectFunctions.getActualImageFileName(imageData);
        logger.info("  Sample name lookup: image file name = '{}'", imageName);

        if (imageName != null && !imageName.isEmpty()) {
            // Check if alignment exists for this name (with extension)
            logger.info("  Trying alignment lookup with full name: '{}'", imageName);
            if (AffineTransformManager.loadSlideAlignment(project, imageName) != null) {
                logger.info("  -> Found alignment using image name: '{}'", imageName);
                return imageName;
            }
            // Also try without extension (new format for base_image compatibility)
            String strippedName = qupath.lib.common.GeneralTools.stripExtension(imageName);
            if (!strippedName.equals(imageName)) {
                logger.info("  Trying alignment lookup with stripped name: '{}'", strippedName);
                if (AffineTransformManager.loadSlideAlignment(project, strippedName) != null) {
                    logger.info("  -> Found alignment using stripped image name: '{}'", strippedName);
                    return strippedName;
                }
            }
        }

        // Second try: get from project entry metadata
        ProjectImageEntry<BufferedImage> entry = project.getEntry(imageData);
        if (entry != null) {
            logger.info("  Project entry found (ID: {}), checking metadata...", entry.getID());

            // Try sample_name metadata
            String sampleName = ImageMetadataManager.getSampleName(entry);
            logger.info("  Metadata sample_name = '{}'", sampleName);
            if (sampleName != null && !sampleName.isEmpty()) {
                logger.info("  Trying alignment lookup with sample_name: '{}'", sampleName);
                if (AffineTransformManager.loadSlideAlignment(project, sampleName) != null) {
                    logger.info("  -> Found alignment using sample_name metadata: '{}'", sampleName);
                    return sampleName;
                }
            }

            // Try base_image metadata
            String baseImage = ImageMetadataManager.getBaseImage(entry);
            logger.info("  Metadata base_image = '{}'", baseImage);
            if (baseImage != null && !baseImage.isEmpty()) {
                logger.info("  Trying alignment lookup with base_image: '{}'", baseImage);
                if (AffineTransformManager.loadSlideAlignment(project, baseImage) != null) {
                    logger.info("  -> Found alignment using base_image metadata: '{}'", baseImage);
                    return baseImage;
                }
            }

            // For flipped images, try original's base_image
            boolean[] parity = ImageMetadataManager.bakedParity(entry);
            boolean isFlipped = parity[0] || parity[1];
            logger.info("  Image is flipped: {}", isFlipped);
            if (isFlipped) {
                String originalId = ImageMetadataManager.getOriginalImageId(entry);
                logger.info("  Original image ID for flipped image: '{}'", originalId);
                if (originalId != null) {
                    for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
                        if (originalId.equals(e.getID())) {
                            String origBase = ImageMetadataManager.getBaseImage(e);
                            logger.info("  Original image's base_image = '{}'", origBase);
                            if (origBase != null && !origBase.isEmpty()) {
                                logger.info("  Trying alignment lookup with original's base_image: '{}'", origBase);
                                if (AffineTransformManager.loadSlideAlignment(project, origBase) != null) {
                                    logger.info(
                                            "  -> Found alignment using original image's base_image: '{}'", origBase);
                                    return origBase;
                                }
                            }
                            break;
                        }
                    }
                }
            }
        } else {
            logger.info("  No project entry found for current imageData");
        }

        // Return image name even if no alignment found (for logging purposes)
        logger.info("  No alignment found via any strategy. Returning image name '{}' as fallback", imageName);
        return imageName;
    }
}
