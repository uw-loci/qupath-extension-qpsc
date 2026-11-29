package qupath.ext.qpsc.ui.stagemap;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Stage map visualization using WritableImage + Shape nodes.
 * <p>
 * This implementation avoids the hardware texture corruption issues that affect
 * Canvas-based rendering when MicroManager's Live Mode is toggled. It uses:
 * <ul>
 *   <li>WritableImage for static background elements (painted via PixelWriter)</li>
 *   <li>JavaFX Shape nodes for dynamic overlays (crosshair, FOV, target)</li>
 * </ul>
 * <p>
 * This design also supports future "live preview scan" functionality where
 * RGB color data can be progressively painted into the WritableImage.
 * <p>
 * Displays:
 * <ul>
 *   <li>Stage insert outline (dark gray rectangle)</li>
 *   <li>Slide positions (light blue rectangles)</li>
 *   <li>Legal/illegal zone overlay (green/red tint)</li>
 *   <li>Current objective position (green crosshair)</li>
 *   <li>Camera field of view (orange rectangle)</li>
 *   <li>Target position on hover (blue dashed crosshair)</li>
 * </ul>
 */
public class StageMapCanvas extends StackPane {

    private static final Logger logger = LoggerFactory.getLogger(StageMapCanvas.class);

    // ========== Colors ==========
    private static final Color BACKGROUND_COLOR = Color.rgb(40, 40, 40);
    private static final Color INSERT_BACKGROUND = Color.rgb(60, 60, 60);
    private static final Color INSERT_BORDER = Color.rgb(100, 100, 100);
    private static final Color SLIDE_FILL = Color.rgb(200, 220, 255);
    private static final Color SLIDE_BORDER = Color.rgb(100, 140, 200);
    private static final Color SLIDE_LABEL = Color.rgb(60, 80, 120);
    private static final Color LEGAL_ZONE = Color.rgb(100, 200, 100, 0.15);
    private static final Color ILLEGAL_ZONE = Color.rgb(200, 100, 100, 0.15);
    private static final Color CROSSHAIR_COLOR = Color.LIME;
    private static final Color FOV_COLOR = Color.ORANGE;
    private static final Color TARGET_COLOR = Color.YELLOW;
    private static final Color TARGET_OUTLINE_COLOR = Color.BLACK;
    private static final Color OUT_OF_BOUNDS_COLOR = Color.rgb(255, 100, 100, 0.8);
    private static final Color LIP_SHADE = Color.rgb(50, 50, 60, 0.45);
    // Outer dish-body outline (e.g. the 35mm wall around a petri-dish well).
    // A muted ring distinct from the bright blue well so the two read as
    // "well inside dish" rather than merging into one circle.
    private static final Color DISH_OUTLINE_COLOR = Color.rgb(150, 150, 160);
    private static final Color BOUNDING_BOX_PREVIEW_FILL = Color.rgb(0, 255, 0, 0.22);
    private static final Color BOUNDING_BOX_PREVIEW_STROKE = Color.LIME;
    private static final Color SEARCH_RANGE_FILL = Color.rgb(255, 120, 0, 0.12);
    private static final Color SEARCH_RANGE_STROKE = Color.rgb(255, 120, 0, 1.0);

    // ========== Rendering Constants ==========
    private static final double CROSSHAIR_RADIUS = 6; // pixels
    private static final double CROSSHAIR_LINE_LENGTH = 20; // pixels
    private static final double CROSSHAIR_GAP = 2; // pixels gap between circle and lines
    private static final double INSERT_PADDING = 20; // pixels padding around insert
    private static final double VIEW_MARGIN_UM = 5000.0; // 5mm margin around slides in view

    // ========== Image Layer ==========
    private WritableImage backgroundImage;
    private ImageView backgroundView;
    private PixelWriter pixelWriter;

    // ========== Shape Overlay Layer ==========
    private Pane overlayPane;

    /**
     * Shown over the map when the open slide has a macro image but no alignment resolves for the
     * selected source. Without it the map is simply empty and nothing says an alignment is what
     * is missing.
     */
    private final javafx.scene.control.Label noAlignmentLabel = buildNoAlignmentLabel();

    private Circle crosshairCircle;
    private Line crosshairLineH1, crosshairLineH2, crosshairLineV1, crosshairLineV2;
    private Rectangle fovRect;
    private Line targetLineHBg, targetLineVBg; // Black backing for contrast
    private Line targetLineH, targetLineV;
    private Rectangle boundingBoxPreviewRect;
    private Rectangle searchRangePreviewRect;
    private List<Rectangle> slideRects = new ArrayList<>();
    private List<Text> slideLabels = new ArrayList<>();
    private Rectangle insertBorderRect;

    // ========== Acquisition Overlay Layer ==========
    private ImageView acquisitionOverlayView;
    private List<AcquisitionThumbnail> acquisitionThumbnails = new ArrayList<>();
    private boolean acquisitionOverlayVisible = false;
    /** null = no filter (paint all loaded thumbnails); otherwise only paint thumbnails whose imageName is in this set. */
    private Set<String> visibleAcquisitionImages = null;

    private static final double ACQUISITION_OVERLAY_OPACITY = 0.7;

    // ========== Macro Overlay Layer ==========
    private ImageView macroOverlayView;
    /** The microscope's own picture of the slide area, in stage coordinates; see {@link #setOverviewImage}. */
    private ImageView overviewView;

    private double overviewXMinUm;
    private double overviewYMinUm;
    private double overviewPixelSizeUm;
    private AffineTransform macroTransform;
    /** Told the macro's baseline sign {sX, sY} whenever the overlay is placed (Stage Map captions). */
    private java.util.function.Consumer<double[]> macroSignListener;

    public void setMacroSignListener(java.util.function.Consumer<double[]> listener) {
        this.macroSignListener = listener;
    }

    private void noteMacroSign(double sX, double sY) {
        if (macroSignListener != null) {
            macroSignListener.accept(new double[] {sX, sY});
        }
    }

    /**
     * Told, whenever the overlay is placed on a single-slide insert, how much of the slide
     * outline the macro leaves uncovered ({X, Y} um, see
     * {@link qupath.ext.qpsc.geometry.MacroOverlayPlacement#uncoveredSlideUm}), and {0, 0}
     * when the overlay is cleared.
     */
    private java.util.function.Consumer<double[]> macroCoverageListener;

    public void setMacroCoverageListener(java.util.function.Consumer<double[]> listener) {
        this.macroCoverageListener = listener;
    }

    private void noteMacroCoverage(double[] slideRect, double[] macroRect) {
        if (macroCoverageListener != null) {
            macroCoverageListener.accept(
                    qupath.ext.qpsc.geometry.MacroOverlayPlacement.uncoveredSlideUm(slideRect, macroRect, scale));
        }
    }

    private int macroWidth, macroHeight;
    private boolean macroOverlayVisible = false;

    // ========== Multi-slot macro preview layer (MS orientation check) ==========
    // Renders each assigned macro over its slot rect at a chosen rotation, driven live
    // by the Multi-Slide dialog. Independent of the single-macro overlay above.
    private ImageView slotPreviewView;

    /**
     * One macro to preview over one slot at a rotation, for the multi-slide orientation
     * check. {@code slotIndex} is the 0-based index into the insert's slide list;
     * {@code rotationDeg} is 0/90/180/270 (clockwise).
     */
    /**
     * One slide's macro to draw on the holder.
     *
     * @param slotIndex    which slot of the current insert this belongs in
     * @param macro        the slide macro, drawn to fill the slot
     * @param rotationDeg  how the slide sits in the holder
     * @param stageCentreXUm measured stage X of the slide's center, or NaN when no
     *                       alignment has measured it. When present the macro is drawn
     *                       centered HERE instead of on the slot's nominal center -- a
     *                       slide sits where it was dropped, not where the slot is.
     * @param stageCentreYUm measured stage Y, or NaN
     * @param entry        the slide's project entry, or null. Not used for drawing -- it
     *                     lets the map re-read the measured center when an alignment
     *                     lands, without rebuilding the macro rasters.
     */
    public record SlotMacroPreview(
            int slotIndex,
            java.awt.image.BufferedImage macro,
            int rotationDeg,
            double stageCentreXUm,
            double stageCentreYUm,
            qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage> entry) {

        /** A preview with no measured position: drawn on the slot's nominal center. */
        public SlotMacroPreview(int slotIndex, java.awt.image.BufferedImage macro, int rotationDeg) {
            this(slotIndex, macro, rotationDeg, Double.NaN, Double.NaN, null);
        }

        /**
         * Same preview with the center re-read from {@link #entry}, or {@code this} when
         * there is no entry to re-read from. Lets the map pick up a slide's measured
         * position the moment its alignment is saved, without rebuilding the macros.
         */
        public SlotMacroPreview withCentreRefreshedFromEntry() {
            if (entry == null) {
                return this;
            }
            double[] centre = qupath.ext.qpsc.utilities.ImageMetadataManager.getSlideCenterStageXY(entry);
            if (centre == null) {
                return this;
            }
            return new SlotMacroPreview(slotIndex, macro, rotationDeg, centre[0], centre[1], entry);
        }

        /** Whether an alignment has measured where this slide actually is. */
        public boolean hasMeasuredCentre() {
            return !Double.isNaN(stageCentreXUm) && !Double.isNaN(stageCentreYUm);
        }
    }

    private static final double MACRO_OVERLAY_OPACITY = 0.6; // 40% transparency
    private boolean macroTransformFlipX = false;
    private boolean macroTransformFlipY = false;
    private double macroPixelSizeUm = 0; // physical size per macro pixel (from scanner config)
    private double macroOverlayXOffsetUm = 0; // X offset of overlay vs slide rect (from scanner config)
    private double macroOverlayYOffsetUm = 0; // Y offset of overlay vs slide rect (from scanner config)

    // Anchor-based placement metadata. NaN = legacy preset, fall back to
    // 4-corner / config-offset paths in updateMacroOverlayPosition.
    private double anchorMacroX = Double.NaN; // green-box X center in displayed-flipped macro
    private double anchorMacroY = Double.NaN; // green-box Y center in displayed-flipped macro
    private double anchorStageX = Double.NaN; // stage X micrometers the anchor maps to
    private double anchorStageY = Double.NaN; // stage Y micrometers

    // ========== State ==========
    private StageInsert currentInsert;
    private double currentStageX = Double.NaN;
    private double currentStageY = Double.NaN;
    private double targetStageX = Double.NaN;
    private double targetStageY = Double.NaN;
    private double fovXUm = 0;
    private double fovYUm = 0;
    // Bounding-box preview: NaN = no preview shown
    private double bboxPreviewMinX = Double.NaN;
    private double bboxPreviewMinY = Double.NaN;
    private double bboxPreviewMaxX = Double.NaN;
    private double bboxPreviewMaxY = Double.NaN;
    // SIFT search-range preview: NaN = no preview shown
    private double searchRangeMinX = Double.NaN;
    private double searchRangeMinY = Double.NaN;
    private double searchRangeMaxX = Double.NaN;
    private double searchRangeMaxY = Double.NaN;
    // When following, the SIFT search box re-centers on the live crosshair each
    // position poll (half-extents below). See setSearchRangeFollow.
    private boolean searchRangeFollowCrosshair = false;
    private double searchRangeHalfWidthUm = Double.NaN;
    private double searchRangeHalfHeightUm = Double.NaN;
    private double scale = 1.0; // pixels per micron
    private double offsetX = 0; // canvas offset for centering
    private double offsetY = 0;
    // Multi-slot macro preview (slotPreviewView) tracking so it follows zoom/pan.
    // The composite raster bakes in `scale`, so a scale change must rebuild it; a
    // pure pan (offset change, same scale) only translates the ImageView. Built* are
    // the scale/offset/layout captured when the current composite was rasterized.
    private java.util.List<SlotMacroPreview> lastSlotPreviews;
    private double slotPreviewBuiltScale = Double.NaN;
    private double slotPreviewBuiltOffsetX = 0;
    private double slotPreviewBuiltOffsetY = 0;
    private double slotPreviewBuiltLayoutX = 0;
    private double slotPreviewBuiltLayoutY = 0;
    // Auto-fit scale (the "fit the whole insert" baseline). Mouse-wheel zoom
    // multiplies this; clamped to [fitScale*MIN_ZOOM, fitScale*MAX_ZOOM]. Set
    // by calculateScale(); resetView() / insert-change / resize return here.
    private double fitScale = 1.0;
    private static final double MIN_ZOOM = 0.5; // a little wider than fit (see overflowing acquisitions)
    private static final double MAX_ZOOM = 50.0; // deep zoom for inspecting acquired tiles
    private static final double ZOOM_STEP = 1.1; // per wheel notch
    // Fraction of the available canvas a zoomToStageRegion box fills, leaving a small margin.
    private static final double ZOOM_TO_REGION_FILL = 0.85;
    // Drag-to-pan state (primary button). NaN = not dragging.
    private double dragLastX = Double.NaN;
    private double dragLastY = Double.NaN;
    private boolean panning = false;
    private boolean showLegalZones = true;
    private boolean showTarget = false;
    private boolean flipsApplied = false;

    // Track size for recalculation
    private double lastWidth = 0;
    private double lastHeight = 0;
    private boolean isRecalculating = false;

    // Rendering control
    private volatile boolean renderingEnabled = true;
    // Coalesces interactive redraws (zoom/pan) to at most one per JavaFX pulse. Set when a
    // redraw is requested, cleared when it runs -- so a burst of scroll/drag events triggers a
    // single background+overlay repaint instead of one per event.
    private boolean renderRequested = false;

    // ========== Callback ==========
    private BiConsumer<Double, Double> clickHandler;
    /** One-shot: the next single click delivers its stage point here instead of doing anything else. */
    private java.util.function.Consumer<double[]> positionPick;

    // Initial size preferences
    private double initialWidth = 400;
    private double initialHeight = 300;

    public StageMapCanvas() {
        this(400, 300);
    }

    public StageMapCanvas(double width, double height) {
        this.initialWidth = width;
        this.initialHeight = height;
        setPrefSize(width, height);

        // Create background image layer
        backgroundImage = new WritableImage((int) width, (int) height);
        pixelWriter = backgroundImage.getPixelWriter();
        backgroundView = new ImageView(backgroundImage);
        backgroundView.setPreserveRatio(false);

        // Create overlay pane for shapes
        overlayPane = new Pane();
        overlayPane.setMouseTransparent(false);

        // Create crosshair shapes
        crosshairCircle = new Circle(CROSSHAIR_RADIUS);
        crosshairCircle.setFill(Color.TRANSPARENT);
        crosshairCircle.setStroke(CROSSHAIR_COLOR);
        crosshairCircle.setStrokeWidth(1.5);
        crosshairCircle.setVisible(false);

        crosshairLineH1 = createCrosshairLine();
        crosshairLineH2 = createCrosshairLine();
        crosshairLineV1 = createCrosshairLine();
        crosshairLineV2 = createCrosshairLine();

        // Create FOV rectangle
        fovRect = new Rectangle();
        fovRect.setFill(Color.TRANSPARENT);
        fovRect.setStroke(FOV_COLOR);
        fovRect.setStrokeWidth(1.5);
        fovRect.setVisible(false);

        // Create target crosshair (dashed) - black backing layer for contrast first,
        // then yellow foreground line slightly thinner so a thin black outline shows.
        targetLineHBg = createTargetBackingLine();
        targetLineVBg = createTargetBackingLine();
        targetLineH = createTargetLine();
        targetLineV = createTargetLine();

        // Create bounding-box preview rectangle (translucent green fill)
        boundingBoxPreviewRect = new Rectangle();
        boundingBoxPreviewRect.setFill(BOUNDING_BOX_PREVIEW_FILL);
        boundingBoxPreviewRect.setStroke(BOUNDING_BOX_PREVIEW_STROKE);
        boundingBoxPreviewRect.setStrokeWidth(2);
        boundingBoxPreviewRect.setVisible(false);
        boundingBoxPreviewRect.setMouseTransparent(true);

        // Create SIFT search-range preview rectangle (translucent bright orange, dashed)
        searchRangePreviewRect = new Rectangle();
        searchRangePreviewRect.setFill(SEARCH_RANGE_FILL);
        searchRangePreviewRect.setStroke(SEARCH_RANGE_STROKE);
        searchRangePreviewRect.setStrokeWidth(2);
        searchRangePreviewRect.getStrokeDashArray().addAll(8.0, 6.0);
        searchRangePreviewRect.setVisible(false);
        searchRangePreviewRect.setMouseTransparent(true);

        // Create insert border rectangle
        insertBorderRect = new Rectangle();
        insertBorderRect.setFill(Color.TRANSPARENT);
        insertBorderRect.setStroke(INSERT_BORDER);
        insertBorderRect.setStrokeWidth(2);
        insertBorderRect.setVisible(false);

        // Create acquisition overlay ImageView (behind macro and shapes)
        acquisitionOverlayView = new ImageView();
        acquisitionOverlayView.setOpacity(ACQUISITION_OVERLAY_OPACITY);
        acquisitionOverlayView.setPreserveRatio(false);
        acquisitionOverlayView.setVisible(false);
        acquisitionOverlayView.setMouseTransparent(true);

        // Overview image: under everything, so acquisitions and the macro draw over it.
        overviewView = new ImageView();
        overviewView.setPreserveRatio(false);
        overviewView.setSmooth(true);
        overviewView.setVisible(false);
        overviewView.setMouseTransparent(true);

        // Create macro overlay ImageView (behind shapes but above acquisitions)
        macroOverlayView = new ImageView();
        macroOverlayView.setOpacity(MACRO_OVERLAY_OPACITY);
        macroOverlayView.setPreserveRatio(false);
        macroOverlayView.setVisible(false);
        macroOverlayView.setMouseTransparent(true);

        // Multi-slot macro preview layer (above the single macro overlay; below shapes).
        slotPreviewView = new ImageView();
        slotPreviewView.setOpacity(0.9);
        slotPreviewView.setPreserveRatio(false);
        slotPreviewView.setVisible(false);
        slotPreviewView.setMouseTransparent(true);

        // Add all shapes to overlay (acquisition first, then macro, then shapes).
        // Bounding-box preview sits above the macro image so it overlays the WSI macro,
        // but below crosshair/FOV/target so the position indicators remain visible on top.
        overlayPane
                .getChildren()
                .addAll(
                        overviewView, // The configured overview image, behind everything
                        acquisitionOverlayView, // Behind everything but the overview
                        macroOverlayView, // Behind shapes but above acquisitions
                        slotPreviewView, // Multi-slot orientation preview, above single macro
                        boundingBoxPreviewRect, // Above macro, below indicators
                        searchRangePreviewRect, // SIFT search range, below indicators
                        insertBorderRect,
                        crosshairCircle,
                        crosshairLineH1,
                        crosshairLineH2,
                        crosshairLineV1,
                        crosshairLineV2,
                        fovRect,
                        targetLineHBg, // Black backing under target lines
                        targetLineVBg,
                        targetLineH,
                        targetLineV);

        // Stack layers
        getChildren().addAll(backgroundView, overlayPane, noAlignmentLabel);

        // Clip canvas so overlay shapes (crosshair, target lines) don't render
        // outside the canvas bounds into adjacent UI elements
        Rectangle clipRect = new Rectangle(width, height);
        setClip(clipRect);
        // Update clip when canvas resizes
        widthProperty().addListener((obs, oldVal, newVal) -> clipRect.setWidth(newVal.doubleValue()));
        heightProperty().addListener((obs, oldVal, newVal) -> clipRect.setHeight(newVal.doubleValue()));

        // Handle mouse events on the overlay pane
        overlayPane.setOnMouseMoved(e -> {
            if (currentInsert != null) {
                double[] stageCoords = screenToStage(e.getX(), e.getY());
                if (stageCoords != null) {
                    targetStageX = stageCoords[0];
                    targetStageY = stageCoords[1];
                    showTarget = true;
                    updateTargetOverlay();
                }
            }
        });

        overlayPane.setOnMouseExited(e -> {
            showTarget = false;
            updateTargetOverlay();
        });

        overlayPane.setOnMouseClicked(e -> {
            // Right-click resets the zoom/pan back to the fit-to-insert view.
            if (e.getButton() == MouseButton.SECONDARY) {
                resetView();
                return;
            }
            // A pan drag ends with a click event; don't treat it as a move.
            if (panning) {
                return;
            }
            // The pick is a Shift+click, so a double-click still moves the stage while it is armed.
            if (positionPick != null && e.getClickCount() == 1 && e.isShiftDown() && currentInsert != null) {
                double[] stageCoords = screenToStage(e.getX(), e.getY());
                if (stageCoords != null) {
                    java.util.function.Consumer<double[]> pick = positionPick;
                    positionPick = null;
                    pick.accept(stageCoords);
                }
                return;
            }
            if (e.getClickCount() == 2 && clickHandler != null && currentInsert != null) {
                double[] stageCoords = screenToStage(e.getX(), e.getY());
                if (stageCoords != null) {
                    clickHandler.accept(stageCoords[0], stageCoords[1]);
                }
            }
        });

        // Mouse-wheel zoom, anchored on the cursor: the stage point under the
        // pointer stays put while the view scales around it. Helps inspect
        // large macro overlays and acquired tiles in slide context.
        overlayPane.setOnScroll(e -> {
            if (currentInsert == null || scale == 0 || e.getDeltaY() == 0) {
                return;
            }
            double factor = (e.getDeltaY() > 0) ? ZOOM_STEP : 1.0 / ZOOM_STEP;
            double newScale = Math.max(fitScale * MIN_ZOOM, Math.min(fitScale * MAX_ZOOM, scale * factor));
            if (newScale == scale) {
                return;
            }
            double cx = e.getX();
            double cy = e.getY();
            double f = newScale / scale;
            // Keep the point under the cursor fixed: screen = offset + insert*scale,
            // so offset' = cursor - (cursor - offset) * (newScale/scale).
            offsetX = cx - (cx - offsetX) * f;
            offsetY = cy - (cy - offsetY) * f;
            scale = newScale;
            requestRender();
            e.consume();
        });

        // Primary-button drag pans the view.
        overlayPane.setOnMousePressed(e -> {
            if (e.getButton() == MouseButton.PRIMARY) {
                dragLastX = e.getX();
                dragLastY = e.getY();
                panning = false;
            }
        });
        overlayPane.setOnMouseDragged(e -> {
            if (Double.isNaN(dragLastX) || currentInsert == null) {
                return;
            }
            double dx = e.getX() - dragLastX;
            double dy = e.getY() - dragLastY;
            // Small dead-zone so a click with tiny jitter isn't treated as a pan
            // (which would otherwise suppress double-click-to-move).
            if (!panning && Math.hypot(dx, dy) < 3) {
                return;
            }
            panning = true;
            showTarget = false;
            offsetX += dx;
            offsetY += dy;
            dragLastX = e.getX();
            dragLastY = e.getY();
            requestRender();
        });
        overlayPane.setOnMouseReleased(e -> {
            dragLastX = Double.NaN;
            dragLastY = Double.NaN;
            // Leave `panning` true until the click event fires so the click
            // handler can distinguish a pan-release from a real click; reset it
            // on the next press.
        });

        // Handle size changes
        widthProperty().addListener((obs, oldVal, newVal) -> onSizeChanged());
        heightProperty().addListener((obs, oldVal, newVal) -> onSizeChanged());

        // Initial render
        renderBackground();
    }

    private Line createCrosshairLine() {
        Line line = new Line();
        line.setStroke(CROSSHAIR_COLOR);
        line.setStrokeWidth(2);
        line.setStrokeLineCap(StrokeLineCap.ROUND);
        line.setVisible(false);
        return line;
    }

    private Line createTargetLine() {
        Line line = new Line();
        line.setStroke(TARGET_COLOR);
        line.setStrokeWidth(1.5);
        line.getStrokeDashArray().addAll(4.0, 4.0);
        line.setVisible(false);
        return line;
    }

    private Line createTargetBackingLine() {
        Line line = new Line();
        line.setStroke(TARGET_OUTLINE_COLOR);
        line.setStrokeWidth(3);
        line.getStrokeDashArray().addAll(4.0, 4.0);
        line.setVisible(false);
        return line;
    }

    // ========== Public API ==========

    /**
     * Sets the insert configuration to display.
     */
    public void setInsert(StageInsert insert) {
        this.currentInsert = insert;
        calculateScale();
        renderBackground();
        updateOverlays();
    }

    /**
     * Updates the current stage position (crosshair location).
     */
    public void updatePosition(double stageX, double stageY) {
        this.currentStageX = stageX;
        this.currentStageY = stageY;
        updateCrosshairOverlay();
        updateFOVOverlay();
        // Pin the SIFT search box to the crosshair while it is following.
        if (searchRangeFollowCrosshair) {
            applySearchRangeCenter(stageX, stageY);
        }
    }

    /**
     * Updates the camera field of view dimensions.
     */
    public void updateFOV(double widthUm, double heightUm) {
        this.fovXUm = widthUm;
        this.fovYUm = heightUm;
        updateFOVOverlay();
    }

    /**
     * Sets the callback for double-click events.
     * The callback receives stage coordinates (x, y) in microns.
     */
    public void setClickHandler(BiConsumer<Double, Double> handler) {
        this.clickHandler = handler;
    }

    /**
     * Arms (non-null) or clears (null) a one-shot pick: the next Shift+click on the map hands its
     * stage point to {@code pick} and does not move the stage. Other clicks work as usual.
     */
    public void setPositionPick(java.util.function.Consumer<double[]> pick) {
        this.positionPick = pick;
    }

    /**
     * Sets whether to show legal/illegal zone overlay.
     */
    public void setShowLegalZones(boolean show) {
        this.showLegalZones = show;
        renderBackground();
    }

    /**
     * Enables or disables rendering.
     */
    public void setRenderingEnabled(boolean enabled) {
        this.renderingEnabled = enabled;
        if (!enabled) {
            logger.debug("Rendering disabled");
        }
    }

    /**
     * Returns the current target position (under mouse cursor).
     */
    public double[] getTargetPosition() {
        if (showTarget && !Double.isNaN(targetStageX)) {
            return new double[] {targetStageX, targetStageY};
        }
        return null;
    }

    /**
     * Paints a color block at the specified stage position.
     * Used for live preview scan feature.
     *
     * @param stageX   Stage X coordinate in microns
     * @param stageY   Stage Y coordinate in microns
     * @param r        Red component (0-255)
     * @param g        Green component (0-255)
     * @param b        Blue component (0-255)
     * @param blockSize Size of the color block in pixels
     */
    public void paintColorBlock(double stageX, double stageY, int r, int g, int b, int blockSize) {
        if (!renderingEnabled || currentInsert == null) {
            return;
        }

        double[] screenPos = stageToScreen(stageX, stageY);
        if (screenPos == null) {
            return;
        }

        int sx = (int) screenPos[0];
        int sy = (int) screenPos[1];
        Color color = Color.rgb(r, g, b);

        // Paint a small block centered on the position
        int halfSize = blockSize / 2;
        int imgWidth = (int) backgroundImage.getWidth();
        int imgHeight = (int) backgroundImage.getHeight();

        for (int dx = -halfSize; dx <= halfSize; dx++) {
            for (int dy = -halfSize; dy <= halfSize; dy++) {
                int px = sx + dx;
                int py = sy + dy;
                if (px >= 0 && px < imgWidth && py >= 0 && py < imgHeight) {
                    pixelWriter.setColor(px, py, color);
                }
            }
        }
    }

    // ========== Coordinate Conversion ==========

    /**
     * Converts screen coordinates to stage coordinates.
     */
    public double[] screenToStage(double screenX, double screenY) {
        if (currentInsert == null || scale == 0) {
            return null;
        }

        double insertX = (screenX - offsetX) / scale;
        double insertY = (screenY - offsetY) / scale;

        double stageX, stageY;
        if (currentInsert.isXAxisInverted()) {
            stageX = currentInsert.getOriginXUm() - insertX;
        } else {
            stageX = currentInsert.getOriginXUm() + insertX;
        }

        if (currentInsert.isYAxisInverted()) {
            stageY = currentInsert.getOriginYUm() - insertY;
        } else {
            stageY = currentInsert.getOriginYUm() + insertY;
        }

        return new double[] {stageX, stageY};
    }

    /**
     * Converts stage coordinates to screen coordinates.
     */
    public double[] stageToScreen(double stageX, double stageY) {
        if (currentInsert == null) {
            return null;
        }

        double insertX, insertY;
        if (currentInsert.isXAxisInverted()) {
            insertX = currentInsert.getOriginXUm() - stageX;
        } else {
            insertX = stageX - currentInsert.getOriginXUm();
        }

        if (currentInsert.isYAxisInverted()) {
            insertY = currentInsert.getOriginYUm() - stageY;
        } else {
            insertY = stageY - currentInsert.getOriginYUm();
        }

        double screenX = offsetX + insertX * scale;
        double screenY = offsetY + insertY * scale;

        return new double[] {screenX, screenY};
    }

    // ========== Internal Rendering ==========

    private void calculateScale() {
        if (currentInsert == null) {
            scale = 1.0;
            offsetX = offsetY = 0;
            return;
        }

        double w = getWidth();
        double h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        double availableWidth = w - 2 * INSERT_PADDING;
        double availableHeight = h - 2 * INSERT_PADDING;

        // Use slide-focused view bounds instead of full aperture dimensions
        double[] viewBounds = currentInsert.getSlideViewBounds(VIEW_MARGIN_UM);
        double viewX = viewBounds[0];
        double viewY = viewBounds[1];
        double viewWidth = viewBounds[2];
        double viewHeight = viewBounds[3];

        double scaleX = availableWidth / viewWidth;
        double scaleY = availableHeight / viewHeight;

        scale = Math.min(scaleX, scaleY);

        // Offset centers the view bounds region on screen, not the full aperture.
        // The view origin (viewX, viewY) is shifted so the slide area is centered.
        offsetX = (w - viewWidth * scale) / 2.0 - viewX * scale;
        offsetY = (h - viewHeight * scale) / 2.0 - viewY * scale;

        // This fit becomes the zoom baseline (and the right-click reset target).
        fitScale = scale;

        logger.info(
                "calculateScale: canvas={}x{}, aperture={}x{} um, viewBounds=[{}, {}, {}, {}] um, "
                        + "scale={}, offset=({}, {}), scaleX={}, scaleY={}",
                String.format("%.0f", w),
                String.format("%.0f", h),
                String.format("%.0f", currentInsert.getWidthUm()),
                String.format("%.0f", currentInsert.getHeightUm()),
                String.format("%.0f", viewX),
                String.format("%.0f", viewY),
                String.format("%.0f", viewWidth),
                String.format("%.0f", viewHeight),
                String.format("%.6f", scale),
                String.format("%.1f", offsetX),
                String.format("%.1f", offsetY),
                String.format("%.6f", scaleX),
                String.format("%.6f", scaleY));
    }

    /**
     * Requests a background + overlay redraw, coalesced to at most one per JavaFX pulse.
     * Use this from high-frequency interactive handlers (mouse-wheel zoom, drag-pan) instead
     * of calling {@link #renderBackground()} directly: a burst of events then produces a single
     * repaint on the next pulse rather than N synchronous full repaints (which caused the lag).
     */
    private void requestRender() {
        if (renderRequested) {
            return;
        }
        renderRequested = true;
        Platform.runLater(() -> {
            renderRequested = false;
            renderBackground();
            updateOverlays();
        });
    }

    /**
     * Renders the static background elements to the WritableImage.
     */
    private void renderBackground() {
        if (!renderingEnabled) {
            return;
        }

        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(this::renderBackground);
            return;
        }

        double w = getWidth();
        double h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        // Recreate image if size changed
        int iw = (int) w;
        int ih = (int) h;
        if (backgroundImage.getWidth() != iw || backgroundImage.getHeight() != ih) {
            backgroundImage = new WritableImage(iw, ih);
            pixelWriter = backgroundImage.getPixelWriter();
            backgroundView.setImage(backgroundImage);
        }

        // Fill background
        fillRect(0, 0, iw, ih, BACKGROUND_COLOR);

        if (currentInsert == null) {
            // Show message when no insert configured
            return;
        }

        // Draw insert background
        int insertX = (int) offsetX;
        int insertY = (int) offsetY;
        int insertW = (int) (currentInsert.getWidthUm() * scale);
        int insertH = (int) (currentInsert.getHeightUm() * scale);
        fillRect(insertX, insertY, insertW, insertH, INSERT_BACKGROUND);

        // Draw legal/illegal zones
        if (showLegalZones) {
            // First fill with illegal zone color
            fillRectBlend(insertX, insertY, insertW, insertH, ILLEGAL_ZONE);

            // Then overlay legal zones around each sample's usable interior
            double marginPx = currentInsert.getSlideMarginUm() * scale;
            for (StageInsert.SlidePosition sample : currentInsert.getSlides()) {
                double[] interior = sample.getUsableInteriorInsertRelativeUm();
                int zx = (int) (offsetX + interior[0] * scale - marginPx);
                int zy = (int) (offsetY + interior[1] * scale - marginPx);
                int zw = (int) ((interior[2] - interior[0]) * scale + 2 * marginPx);
                int zh = (int) ((interior[3] - interior[1]) * scale + 2 * marginPx);
                if (sample.getShape() == StageInsert.SlidePosition.Shape.CIRCLE) {
                    // Concentric legal-zone circle around the usable interior
                    double cx = offsetX + (interior[0] + interior[2]) / 2.0 * scale;
                    double cy = offsetY + (interior[1] + interior[3]) / 2.0 * scale;
                    double r = (interior[2] - interior[0]) / 2.0 * scale + marginPx;
                    fillCircleBlend(cx, cy, r, LEGAL_ZONE);
                } else {
                    fillRectBlend(zx, zy, zw, zh, LEGAL_ZONE);
                }
            }
        }

        // Draw the optional outer dish outline (context only) concentric with
        // the aperture center, before the samples so the well renders on top.
        if (currentInsert.getOutlineDiameterUm() > 0) {
            double ocx = offsetX + currentInsert.getWidthUm() / 2.0 * scale;
            double ocy = offsetY + currentInsert.getHeightUm() / 2.0 * scale;
            double oR = currentInsert.getOutlineDiameterUm() / 2.0 * scale;
            drawCircleBorder(ocx, ocy, oR, DISH_OUTLINE_COLOR, 2);
        }

        // Draw samples (shape-aware)
        for (StageInsert.SlidePosition sample : currentInsert.getSlides()) {
            int sx = (int) (offsetX + sample.getXOffsetUm() * scale);
            int sy = (int) (offsetY + sample.getYOffsetUm() * scale);
            int sw = (int) (sample.getWidthUm() * scale);
            int sh = (int) (sample.getHeightUm() * scale);

            if (sample.getShape() == StageInsert.SlidePosition.Shape.CIRCLE) {
                double cx = sx + sw / 2.0;
                double cy = sy + sh / 2.0;
                double r = sw / 2.0;
                fillCircle(cx, cy, r, SLIDE_FILL);
                drawCircleBorder(cx, cy, r, SLIDE_BORDER, 2);
                if (sample.getLipInsetUm() > 0) {
                    // Shaded annulus indicating the lip region (between outer edge and usable interior)
                    double rInner = r - sample.getLipInsetUm() * scale;
                    fillAnnulusBlend(cx, cy, rInner, r, LIP_SHADE);
                }
            } else {
                fillRect(sx, sy, sw, sh, SLIDE_FILL);
                drawRectBorder(sx, sy, sw, sh, SLIDE_BORDER, 2);
                // Shaded bands indicating lip-covered ends of the long axis
                if (sample.getLipAUm() > 0 || sample.getLipBUm() > 0) {
                    int lipAPx = (int) (sample.getLipAUm() * scale);
                    int lipBPx = (int) (sample.getLipBUm() * scale);
                    if (sample.isVerticallyOriented()) {
                        // Lip A = top of bounding box, Lip B = bottom
                        if (lipAPx > 0) {
                            fillRectBlend(sx, sy, sw, lipAPx, LIP_SHADE);
                        }
                        if (lipBPx > 0) {
                            fillRectBlend(sx, sy + sh - lipBPx, sw, lipBPx, LIP_SHADE);
                        }
                    } else {
                        // Lip A = left, Lip B = right
                        if (lipAPx > 0) {
                            fillRectBlend(sx, sy, lipAPx, sh, LIP_SHADE);
                        }
                        if (lipBPx > 0) {
                            fillRectBlend(sx + sw - lipBPx, sy, lipBPx, sh, LIP_SHADE);
                        }
                    }
                }
            }
        }

        // Update insert border shape
        insertBorderRect.setX(offsetX);
        insertBorderRect.setY(offsetY);
        insertBorderRect.setWidth(currentInsert.getWidthUm() * scale);
        insertBorderRect.setHeight(currentInsert.getHeightUm() * scale);
        insertBorderRect.setVisible(true);

        // Update slide labels (using Text shapes)
        updateSlideLabels();
    }

    private void updateSlideLabels() {
        // Remove old labels
        overlayPane.getChildren().removeAll(slideLabels);
        slideLabels.clear();

        if (currentInsert == null) {
            return;
        }

        for (StageInsert.SlidePosition slide : currentInsert.getSlides()) {
            double sx = offsetX + slide.getXOffsetUm() * scale;
            double sy = offsetY + slide.getYOffsetUm() * scale;
            double sw = slide.getWidthUm() * scale;
            double sh = slide.getHeightUm() * scale;

            Text label = new Text(slide.getName());
            label.setFont(Font.font(10));
            label.setFill(SLIDE_LABEL);
            label.setTextAlignment(TextAlignment.CENTER);

            double textWidth = label.getLayoutBounds().getWidth();
            double textHeight = label.getLayoutBounds().getHeight();
            String anchor = slide.getLabelAnchor() != null ? slide.getLabelAnchor() : "center";
            double textX = sx + (sw - textWidth) / 2;
            double textY;
            switch (anchor) {
                case "top" -> textY = sy + textHeight + 2;
                case "bottom" -> textY = sy + sh - 2;
                case "outside_top" -> textY = sy - 2;
                case "outside_bottom" -> textY = sy + sh + textHeight + 2;
                default -> textY = sy + (sh + textHeight) / 2 - 2;
            }
            label.setX(textX);
            label.setY(textY);

            slideLabels.add(label);
        }

        overlayPane.getChildren().addAll(slideLabels);
    }

    private void fillRect(int x, int y, int w, int h, Color color) {
        int imgW = (int) backgroundImage.getWidth();
        int imgH = (int) backgroundImage.getHeight();

        int x0 = Math.max(0, x);
        int y0 = Math.max(0, y);
        int x1 = Math.min(imgW, x + w);
        int y1 = Math.min(imgH, y + h);
        int rw = x1 - x0;
        int rh = y1 - y0;
        if (rw <= 0 || rh <= 0) {
            return;
        }
        // Bulk write via setPixels (one native call per row) instead of per-pixel setColor.
        // The full-canvas clear + insert fill dominate the per-frame cost; this is ~100-1000x
        // fewer calls and is what makes zoom/pan smooth. Non-blend solid fills only -- the
        // blend/circle helpers still need per-pixel read-modify-write.
        int argb = toArgbInt(color);
        int[] row = new int[rw];
        java.util.Arrays.fill(row, argb);
        javafx.scene.image.PixelFormat<java.nio.IntBuffer> fmt = javafx.scene.image.PixelFormat.getIntArgbInstance();
        for (int py = y0; py < y1; py++) {
            pixelWriter.setPixels(x0, py, rw, 1, fmt, row, 0, rw);
        }
    }

    /** Packs a JavaFX {@link Color} into a non-premultiplied ARGB int for bulk pixel writes. */
    private static int toArgbInt(Color color) {
        int a = (int) Math.round(color.getOpacity() * 255.0);
        int r = (int) Math.round(color.getRed() * 255.0);
        int g = (int) Math.round(color.getGreen() * 255.0);
        int b = (int) Math.round(color.getBlue() * 255.0);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private void fillRectBlend(int x, int y, int w, int h, Color color) {
        int imgW = (int) backgroundImage.getWidth();
        int imgH = (int) backgroundImage.getHeight();

        for (int px = Math.max(0, x); px < Math.min(imgW, x + w); px++) {
            for (int py = Math.max(0, y); py < Math.min(imgH, y + h); py++) {
                Color existing = backgroundImage.getPixelReader().getColor(px, py);
                Color blended = blendColors(existing, color);
                pixelWriter.setColor(px, py, blended);
            }
        }
    }

    private Color blendColors(Color base, Color overlay) {
        double alpha = overlay.getOpacity();
        double r = base.getRed() * (1 - alpha) + overlay.getRed() * alpha;
        double g = base.getGreen() * (1 - alpha) + overlay.getGreen() * alpha;
        double b = base.getBlue() * (1 - alpha) + overlay.getBlue() * alpha;
        return Color.color(r, g, b);
    }

    private void drawRectBorder(int x, int y, int w, int h, Color color, int thickness) {
        // Top and bottom
        fillRect(x, y, w, thickness, color);
        fillRect(x, y + h - thickness, w, thickness, color);
        // Left and right
        fillRect(x, y, thickness, h, color);
        fillRect(x + w - thickness, y, thickness, h, color);
    }

    private void fillCircle(double cx, double cy, double radius, Color color) {
        int imgW = (int) backgroundImage.getWidth();
        int imgH = (int) backgroundImage.getHeight();
        int minX = Math.max(0, (int) Math.floor(cx - radius));
        int maxX = Math.min(imgW - 1, (int) Math.ceil(cx + radius));
        int minY = Math.max(0, (int) Math.floor(cy - radius));
        int maxY = Math.min(imgH - 1, (int) Math.ceil(cy + radius));
        double r2 = radius * radius;
        for (int px = minX; px <= maxX; px++) {
            for (int py = minY; py <= maxY; py++) {
                double dx = px + 0.5 - cx;
                double dy = py + 0.5 - cy;
                if (dx * dx + dy * dy <= r2) {
                    pixelWriter.setColor(px, py, color);
                }
            }
        }
    }

    private void fillCircleBlend(double cx, double cy, double radius, Color color) {
        int imgW = (int) backgroundImage.getWidth();
        int imgH = (int) backgroundImage.getHeight();
        int minX = Math.max(0, (int) Math.floor(cx - radius));
        int maxX = Math.min(imgW - 1, (int) Math.ceil(cx + radius));
        int minY = Math.max(0, (int) Math.floor(cy - radius));
        int maxY = Math.min(imgH - 1, (int) Math.ceil(cy + radius));
        double r2 = radius * radius;
        for (int px = minX; px <= maxX; px++) {
            for (int py = minY; py <= maxY; py++) {
                double dx = px + 0.5 - cx;
                double dy = py + 0.5 - cy;
                if (dx * dx + dy * dy <= r2) {
                    Color existing = backgroundImage.getPixelReader().getColor(px, py);
                    pixelWriter.setColor(px, py, blendColors(existing, color));
                }
            }
        }
    }

    private void fillAnnulusBlend(double cx, double cy, double rInner, double rOuter, Color color) {
        int imgW = (int) backgroundImage.getWidth();
        int imgH = (int) backgroundImage.getHeight();
        int minX = Math.max(0, (int) Math.floor(cx - rOuter));
        int maxX = Math.min(imgW - 1, (int) Math.ceil(cx + rOuter));
        int minY = Math.max(0, (int) Math.floor(cy - rOuter));
        int maxY = Math.min(imgH - 1, (int) Math.ceil(cy + rOuter));
        double rO2 = rOuter * rOuter;
        double rI2 = rInner * rInner;
        for (int px = minX; px <= maxX; px++) {
            for (int py = minY; py <= maxY; py++) {
                double dx = px + 0.5 - cx;
                double dy = py + 0.5 - cy;
                double d2 = dx * dx + dy * dy;
                if (d2 <= rO2 && d2 >= rI2) {
                    Color existing = backgroundImage.getPixelReader().getColor(px, py);
                    pixelWriter.setColor(px, py, blendColors(existing, color));
                }
            }
        }
    }

    private void drawCircleBorder(double cx, double cy, double radius, Color color, int thickness) {
        int imgW = (int) backgroundImage.getWidth();
        int imgH = (int) backgroundImage.getHeight();
        int minX = Math.max(0, (int) Math.floor(cx - radius - thickness));
        int maxX = Math.min(imgW - 1, (int) Math.ceil(cx + radius + thickness));
        int minY = Math.max(0, (int) Math.floor(cy - radius - thickness));
        int maxY = Math.min(imgH - 1, (int) Math.ceil(cy + radius + thickness));
        double rOut = radius + 0.5 * thickness;
        double rIn = Math.max(0, radius - 0.5 * thickness);
        double rOut2 = rOut * rOut;
        double rIn2 = rIn * rIn;
        for (int px = minX; px <= maxX; px++) {
            for (int py = minY; py <= maxY; py++) {
                double dx = px + 0.5 - cx;
                double dy = py + 0.5 - cy;
                double d2 = dx * dx + dy * dy;
                if (d2 <= rOut2 && d2 >= rIn2) {
                    pixelWriter.setColor(px, py, color);
                }
            }
        }
    }

    // ========== Overlay Updates ==========

    private void updateOverlays() {
        updateCrosshairOverlay();
        updateFOVOverlay();
        updateTargetOverlay();
        updateBoundingBoxPreviewOverlay();
        updateSearchRangePreviewOverlay();
        if (acquisitionOverlayVisible) {
            compositeAndDisplayAcquisitions();
        }
        if (macroOverlayVisible) {
            updateMacroOverlayPosition();
        }
        updateOverviewPosition();
        repositionSlotPreviews();
    }

    private void updateCrosshairOverlay() {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(this::updateCrosshairOverlay);
            return;
        }

        if (Double.isNaN(currentStageX) || Double.isNaN(currentStageY) || currentInsert == null) {
            crosshairCircle.setVisible(false);
            crosshairLineH1.setVisible(false);
            crosshairLineH2.setVisible(false);
            crosshairLineV1.setVisible(false);
            crosshairLineV2.setVisible(false);
            return;
        }

        double[] screenPos = stageToScreen(currentStageX, currentStageY);
        if (screenPos == null) {
            return;
        }

        double sx = screenPos[0];
        double sy = screenPos[1];

        // Check if in bounds
        boolean inInsert = currentInsert.isPositionInInsert(currentStageX, currentStageY);
        Color color = inInsert ? CROSSHAIR_COLOR : OUT_OF_BOUNDS_COLOR;

        // Update circle
        crosshairCircle.setCenterX(sx);
        crosshairCircle.setCenterY(sy);
        crosshairCircle.setStroke(color);
        crosshairCircle.setVisible(true);

        // Update lines
        double lineStart = CROSSHAIR_RADIUS + CROSSHAIR_GAP;
        double lineEnd = lineStart + CROSSHAIR_LINE_LENGTH;

        crosshairLineH1.setStartX(sx - lineEnd);
        crosshairLineH1.setStartY(sy);
        crosshairLineH1.setEndX(sx - lineStart);
        crosshairLineH1.setEndY(sy);
        crosshairLineH1.setStroke(color);
        crosshairLineH1.setVisible(true);

        crosshairLineH2.setStartX(sx + lineStart);
        crosshairLineH2.setStartY(sy);
        crosshairLineH2.setEndX(sx + lineEnd);
        crosshairLineH2.setEndY(sy);
        crosshairLineH2.setStroke(color);
        crosshairLineH2.setVisible(true);

        crosshairLineV1.setStartX(sx);
        crosshairLineV1.setStartY(sy - lineEnd);
        crosshairLineV1.setEndX(sx);
        crosshairLineV1.setEndY(sy - lineStart);
        crosshairLineV1.setStroke(color);
        crosshairLineV1.setVisible(true);

        crosshairLineV2.setStartX(sx);
        crosshairLineV2.setStartY(sy + lineStart);
        crosshairLineV2.setEndX(sx);
        crosshairLineV2.setEndY(sy + lineEnd);
        crosshairLineV2.setStroke(color);
        crosshairLineV2.setVisible(true);
    }

    private void updateFOVOverlay() {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(this::updateFOVOverlay);
            return;
        }

        if (Double.isNaN(currentStageX)
                || Double.isNaN(currentStageY)
                || fovXUm <= 0
                || fovYUm <= 0
                || currentInsert == null) {
            fovRect.setVisible(false);
            return;
        }

        double[] screenPos = stageToScreen(currentStageX, currentStageY);
        if (screenPos == null) {
            fovRect.setVisible(false);
            return;
        }

        double sx = screenPos[0];
        double sy = screenPos[1];
        double fovW = fovXUm * scale;
        double fovH = fovYUm * scale;

        fovRect.setX(sx - fovW / 2);
        fovRect.setY(sy - fovH / 2);
        fovRect.setWidth(fovW);
        fovRect.setHeight(fovH);
        fovRect.setVisible(true);
    }

    private void updateTargetOverlay() {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(this::updateTargetOverlay);
            return;
        }

        if (!showTarget || Double.isNaN(targetStageX) || Double.isNaN(targetStageY) || currentInsert == null) {
            targetLineH.setVisible(false);
            targetLineV.setVisible(false);
            targetLineHBg.setVisible(false);
            targetLineVBg.setVisible(false);
            return;
        }

        double[] screenPos = stageToScreen(targetStageX, targetStageY);
        if (screenPos == null) {
            targetLineH.setVisible(false);
            targetLineV.setVisible(false);
            targetLineHBg.setVisible(false);
            targetLineVBg.setVisible(false);
            return;
        }

        double sx = screenPos[0];
        double sy = screenPos[1];

        boolean isLegal = currentInsert.isPositionLegal(targetStageX, targetStageY);
        Color color = isLegal ? TARGET_COLOR : OUT_OF_BOUNDS_COLOR;

        targetLineHBg.setStartX(sx - CROSSHAIR_LINE_LENGTH);
        targetLineHBg.setStartY(sy);
        targetLineHBg.setEndX(sx + CROSSHAIR_LINE_LENGTH);
        targetLineHBg.setEndY(sy);
        targetLineHBg.setVisible(true);

        targetLineVBg.setStartX(sx);
        targetLineVBg.setStartY(sy - CROSSHAIR_LINE_LENGTH);
        targetLineVBg.setEndX(sx);
        targetLineVBg.setEndY(sy + CROSSHAIR_LINE_LENGTH);
        targetLineVBg.setVisible(true);

        targetLineH.setStartX(sx - CROSSHAIR_LINE_LENGTH);
        targetLineH.setStartY(sy);
        targetLineH.setEndX(sx + CROSSHAIR_LINE_LENGTH);
        targetLineH.setEndY(sy);
        targetLineH.setStroke(color);
        targetLineH.setVisible(true);

        targetLineV.setStartX(sx);
        targetLineV.setStartY(sy - CROSSHAIR_LINE_LENGTH);
        targetLineV.setEndX(sx);
        targetLineV.setEndY(sy + CROSSHAIR_LINE_LENGTH);
        targetLineV.setStroke(color);
        targetLineV.setVisible(true);
    }

    private void updateBoundingBoxPreviewOverlay() {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(this::updateBoundingBoxPreviewOverlay);
            return;
        }

        if (Double.isNaN(bboxPreviewMinX)
                || Double.isNaN(bboxPreviewMinY)
                || Double.isNaN(bboxPreviewMaxX)
                || Double.isNaN(bboxPreviewMaxY)
                || currentInsert == null) {
            boundingBoxPreviewRect.setVisible(false);
            return;
        }

        double[] cornerA = stageToScreen(bboxPreviewMinX, bboxPreviewMinY);
        double[] cornerB = stageToScreen(bboxPreviewMaxX, bboxPreviewMaxY);
        if (cornerA == null || cornerB == null) {
            boundingBoxPreviewRect.setVisible(false);
            return;
        }

        double x = Math.min(cornerA[0], cornerB[0]);
        double y = Math.min(cornerA[1], cornerB[1]);
        double w = Math.abs(cornerB[0] - cornerA[0]);
        double h = Math.abs(cornerB[1] - cornerA[1]);

        boundingBoxPreviewRect.setX(x);
        boundingBoxPreviewRect.setY(y);
        boundingBoxPreviewRect.setWidth(w);
        boundingBoxPreviewRect.setHeight(h);
        boundingBoxPreviewRect.setVisible(true);
    }

    /**
     * Shows a translucent green rectangle marking the bounding-box region a workflow
     * would acquire. Stage coordinates in microns; min/max ordering is normalized.
     */
    public void setBoundingBoxPreview(double minStageX, double minStageY, double maxStageX, double maxStageY) {
        this.bboxPreviewMinX = Math.min(minStageX, maxStageX);
        this.bboxPreviewMinY = Math.min(minStageY, maxStageY);
        this.bboxPreviewMaxX = Math.max(minStageX, maxStageX);
        this.bboxPreviewMaxY = Math.max(minStageY, maxStageY);
        updateBoundingBoxPreviewOverlay();
    }

    /** Hides the bounding-box preview rectangle. */
    public void clearBoundingBoxPreview() {
        this.bboxPreviewMinX = Double.NaN;
        this.bboxPreviewMinY = Double.NaN;
        this.bboxPreviewMaxX = Double.NaN;
        this.bboxPreviewMaxY = Double.NaN;
        updateBoundingBoxPreviewOverlay();
    }

    private void updateSearchRangePreviewOverlay() {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(this::updateSearchRangePreviewOverlay);
            return;
        }

        if (Double.isNaN(searchRangeMinX)
                || Double.isNaN(searchRangeMinY)
                || Double.isNaN(searchRangeMaxX)
                || Double.isNaN(searchRangeMaxY)
                || currentInsert == null) {
            searchRangePreviewRect.setVisible(false);
            return;
        }

        double[] cornerA = stageToScreen(searchRangeMinX, searchRangeMinY);
        double[] cornerB = stageToScreen(searchRangeMaxX, searchRangeMaxY);
        if (cornerA == null || cornerB == null) {
            searchRangePreviewRect.setVisible(false);
            return;
        }

        double x = Math.min(cornerA[0], cornerB[0]);
        double y = Math.min(cornerA[1], cornerB[1]);
        double w = Math.abs(cornerB[0] - cornerA[0]);
        double h = Math.abs(cornerB[1] - cornerA[1]);

        searchRangePreviewRect.setX(x);
        searchRangePreviewRect.setY(y);
        searchRangePreviewRect.setWidth(w);
        searchRangePreviewRect.setHeight(h);
        searchRangePreviewRect.setVisible(true);
    }

    /**
     * Shows a translucent bright-orange dashed rectangle marking the area a SIFT
     * auto-align is searching, pinned to the live stage crosshair. The box is
     * sized by the given half-extents (microns) and re-centers on the current
     * objective position every time {@link #updatePosition(double, double)} fires,
     * so it tracks stage motion during the alignment step. It is seeded at
     * {@code seedCenterX/Y} for the moment before the first position poll arrives.
     * Cleared via {@link #clearSearchRangePreview()} when the step ends.
     *
     * @param seedCenterX  initial center stage X (um), used until the first poll
     * @param seedCenterY  initial center stage Y (um)
     * @param halfWidthUm  half-width of the box (um)
     * @param halfHeightUm half-height of the box (um)
     */
    public void setSearchRangeFollow(double seedCenterX, double seedCenterY, double halfWidthUm, double halfHeightUm) {
        this.searchRangeHalfWidthUm = halfWidthUm;
        this.searchRangeHalfHeightUm = halfHeightUm;
        this.searchRangeFollowCrosshair = true;
        double cx = !Double.isNaN(currentStageX) ? currentStageX : seedCenterX;
        double cy = !Double.isNaN(currentStageY) ? currentStageY : seedCenterY;
        applySearchRangeCenter(cx, cy);
    }

    /** Re-centers the follow box on a stage position and redraws. No-op if inactive or sizes unset. */
    private void applySearchRangeCenter(double cx, double cy) {
        if (!searchRangeFollowCrosshair
                || Double.isNaN(cx)
                || Double.isNaN(cy)
                || Double.isNaN(searchRangeHalfWidthUm)
                || Double.isNaN(searchRangeHalfHeightUm)) {
            return;
        }
        this.searchRangeMinX = cx - searchRangeHalfWidthUm;
        this.searchRangeMinY = cy - searchRangeHalfHeightUm;
        this.searchRangeMaxX = cx + searchRangeHalfWidthUm;
        this.searchRangeMaxY = cy + searchRangeHalfHeightUm;
        updateSearchRangePreviewOverlay();
    }

    /** Hides the SIFT search-range preview rectangle and stops it following the crosshair. */
    public void clearSearchRangePreview() {
        this.searchRangeFollowCrosshair = false;
        this.searchRangeHalfWidthUm = Double.NaN;
        this.searchRangeHalfHeightUm = Double.NaN;
        this.searchRangeMinX = Double.NaN;
        this.searchRangeMinY = Double.NaN;
        this.searchRangeMaxX = Double.NaN;
        this.searchRangeMaxY = Double.NaN;
        updateSearchRangePreviewOverlay();
    }

    // ========== Acquisition Overlay Methods ==========

    /** Data holder for one acquired image's thumbnail and stage position. */
    public static class AcquisitionThumbnail {
        public final String imageName;
        public final java.awt.image.BufferedImage thumbnail;
        public final double stageMinX, stageMinY, stageMaxX, stageMaxY;

        public AcquisitionThumbnail(
                String imageName,
                java.awt.image.BufferedImage thumbnail,
                double stageMinX,
                double stageMinY,
                double stageMaxX,
                double stageMaxY) {
            this.imageName = imageName;
            this.thumbnail = thumbnail;
            this.stageMinX = stageMinX;
            this.stageMinY = stageMinY;
            this.stageMaxX = stageMaxX;
            this.stageMaxY = stageMaxY;
        }
    }

    /**
     * Sets the acquisition thumbnail data and composites them into the overlay.
     */
    public void setAcquisitionThumbnails(List<AcquisitionThumbnail> thumbnails) {
        this.acquisitionThumbnails = new ArrayList<>(thumbnails);
        if (acquisitionOverlayVisible) {
            compositeAndDisplayAcquisitions();
        }
    }

    /** True when at least one acquisition thumbnail is cached (overlay may be hidden). */
    public boolean hasLoadedAcquisitionThumbnails() {
        return !acquisitionThumbnails.isEmpty();
    }

    /** Shows or hides the acquisition overlay. */
    public void setAcquisitionOverlayVisible(boolean visible) {
        this.acquisitionOverlayVisible = visible;
        if (visible && !acquisitionThumbnails.isEmpty()) {
            compositeAndDisplayAcquisitions();
        } else {
            acquisitionOverlayView.setVisible(false);
        }
    }

    /** Clears all acquisition thumbnails and hides the overlay. */
    public void clearAcquisitionOverlay() {
        acquisitionThumbnails.clear();
        visibleAcquisitionImages = null;
        acquisitionOverlayVisible = false;
        acquisitionOverlayView.setVisible(false);
        acquisitionOverlayView.setImage(null);
        logger.info("Acquisition overlay cleared");
    }

    /**
     * Restrict which acquisition thumbnails are painted. Pass {@code null} to
     * clear the filter (paint all). Pass an empty set to hide every thumbnail
     * while keeping the loaded data in place.
     */
    public void setVisibleAcquisitionImages(Set<String> imageNames) {
        this.visibleAcquisitionImages = imageNames;
        if (acquisitionOverlayVisible) {
            compositeAndDisplayAcquisitions();
        }
    }

    /**
     * Composites all acquisition thumbnails into a single image at their
     * correct stage positions and displays it via the acquisitionOverlayView.
     */
    private void compositeAndDisplayAcquisitions() {
        if (!acquisitionOverlayVisible || acquisitionThumbnails.isEmpty() || currentInsert == null) {
            acquisitionOverlayView.setVisible(false);
            return;
        }

        // Filter to visible-set if one was specified.
        List<AcquisitionThumbnail> visible = new ArrayList<>();
        for (AcquisitionThumbnail t : acquisitionThumbnails) {
            if (visibleAcquisitionImages == null || visibleAcquisitionImages.contains(t.imageName)) {
                visible.add(t);
            }
        }
        if (visible.isEmpty()) {
            acquisitionOverlayView.setVisible(false);
            return;
        }

        // Determine union stage-space bounding box of all visible thumbnails
        double allMinX = Double.MAX_VALUE, allMinY = Double.MAX_VALUE;
        double allMaxX = -Double.MAX_VALUE, allMaxY = -Double.MAX_VALUE;
        for (AcquisitionThumbnail t : visible) {
            allMinX = Math.min(allMinX, t.stageMinX);
            allMinY = Math.min(allMinY, t.stageMinY);
            allMaxX = Math.max(allMaxX, t.stageMaxX);
            allMaxY = Math.max(allMaxY, t.stageMaxY);
        }

        // Convert corners to screen coordinates (handles axis inversion)
        double[] scrA = stageToScreen(allMinX, allMinY);
        double[] scrB = stageToScreen(allMaxX, allMaxY);
        if (scrA == null || scrB == null) return;

        double screenX = Math.min(scrA[0], scrB[0]);
        double screenY = Math.min(scrA[1], scrB[1]);
        double screenW = Math.abs(scrB[0] - scrA[0]);
        double screenH = Math.abs(scrB[1] - scrA[1]);
        if (screenW < 1 || screenH < 1) return;

        int compW = Math.min((int) Math.ceil(screenW), 4096);
        int compH = Math.min((int) Math.ceil(screenH), 4096);
        if (compW <= 0 || compH <= 0) return;

        java.awt.image.BufferedImage composite =
                new java.awt.image.BufferedImage(compW, compH, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = composite.createGraphics();
        g.setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        for (AcquisitionThumbnail t : visible) {
            double[] tA = stageToScreen(t.stageMinX, t.stageMinY);
            double[] tB = stageToScreen(t.stageMaxX, t.stageMaxY);
            if (tA == null || tB == null) continue;

            int dx = (int) (Math.min(tA[0], tB[0]) - screenX);
            int dy = (int) (Math.min(tA[1], tB[1]) - screenY);
            int dw = (int) Math.abs(tB[0] - tA[0]);
            int dh = (int) Math.abs(tB[1] - tA[1]);

            if (dw > 0 && dh > 0) {
                g.drawImage(t.thumbnail, dx, dy, dw, dh, null);
            }
        }
        g.dispose();

        javafx.scene.image.Image fxImage = SwingFXUtils.toFXImage(composite, null);
        acquisitionOverlayView.setImage(fxImage);
        acquisitionOverlayView.setLayoutX(screenX);
        acquisitionOverlayView.setLayoutY(screenY);
        acquisitionOverlayView.setFitWidth(screenW);
        acquisitionOverlayView.setFitHeight(screenH);
        acquisitionOverlayView.setVisible(true);
    }

    // ========== Multi-slot macro preview (MS orientation check) ==========

    /**
     * Renders each supplied macro over its slot at the given rotation, for the multi-slide
     * orientation check. Each macro is scaled to fill its slot rectangle and rotated
     * clockwise by 0/90/180/270 degrees about the slot center (a 90/270 rotation swaps the
     * fit dimensions so the rotated image still fills the slot). Positions come from the
     * current insert's slot geometry, NOT from any alignment transform -- this is a visual
     * "does this macro, rotated this way, match how I mounted the slide" check, done before
     * any alignment exists. Pass an empty/null list (or call {@link #clearSlotMacroPreviews})
     * to hide it.
     */
    public void setSlotMacroPreviews(java.util.List<SlotMacroPreview> previews) {
        if (!renderingEnabled || currentInsert == null || previews == null || previews.isEmpty()) {
            clearSlotMacroPreviews();
            return;
        }
        java.util.List<StageInsert.SlidePosition> slides = currentInsert.getSlides();
        if (slides == null || slides.isEmpty()) {
            clearSlotMacroPreviews();
            return;
        }

        // Union screen bbox of the slots being previewed.
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        boolean any = false;
        for (SlotMacroPreview p : previews) {
            if (p == null || p.macro() == null || p.slotIndex() < 0 || p.slotIndex() >= slides.size()) continue;
            StageInsert.SlidePosition slot = slides.get(p.slotIndex());
            double[] centre = slotPreviewCentreScreen(p, slot);
            double sw = slot.getWidthUm() * scale;
            double sh = slot.getHeightUm() * scale;
            minX = Math.min(minX, centre[0] - sw / 2.0);
            minY = Math.min(minY, centre[1] - sh / 2.0);
            maxX = Math.max(maxX, centre[0] + sw / 2.0);
            maxY = Math.max(maxY, centre[1] + sh / 2.0);
            any = true;
        }
        if (!any) {
            clearSlotMacroPreviews();
            return;
        }

        int compW = Math.min((int) Math.ceil(maxX - minX), 4096);
        int compH = Math.min((int) Math.ceil(maxY - minY), 4096);
        if (compW <= 0 || compH <= 0) {
            clearSlotMacroPreviews();
            return;
        }

        java.awt.image.BufferedImage composite =
                new java.awt.image.BufferedImage(compW, compH, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = composite.createGraphics();
        g.setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        for (SlotMacroPreview p : previews) {
            if (p == null || p.macro() == null || p.slotIndex() < 0 || p.slotIndex() >= slides.size()) continue;
            StageInsert.SlidePosition slot = slides.get(p.slotIndex());
            double sw = slot.getWidthUm() * scale;
            double sh = slot.getHeightUm() * scale;
            // Draw center relative to the composite origin -- the slide's MEASURED center
            // when an alignment has established one, else the slot's nominal center.
            double[] drawCentre = slotPreviewCentreScreen(p, slot);
            double cx = drawCentre[0] - minX;
            double cy = drawCentre[1] - minY;
            int rot = ((p.rotationDeg() % 360) + 360) % 360;
            // After a 90/270 rotation the drawn image's width/height map to the slot's
            // height/width, so swap the fit box to still fill the slot.
            double drawW = (rot == 90 || rot == 270) ? sh : sw;
            double drawH = (rot == 90 || rot == 270) ? sw : sh;
            java.awt.geom.AffineTransform saved = g.getTransform();
            g.translate(cx, cy);
            g.rotate(Math.toRadians(rot));
            g.drawImage(
                    p.macro(),
                    (int) Math.round(-drawW / 2.0),
                    (int) Math.round(-drawH / 2.0),
                    (int) Math.round(drawW),
                    (int) Math.round(drawH),
                    null);
            g.setTransform(saved);
        }
        g.dispose();

        javafx.scene.image.Image fxImage = SwingFXUtils.toFXImage(composite, null);
        slotPreviewView.setImage(fxImage);
        slotPreviewView.setLayoutX(minX);
        slotPreviewView.setLayoutY(minY);
        slotPreviewView.setFitWidth(maxX - minX);
        slotPreviewView.setFitHeight(maxY - minY);
        slotPreviewView.setVisible(true);

        // Remember the previews and the view state they were rasterized at so
        // repositionSlotPreviews() can follow subsequent zoom (rebuild) / pan (translate).
        this.lastSlotPreviews = previews;
        this.slotPreviewBuiltScale = scale;
        this.slotPreviewBuiltOffsetX = offsetX;
        this.slotPreviewBuiltOffsetY = offsetY;
        this.slotPreviewBuiltLayoutX = minX;
        this.slotPreviewBuiltLayoutY = minY;
    }

    /**
     * Screen center to draw a slot's macro at.
     *
     * <p>A slide sits where it was dropped, not where its holder slot nominally is: the
     * measured landing error on the first alignment point of a multi-slide run was a
     * median 613 um. So once an alignment has measured a slide's center, that is drawn
     * instead of the slot geometry, and the map improves as a run collects alignments.
     *
     * <p>The measured value is in stage microns and goes through {@link #stageToScreen},
     * which is the one place insert origin and axis inversion are applied. Nothing here
     * re-derives a sign, so this cannot disagree with the crosshair.
     */
    private double[] slotPreviewCentreScreen(SlotMacroPreview p, StageInsert.SlidePosition slot) {
        if (p.hasMeasuredCentre()) {
            double[] measured = stageToScreen(p.stageCentreXUm(), p.stageCentreYUm());
            if (measured != null) {
                return measured;
            }
        }
        return new double[] {
            offsetX + slot.getXOffsetUm() * scale + slot.getWidthUm() * scale / 2.0,
            offsetY + slot.getYOffsetUm() * scale + slot.getHeightUm() * scale / 2.0
        };
    }

    /**
     * Keeps the multi-slot macro preview layer aligned with the stage during
     * zoom/pan. Called from {@link #updateOverlays()} (every view-change site).
     * The composite raster bakes in {@code scale}, so a scale change rebuilds it;
     * a pure pan (same scale, changed offset) just translates the ImageView,
     * avoiding a per-drag-event 4096x4096 reallocation.
     */
    private void repositionSlotPreviews() {
        if (lastSlotPreviews == null || lastSlotPreviews.isEmpty() || !slotPreviewView.isVisible()) {
            return;
        }
        if (scale == slotPreviewBuiltScale) {
            slotPreviewView.setLayoutX(slotPreviewBuiltLayoutX + (offsetX - slotPreviewBuiltOffsetX));
            slotPreviewView.setLayoutY(slotPreviewBuiltLayoutY + (offsetY - slotPreviewBuiltOffsetY));
        } else {
            setSlotMacroPreviews(lastSlotPreviews);
        }
    }

    /** Hides the multi-slot macro preview layer. */
    public void clearSlotMacroPreviews() {
        this.lastSlotPreviews = null;
        this.slotPreviewBuiltScale = Double.NaN;
        if (slotPreviewView != null) {
            slotPreviewView.setImage(null);
            slotPreviewView.setVisible(false);
        }
    }

    // ========== Overview Image ==========

    /**
     * Shows an image of the slide area placed by its own stage geometry: pixel column {@code c}
     * covers stage X from {@code xMinUm + c * pixelSizeUm}, row {@code r} stage Y from
     * {@code yMinUm + r * pixelSizeUm}. Columns run along +X and rows along +Y in stage
     * coordinates; {@link #stageToScreen} then applies the insert's axis directions, as for every
     * other stage-space shape. Unlike the macro overlay it needs no scanner preset or alignment.
     *
     * @param image the overview, or null to remove it
     */
    public void setOverviewImage(javafx.scene.image.Image image, double xMinUm, double yMinUm, double pixelSizeUm) {
        if (image == null || !(pixelSizeUm > 0)) {
            clearOverviewImage();
            return;
        }
        overviewXMinUm = xMinUm;
        overviewYMinUm = yMinUm;
        overviewPixelSizeUm = pixelSizeUm;
        overviewView.setImage(image);
        overviewView.setVisible(true);
        updateOverviewPosition();
    }

    /** Removes the overview image. */
    public void clearOverviewImage() {
        overviewView.setImage(null);
        overviewView.setVisible(false);
    }

    private void updateOverviewPosition() {
        javafx.scene.image.Image image = overviewView.getImage();
        if (image == null || currentInsert == null) {
            return;
        }
        double xMax = overviewXMinUm + image.getWidth() * overviewPixelSizeUm;
        double yMax = overviewYMinUm + image.getHeight() * overviewPixelSizeUm;
        double[] a = stageToScreen(overviewXMinUm, overviewYMinUm);
        double[] b = stageToScreen(xMax, yMax);
        if (a == null || b == null) {
            return;
        }
        overviewView.setX(Math.min(a[0], b[0]));
        overviewView.setY(Math.min(a[1], b[1]));
        overviewView.setFitWidth(Math.abs(b[0] - a[0]));
        overviewView.setFitHeight(Math.abs(b[1] - a[1]));
        // An inverted insert axis maps +stage to -screen: mirror the image in place.
        overviewView.setScaleX(b[0] < a[0] ? -1.0 : 1.0);
        overviewView.setScaleY(b[1] < a[1] ? -1.0 : 1.0);
    }

    // ========== Macro Overlay Methods ==========

    /**
     * Sets and displays the macro image overlay.
     *
     * @param macroImage     The processed macro image (BufferedImage), already display-flipped
     * @param transform      The AffineTransform mapping unflipped macro pixels to stage microns
     * @param transformFlipX Whether displayed pixels are X-flipped relative to transform input space
     * @param transformFlipY Whether displayed pixels are Y-flipped relative to transform input space
     */
    /**
     * Sets the macro overlay with scanner-specific positioning parameters.
     *
     * @param macroImage      The cropped+flipped macro image to display
     * @param transform       The macro-to-stage AffineTransform (for multi-slide detection)
     * @param transformFlipX  Whether the display flip needs X correction for transform
     * @param transformFlipY  Whether the display flip needs Y correction for transform
     * @param pixelSizeUm     Macro pixel size in microns (from scanner config, 0 = fit to slide rect)
     * @param xOffsetUm       X offset of overlay relative to slide rect in microns (from scanner config)
     * @param yOffsetUm       Y offset of overlay relative to slide rect in microns (from scanner config)
     */
    public void setMacroOverlay(
            BufferedImage macroImage,
            AffineTransform transform,
            boolean transformFlipX,
            boolean transformFlipY,
            double pixelSizeUm,
            double xOffsetUm,
            double yOffsetUm) {
        // Backward-compatible overload: no anchor metadata supplied. Forwards
        // to the full setter with NaN anchors so updateMacroOverlayPosition
        // takes the legacy 4-corner / config-offset paths.
        setMacroOverlay(
                macroImage,
                transform,
                transformFlipX,
                transformFlipY,
                pixelSizeUm,
                xOffsetUm,
                yOffsetUm,
                Double.NaN,
                Double.NaN,
                Double.NaN,
                Double.NaN);
    }

    /**
     * Sets the macro overlay with full anchor metadata for transform-frame-immune
     * placement. When {@code anchorMacroX/Y} and {@code anchorStageX/Y} are not
     * NaN, the overlay is positioned by anchoring the named display pixel at
     * the stageToScreen position of the named stage point and extending at
     * the fixed {@code pixelSizeUm}. Otherwise falls through to the legacy
     * 4-corner placement (which uses the saved transform's corner mappings).
     *
     * @param anchorMacroX displayed (flipped) macro X coord, or NaN to disable anchor
     * @param anchorMacroY displayed macro Y coord, or NaN
     * @param anchorStageX stage X micrometers the anchor pixel maps to, or NaN
     * @param anchorStageY stage Y micrometers, or NaN
     */
    public void setMacroOverlay(
            BufferedImage macroImage,
            AffineTransform transform,
            boolean transformFlipX,
            boolean transformFlipY,
            double pixelSizeUm,
            double xOffsetUm,
            double yOffsetUm,
            double anchorMacroX,
            double anchorMacroY,
            double anchorStageX,
            double anchorStageY) {
        if (macroImage == null || transform == null) {
            logger.info(
                    "setMacroOverlay called with null args (image={}, transform={}) - clearing",
                    macroImage != null,
                    transform != null);
            clearMacroOverlay();
            return;
        }

        this.macroTransform = transform;
        this.macroWidth = macroImage.getWidth();
        this.macroHeight = macroImage.getHeight();
        this.macroTransformFlipX = transformFlipX;
        this.macroTransformFlipY = transformFlipY;
        this.macroPixelSizeUm = pixelSizeUm;
        this.macroOverlayXOffsetUm = xOffsetUm;
        this.macroOverlayYOffsetUm = yOffsetUm;
        this.anchorMacroX = anchorMacroX;
        this.anchorMacroY = anchorMacroY;
        this.anchorStageX = anchorStageX;
        this.anchorStageY = anchorStageY;
        this.macroOverlayVisible = true;

        boolean haveAnchor = !Double.isNaN(anchorMacroX)
                && !Double.isNaN(anchorMacroY)
                && !Double.isNaN(anchorStageX)
                && !Double.isNaN(anchorStageY)
                && pixelSizeUm > 0;
        logger.info(
                "Setting macro overlay: {}x{} pixels, pixelSize={} um, "
                        + "offset=({}, {}) um, flipCorrection=({}, {}), "
                        + "anchor={}",
                macroWidth,
                macroHeight,
                pixelSizeUm,
                xOffsetUm,
                yOffsetUm,
                transformFlipX,
                transformFlipY,
                haveAnchor
                        ? String.format(
                                "macro(%.2f, %.2f) <-> stage(%.2f, %.2f)",
                                anchorMacroX, anchorMacroY, anchorStageX, anchorStageY)
                        : "(none, legacy preset)");

        // Convert BufferedImage to JavaFX Image
        javafx.scene.image.Image fxImage = SwingFXUtils.toFXImage(macroImage, null);
        macroOverlayView.setImage(fxImage);

        // Update position and size
        updateMacroOverlayPosition();
        macroOverlayView.setVisible(true);

        logger.info("Macro overlay applied and visible (opacity: {})", MACRO_OVERLAY_OPACITY);
    }

    /**
     * Clears and hides the macro image overlay.
     */
    /**
     * Sets whether the map should be flipped to match the Live Viewer orientation.
     * Applies a visual flip transform to the entire canvas.
     */
    public void setFlipsApplied(boolean applied) {
        // Backward-compat overload: caller didn't supply the axis values, default to no flip when
        // applied is false, or flip both axes when applied is true and we have no other context.
        // Prefer the new {@link #setFlipsApplied(boolean, boolean, boolean)} so the parent window
        // can resolve flip per (entry/preset/detector) and pass real values.
        setFlipsApplied(applied, applied, applied);
    }

    /**
     * Apply (or remove) flips on the Stage Map rendering using explicit per-axis values.
     *
     * @param applied  whether flipping is in effect at all (drives the toggle / log)
     * @param flipX    if true and {@code applied}, flip the X axis (horizontal mirror)
     * @param flipY    if true and {@code applied}, flip the Y axis (vertical mirror)
     */
    public void setFlipsApplied(boolean applied, boolean flipX, boolean flipY) {
        this.flipsApplied = applied;
        boolean effX = applied && flipX;
        boolean effY = applied && flipY;
        this.setScaleX(effX ? -1 : 1);
        this.setScaleY(effY ? -1 : 1);
        // The message is text, not map: undo the canvas mirror on it so it reads the same in
        // every orientation (otherwise it is mirrored and unreadable in Camera View).
        noAlignmentLabel.setScaleX(effX ? -1 : 1);
        noAlignmentLabel.setScaleY(effY ? -1 : 1);
        logger.info("Stage Map flips applied: {} (flipX={}, flipY={})", applied, effX, effY);
    }

    /** Returns whether flips are currently applied. */
    public boolean isFlipsApplied() {
        return flipsApplied;
    }

    /**
     * Shows or hides the "No alignment found" message over the map.
     *
     * @param show true when a macro image exists but no alignment resolves for the source
     */
    public void setNoAlignmentMessageVisible(boolean show) {
        noAlignmentLabel.setVisible(show);
    }

    /** Visible for testing. */
    boolean isNoAlignmentMessageVisible() {
        return noAlignmentLabel.isVisible();
    }

    private static javafx.scene.control.Label buildNoAlignmentLabel() {
        javafx.scene.control.Label label =
                new javafx.scene.control.Label("No alignment found for selected source microscope or scanner\n\n"
                        + "Run Utilities > Microscope Alignment for the scanner this slide came from, "
                        + "or choose that scanner in Source.");
        label.setWrapText(true);
        label.setTextAlignment(TextAlignment.CENTER);
        label.setMaxWidth(460);
        label.setMouseTransparent(true);
        label.setStyle("-fx-font-size: 18px; -fx-font-weight: bold; -fx-text-fill: white; "
                + "-fx-background-color: rgba(0,0,0,0.72); -fx-background-radius: 6; -fx-padding: 14 18 14 18;");
        StackPane.setAlignment(label, javafx.geometry.Pos.CENTER);
        label.setVisible(false);
        return label;
    }

    public void clearMacroOverlay() {
        boolean wasVisible = macroOverlayVisible;
        macroOverlayVisible = false;
        macroTransform = null;
        anchorMacroX = Double.NaN;
        anchorMacroY = Double.NaN;
        anchorStageX = Double.NaN;
        anchorStageY = Double.NaN;
        macroOverlayView.setVisible(false);
        macroOverlayView.setImage(null);
        if (macroCoverageListener != null) {
            macroCoverageListener.accept(new double[] {0, 0});
        }
        if (wasVisible) {
            logger.info("Macro overlay cleared");
        }
    }

    /**
     * Updates the macro overlay position based on the macroTransform.
     * <p>
     * Uses the AffineTransform to compute the exact screen position of the macro
     * by mapping the four displayed corners back to the transform's input space
     * (undoing the display flip), transforming to stage coordinates, then converting
     * to screen coordinates. This ensures the macro aligns with the physical slide
     * regardless of differences between config slide dimensions and actual macro extent.
     * <p>
     * For multi-slide inserts, the macro center is still used to identify which
     * slide the macro belongs to (center point is flip-invariant).
     * <p>
     * Called when the canvas resizes or the insert changes.
     */
    private void updateMacroOverlayPosition() {
        if (!macroOverlayVisible || currentInsert == null || macroTransform == null) {
            if (macroOverlayVisible) {
                logger.info(
                        "Cannot update macro overlay position: insert={}, transform={}",
                        currentInsert != null,
                        macroTransform != null);
            }
            return;
        }

        List<StageInsert.SlidePosition> slides = currentInsert.getSlides();
        if (slides.isEmpty()) {
            logger.warn("Macro overlay: no slide positions in insert '{}'", currentInsert.getName());
            return;
        }

        // Multi-slide detection: macro center is flip-invariant (W/2, H/2 in either space)
        if (slides.size() > 1) {
            double[] macroCenter = {macroWidth / 2.0, macroHeight / 2.0};
            double[] stageCenter = new double[2];
            macroTransform.transform(macroCenter, 0, stageCenter, 0, 1);

            StageInsert.SlidePosition match = currentInsert.getSlideAtPosition(stageCenter[0], stageCenter[1]);
            if (match != null) {
                logger.debug("Macro overlay: matched to slide '{}' via transform", match.getName());
            }
        }

        // Pick the target slide (multi-slide detection uses transform center)
        StageInsert.SlidePosition targetSlide = slides.get(0);
        if (slides.size() > 1) {
            double[] macroCenter = {macroWidth / 2.0, macroHeight / 2.0};
            double[] stageCenter = new double[2];
            macroTransform.transform(macroCenter, 0, stageCenter, 0, 1);

            StageInsert.SlidePosition match = currentInsert.getSlideAtPosition(stageCenter[0], stageCenter[1]);
            if (match != null) {
                targetSlide = match;
                logger.debug("Macro overlay: matched to slide '{}' via transform", match.getName());
            }
        }

        // Slide rectangle screen position and dimensions
        double sx = offsetX + targetSlide.getXOffsetUm() * scale;
        double sy = offsetY + targetSlide.getYOffsetUm() * scale;
        double sw = targetSlide.getWidthUm() * scale;
        double sh = targetSlide.getHeightUm() * scale;

        double overlayX, overlayY, overlayW, overlayH;

        boolean haveAnchor = !Double.isNaN(anchorMacroX)
                && !Double.isNaN(anchorMacroY)
                && !Double.isNaN(anchorStageX)
                && !Double.isNaN(anchorStageY)
                && macroPixelSizeUm > 0;

        if (haveAnchor) {
            // Anchor-based positioning: place the macro so that the displayed
            // pixel (anchorMacroX, anchorMacroY) sits exactly at the screen
            // position corresponding to the stage point (anchorStageX,
            // anchorStageY), and extend the macro at the fixed pixelSizeUm.
            //
            // This anchor is the alignment build point: green-box center on
            // the displayed macro <-> data-region center in stage. That
            // mapping is forced exact by saveGeneralTransform, so the overlay
            // is correct at the anchor regardless of any frame error or
            // extrapolation drift in the saved macro->stage transform.
            //
            // The 4-corner path (below) is more sensitive: corners are far
            // from the build anchor and any small scale-direction error
            // amplifies: the cursor can land outside the green box on the
            // macro overlay even though the stage is inside the alignment
            // annotation, when the transform isn't perfect everywhere.
            double[] anchorScreen = stageToScreen(anchorStageX, anchorStageY);
            if (anchorScreen == null) {
                logger.warn(
                        "Anchor stage point ({}, {}) -> null screen; falling through to corners",
                        anchorStageX,
                        anchorStageY);
            } else {
                // The anchor pins the displayed-macro pixel (anchorMacroX,
                // anchorMacroY) to anchorScreen exactly. To make the rest of
                // the macro coincide with stage at its true direction, we
                // also need the macro pixel axis to point the same way as the
                // stage->screen axis: increasing displayed-macro-X must end up
                // at the screen-X corresponding to the stage-X you'd get by
                // applying the saved macro->stage transform and then
                // stageToScreen. That direction is sign(m00) * dirX where
                // dirX = -1 for insert-X-inverted, +1 otherwise. When sX
                // (resp. sY) is negative, ImageView.setScaleX(-1) (resp.
                // setScaleY(-1)) mirrors the rendered content around the
                // ImageView's center, which combined with the shifted
                // overlayX/Y below puts displayed pixels in the right screen
                // direction. Without this the macro is
                // reflected through the anchor: the cursor appears diagonally
                // mirrored from its physical position at any non-anchor point,
                // even though the anchor itself coincides.
                double dirX = currentInsert != null && currentInsert.isXAxisInverted() ? -1.0 : 1.0;
                double dirY = currentInsert != null && currentInsert.isYAxisInverted() ? -1.0 : 1.0;
                double m00 = macroTransform.getScaleX();
                double m11 = macroTransform.getScaleY();
                double sX = dirX * Math.signum(m00 != 0 ? m00 : 1.0);
                double sY = dirY * Math.signum(m11 != 0 ? m11 : 1.0);

                double pxPerMacroPx = macroPixelSizeUm * scale;
                overlayW = macroWidth * pxPerMacroPx;
                overlayH = macroHeight * pxPerMacroPx;

                if (sX >= 0) {
                    overlayX = anchorScreen[0] - anchorMacroX * pxPerMacroPx;
                } else {
                    overlayX = anchorScreen[0] - (macroWidth - anchorMacroX) * pxPerMacroPx;
                }
                if (sY >= 0) {
                    overlayY = anchorScreen[1] - anchorMacroY * pxPerMacroPx;
                } else {
                    overlayY = anchorScreen[1] - (macroHeight - anchorMacroY) * pxPerMacroPx;
                }

                logger.info(
                        "Macro overlay (anchor-based): macro pixel ({}, {}) at screen ({}, {}); "
                                + "overlay ({}, {}) {}x{} px; sign=(sX={}, sY={}) m00={} m11={} dirX={} dirY={}",
                        String.format("%.1f", anchorMacroX),
                        String.format("%.1f", anchorMacroY),
                        String.format("%.1f", anchorScreen[0]),
                        String.format("%.1f", anchorScreen[1]),
                        String.format("%.1f", overlayX),
                        String.format("%.1f", overlayY),
                        String.format("%.1f", overlayW),
                        String.format("%.1f", overlayH),
                        sX,
                        sY,
                        m00,
                        m11,
                        dirX,
                        dirY);

                macroOverlayView.setX(overlayX);
                macroOverlayView.setY(overlayY);
                macroOverlayView.setFitWidth(overlayW);
                macroOverlayView.setFitHeight(overlayH);
                macroOverlayView.setScaleX(sX >= 0 ? 1.0 : -1.0);
                macroOverlayView.setScaleY(sY >= 0 ? 1.0 : -1.0);
                noteMacroSign(sX, sY);
                if (slides.size() == 1) {
                    noteMacroCoverage(
                            new double[] {sx, sy, sw, sh}, new double[] {overlayX, overlayY, overlayW, overlayH});
                }
                return;
            }
        }

        // Transform-driven positioning: place the overlay where the saved
        // macro->stage transform actually maps the macro corners. The
        // transform encodes the manually-aligned mapping from displayed
        // (flipped) macro pixels to stage micrometers, so this is the
        // single source of truth for "where is each macro pixel in stage".
        //
        // Using the transform (rather than slide_rect_left + a scanner-config
        // offset, which on rigs whose slide_size_um is smaller than the cropped
        // macro extent puts the macro's label/holder portion inside the slide
        // rectangle) makes the macro overlay coincide with the actual physical
        // stage region the alignment maps to, regardless of slide_size_um.
        //
        // Transform is purely scale+translate (no rotation/shear), so the
        // macro bounding box in stage is the AABB of the four corners. We
        // map each corner through the transform to stage, then through
        // stageToScreen to get screen coords, then take the screen AABB.
        // Stage axis inversion (handled inside stageToScreen) means screen
        // min/max may come from different macro corners than stage min/max
        // -- we take min/max in SCREEN space directly.
        //
        // macroTransform is guaranteed non-null here by the early return
        // at the top of this method, so there is no "no-transform" fallback here.
        // If one is ever needed, gate it earlier.
        double[][] corners = {
            {0, 0},
            {macroWidth, 0},
            {0, macroHeight},
            {macroWidth, macroHeight}
        };
        double minScreenX = Double.POSITIVE_INFINITY;
        double minScreenY = Double.POSITIVE_INFINITY;
        double maxScreenX = Double.NEGATIVE_INFINITY;
        double maxScreenY = Double.NEGATIVE_INFINITY;
        for (double[] c : corners) {
            double[] stagePt = new double[2];
            macroTransform.transform(c, 0, stagePt, 0, 1);
            double[] scr = stageToScreen(stagePt[0], stagePt[1]);
            if (scr == null) continue;
            if (scr[0] < minScreenX) minScreenX = scr[0];
            if (scr[1] < minScreenY) minScreenY = scr[1];
            if (scr[0] > maxScreenX) maxScreenX = scr[0];
            if (scr[1] > maxScreenY) maxScreenY = scr[1];
        }
        overlayX = minScreenX;
        overlayY = minScreenY;
        overlayW = maxScreenX - minScreenX;
        overlayH = maxScreenY - minScreenY;

        logger.info(
                "Macro overlay (transform-driven) on '{}': screen ({}, {}) {}x{} px from saved macro->stage transform",
                targetSlide.getName(),
                String.format("%.1f", overlayX),
                String.format("%.1f", overlayY),
                String.format("%.1f", overlayW),
                String.format("%.1f", overlayH));

        // Compute the same axis-direction signs as the anchor branch so the
        // 4-corner / fallback paths render the macro pixels in the correct
        // direction. AABB placement gets the bounding rectangle right but
        // ImageView still draws pixel (0,0) at the top-left of that rect; if
        // the macro->stage transform demands the opposite direction, mirror
        // via setScaleX/setScaleY. For PPM (m00 > 0, dirX > 0) this is a no-op.
        double dirX = currentInsert != null && currentInsert.isXAxisInverted() ? -1.0 : 1.0;
        double dirY = currentInsert != null && currentInsert.isYAxisInverted() ? -1.0 : 1.0;
        double m00 = macroTransform.getScaleX();
        double m11 = macroTransform.getScaleY();
        double sX = dirX * Math.signum(m00 != 0 ? m00 : 1.0);
        double sY = dirY * Math.signum(m11 != 0 ? m11 : 1.0);

        macroOverlayView.setX(overlayX);
        macroOverlayView.setY(overlayY);
        macroOverlayView.setFitWidth(overlayW);
        macroOverlayView.setFitHeight(overlayH);
        macroOverlayView.setScaleX(sX >= 0 ? 1.0 : -1.0);
        macroOverlayView.setScaleY(sY >= 0 ? 1.0 : -1.0);
        noteMacroSign(sX, sY);
        if (slides.size() == 1) {
            noteMacroCoverage(new double[] {sx, sy, sw, sh}, new double[] {overlayX, overlayY, overlayW, overlayH});
        }
    }

    // ========== Size Handling ==========

    public void onSizeChanged() {
        if (isRecalculating) {
            return;
        }

        double currentWidth = getWidth();
        double currentHeight = getHeight();
        if (Math.abs(currentWidth - lastWidth) < 2 && Math.abs(currentHeight - lastHeight) < 2) {
            return;
        }

        isRecalculating = true;
        try {
            lastWidth = currentWidth;
            lastHeight = currentHeight;
            backgroundView.setFitWidth(currentWidth);
            backgroundView.setFitHeight(currentHeight);
            calculateScale();
            renderBackground();
            updateOverlays();
        } finally {
            isRecalculating = false;
        }
    }

    @Override
    public boolean isResizable() {
        return true;
    }

    @Override
    protected double computePrefWidth(double height) {
        return initialWidth;
    }

    @Override
    protected double computePrefHeight(double width) {
        return initialHeight;
    }

    /**
     * Triggers a full re-render.
     */
    public void render() {
        renderBackground();
        updateOverlays();
    }

    /**
     * Resets the mouse-wheel zoom and pan back to the fit-to-insert view.
     * Bound to right-click on the map.
     */
    public void resetView() {
        if (currentInsert == null) {
            return;
        }
        calculateScale();
        renderBackground();
        updateOverlays();
    }

    /**
     * Zooms and pans the view so the given stage-coordinate rectangle fills the
     * canvas, leaving a small margin. Unlike {@link #resetView()} (which fits the
     * whole insert), this frames a sub-region -- used by the "Zoom to tissue"
     * control to bring a slot's bounding box into close view. Does NOT change the
     * fit-to-insert baseline ({@code fitScale}); right-click reset still returns to
     * the whole-insert view. Built from the same {@code screen = offset + insert*scale}
     * model as {@link #stageToScreen} / {@link #screenToStage} / {@link #calculateScale}.
     *
     * @param minStageX minimum stage X (um) of the region
     * @param minStageY minimum stage Y (um) of the region
     * @param maxStageX maximum stage X (um) of the region
     * @param maxStageY maximum stage Y (um) of the region
     */
    public void zoomToStageRegion(double minStageX, double minStageY, double maxStageX, double maxStageY) {
        if (currentInsert == null) {
            return;
        }
        double w = getWidth();
        double h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (Double.isNaN(minStageX) || Double.isNaN(minStageY) || Double.isNaN(maxStageX) || Double.isNaN(maxStageY)) {
            return;
        }

        double loX = Math.min(minStageX, maxStageX);
        double hiX = Math.max(minStageX, maxStageX);
        double loY = Math.min(minStageY, maxStageY);
        double hiY = Math.max(minStageY, maxStageY);

        // Region size in insert space equals the stage-span magnitude (the stageToScreen
        // axis inversion is a sign flip, not a scale change), floored to avoid a
        // divide-by-zero on a zero-area box.
        double regionWidthUm = Math.max(hiX - loX, 1.0);
        double regionHeightUm = Math.max(hiY - loY, 1.0);

        double availableWidth = (w - 2 * INSERT_PADDING) * ZOOM_TO_REGION_FILL;
        double availableHeight = (h - 2 * INSERT_PADDING) * ZOOM_TO_REGION_FILL;

        double targetScale = Math.min(availableWidth / regionWidthUm, availableHeight / regionHeightUm);
        // Clamp to the same zoom envelope the mouse wheel uses so we never exceed the
        // deepest allowed zoom or fall below the fit baseline.
        targetScale = Math.max(fitScale * MIN_ZOOM, Math.min(fitScale * MAX_ZOOM, targetScale));

        // Region center in insert space (mirrors the screenToStage inversion).
        double centerStageX = (loX + hiX) / 2.0;
        double centerStageY = (loY + hiY) / 2.0;
        double insertCenterX = currentInsert.isXAxisInverted()
                ? currentInsert.getOriginXUm() - centerStageX
                : centerStageX - currentInsert.getOriginXUm();
        double insertCenterY = currentInsert.isYAxisInverted()
                ? currentInsert.getOriginYUm() - centerStageY
                : centerStageY - currentInsert.getOriginYUm();

        scale = targetScale;
        // screen = offset + insert*scale; place the region center at the canvas center.
        offsetX = w / 2.0 - insertCenterX * scale;
        offsetY = h / 2.0 - insertCenterY * scale;

        logger.info(
                "zoomToStageRegion: region=[{}, {}, {}, {}] um ({} x {} um), scale={} (fit={}), offset=({}, {})",
                String.format("%.0f", loX),
                String.format("%.0f", loY),
                String.format("%.0f", hiX),
                String.format("%.0f", hiY),
                String.format("%.0f", regionWidthUm),
                String.format("%.0f", regionHeightUm),
                String.format("%.6f", scale),
                String.format("%.6f", fitScale),
                String.format("%.1f", offsetX),
                String.format("%.1f", offsetY));

        renderBackground();
        updateOverlays();
    }

    /**
     * Returns the current green bounding-box preview as
     * {@code [minStageX, minStageY, maxStageX, maxStageY]} in stage microns, or
     * {@code null} if no preview box is set. Lets a caller (e.g. the multi-slide
     * panel's "Zoom to tissue" button) zoom to whatever box is currently displayed
     * without tracking it separately.
     */
    public double[] getBoundingBoxPreview() {
        if (Double.isNaN(bboxPreviewMinX)
                || Double.isNaN(bboxPreviewMinY)
                || Double.isNaN(bboxPreviewMaxX)
                || Double.isNaN(bboxPreviewMaxY)) {
            return null;
        }
        return new double[] {bboxPreviewMinX, bboxPreviewMinY, bboxPreviewMaxX, bboxPreviewMaxY};
    }

    /**
     * Returns false - this implementation does not have texture corruption issues.
     */
    public boolean isTextureCorrupted() {
        return false;
    }
}
