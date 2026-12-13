package qupath.ext.qpsc.controller.workflow;

import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.controller.MultiSlideExistingImageWorkflow;
import qupath.ext.qpsc.geometry.TransformationFunctions;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.AttentionPulse;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.ext.qpsc.ui.ThemeColors;
import qupath.ext.qpsc.ui.alignment.SiftAutoAlignHelper;
import qupath.ext.qpsc.ui.style.Fill;
import qupath.ext.qpsc.utilities.DocumentationHelper;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.objects.PathObject;

/**
 * Multi-tile alignment refinement: corrects an existing alignment by an
 * arbitrary rotation + scale + translation (a rigid/similarity correction),
 * not just the translation offset that {@link SingleTileRefinement} solves.
 *
 * <p>Motivation: {@link SingleTileRefinement} keeps the initial transform's
 * rotation and scale and only shifts the origin so ONE picked tile lands
 * exactly ({@code addTranslationToScaledAffine}). If the slide sits rotated in
 * its holder slot -- the "freedom of movement in the quad holder" case -- a
 * single-tile translation is zero error at the picked tile but grows linearly
 * with distance from it (perfect at the tile, far off across the slide). A
 * glass slide is rigid, so its play in the slot is a rotation + translation
 * (and any residual scale is a pixel-size/objective mismatch); correcting it
 * needs at least two measured reference points.
 *
 * <p>Flow: the operator adds 2+ reference points. For each, they pick a tile;
 * the stage moves to that tile's predicted position (from the current
 * alignment); SIFT auto-aligns (or they nudge the stage manually); and the
 * measured stage position is captured. Both the predicted and measured
 * positions are in STAGE micrometers, so the correction between them is a
 * proper similarity with no reflection ambiguity
 * ({@link TransformationFunctions#computeStageSpaceSimilarity}). The correction
 * is composed onto the initial transform. The recovered rotation and scale are
 * shown live as a diagnostic (rotation != 0 -> slide play; scale != 1 ->
 * residual pixel-size mismatch).
 *
 * <p>Returns a {@link SingleTileRefinement.RefinementResult} so the workflow's
 * existing accepted/save handling is reused unchanged.
 */
public class MultiTileRefinement {
    private static final Logger logger = LoggerFactory.getLogger(MultiTileRefinement.class);

    /** Minimum reference points before a similarity can be solved. */
    private static final int MIN_POINTS = 2;

    /**
     * Plausibility thresholds for the recovered correction. A refinement of genuine slide
     * play in a holder slot is a few degrees of rotation and ~1.0 scale. A much larger
     * correction means the base alignment does not match the stage -- most importantly, a
     * rotation near 90/180/270 deg is the signature of a transform that is still axis-swapped
     * (e.g. a stale pre-fix per-slide JSON, or the diagonal-transform fix not taking). Warn at
     * the 2-point mark (the earliest the rotation/scale are known) so the operator can stop
     * before wasting more points. Warn-only, not a hard block -- the operator may know better.
     */
    private static final double ROTATION_WARN_DEG = 10.0;

    private static final double SCALE_WARN_LOW = 0.9;
    private static final double SCALE_WARN_HIGH = 1.1;

    /**
     * Softer band, below the axis-swap band above, at which a THIRD point is worth asking for.
     *
     * <p>A similarity transform has four degrees of freedom and two correspondences supply
     * exactly four equations, so a 2-point fit is exactly determined: it reproduces both points
     * perfectly and its RMS residual is identically zero however badly a point was clicked. The
     * zero is arithmetic, not evidence. Any disagreement between the two points has nowhere to
     * go except rotation and scale, so one mis-measured point does not look like error -- it
     * looks like a rotated, rescaled slide.
     *
     * <p>Measured on a 4-slide run, where three slides fitted at 0.111-0.255 deg
     * with scale inside 0.13%, and the fourth returned 1.418 deg at scale 0.99367 from two points
     * that disagreed by ~198 um over a 7.7 mm baseline. That fit reported RMS 0.00 um and nothing
     * questioned it. These thresholds sit between the two populations: past them, a third point
     * is what tells a genuinely rotated slide apart from a bad click, because with three points
     * the RMS finally measures something.
     */
    private static final double THIRD_POINT_ROTATION_DEG = 0.5;

    private static final double THIRD_POINT_SCALE_DEVIATION = 0.003;

    /**
     * True when a fit is exactly determined -- RMS is structurally zero and says nothing about
     * quality. Reporting "0.0 um" for these reads as a perfect fit, which is the opposite of
     * what it means.
     */
    private static boolean isExactlyDetermined(TransformationFunctions.SimilarityFit fit) {
        return fit.pointCount() <= MIN_POINTS;
    }

    /**
     * True when a 2-point correction is large enough that it could equally be one bad point, and
     * small enough that the axis-swap warning above will not fire. Only meaningful while the fit
     * is exactly determined; with three or more points the RMS carries this signal instead.
     */
    private static boolean shouldAskForThirdPoint(TransformationFunctions.SimilarityFit fit) {
        if (!isExactlyDetermined(fit)) {
            return false;
        }
        return Math.abs(fit.rotationDeg()) > THIRD_POINT_ROTATION_DEG
                || Math.abs(fit.scale() - 1.0) > THIRD_POINT_SCALE_DEVIATION;
    }

    /**
     * One measured correspondence for the similarity solve: the tile's QuPath centroid and
     * the stage position it actually landed at. The centroid (not a precomputed predicted
     * stage) is stored so the solve can recompute predicted positions against the ORIGINAL
     * transform for every point -- consistent even though each point is PREDICTED with a
     * progressively improved estimate (see {@link #computeWorkingEstimate}).
     */
    private record PointMeasure(double[] tileCentroidQP, double[] measuredStage, PathObject tile) {}

    /**
     * Focus points measured during the current refinement, as {stageX, stageY, focusZ}.
     *
     * <p>Refinement already autofocuses at every point it visits -- two or three places
     * millimetres apart on the slide about to be acquired, each one checked by a human
     * looking at the capture pane. Those are the best focus measurements the whole
     * workflow produces, and until now only the last one survived, as a single scalar.
     * Collected here so the slide's focus surface can be fitted from all of them.
     *
     * <p>Taken when the point is CAPTURED, not when its autofocus returns. The capture is
     * where the operator (or SIFT) has looked at the field, and anything that happened in
     * between -- a failed scan followed by a manual focus, the post-SIFT refocus -- is in
     * the Z by then. Recording after the scan can put the Z of a scan that found nothing
     * into a slide's surface (+169.6 where the point was captured ten minutes later at -121).
     *
     * <p>Static for the same reason {@code SlotJumpAutofocus.focusZThisSlide} is:
     * refinement is one interactive flow at a time, and threading a collector through
     * the capture-pane callbacks would touch every signature between here and there.
     * Cleared at the start of each refinement so one run cannot inherit another's.
     */
    private static final List<double[]> focusPointsThisRun = Collections.synchronizedList(new ArrayList<>());

    /**
     * Take the focus points measured by the refinement that just ran, and forget them.
     *
     * <p>Consuming rather than reading: these describe one specific slide in one specific
     * holder position, and handing the same list to a second slide would put the first
     * slide's focus heights into the second slide's surface.
     */
    public static List<double[]> consumeFocusPoints() {
        synchronized (focusPointsThisRun) {
            List<double[]> copy = new ArrayList<>(focusPointsThisRun);
            focusPointsThisRun.clear();
            return copy;
        }
    }

    /**
     * Record the stage position at which one refinement point was captured. Best-effort, on
     * its own thread because the capture completes on the FX thread and the read is a socket
     * round trip.
     */
    private static void recordFocusPoint(int pointNumber) {
        Thread t = new Thread(
                () -> {
                    try {
                        double[] xyz = MicroscopeController.getInstance()
                                .getSocketClient()
                                .getStageXYZ();
                        focusPointsThisRun.add(new double[] {xyz[0], xyz[1], xyz[2]});
                        // The operator accepted this point in focus, whether autofocus found it
                        // or they focused by hand, so the next point on this slide starts from
                        // here with the short scan instead of a full retract-and-approach.
                        SlotJumpAutofocus.noteFocusOnThisSlide(xyz[2]);
                        // And to the safe-Z clearance check: a focus found by hand is still
                        // a measured sample plane, and it is what lets the next slide's
                        // approach be refused when the stage's Z zero has moved since the
                        // approach was validated (PPM 2026-11-12: focus 30 um below a safe Z
                        // validated 443 um above it, and the approach ran 520 um past focus).
                        qupath.ext.qpsc.focus.SafeZClearanceMonitor.recordFocus(xyz[2]);
                        logger.info(
                                "Multi-tile point {}: captured in focus at X={}, Y={}, Z={} um (kept for the "
                                        + "slide's focus surface)",
                                pointNumber,
                                String.format("%.0f", xyz[0]),
                                String.format("%.0f", xyz[1]),
                                String.format("%.2f", xyz[2]));
                    } catch (Exception e) {
                        logger.debug(
                                "Could not record a focus point for refinement point {}: {}",
                                pointNumber,
                                e.getMessage());
                    }
                },
                "MultiTile-FocusPoint-" + pointNumber);
        t.setDaemon(true);
        t.start();
    }

    /**
     * Multi-tile refinement using the trust-SIFT and confidence preferences.
     */
    public static CompletableFuture<SingleTileRefinement.RefinementResult> performRefinement(
            QuPathGUI gui, List<PathObject> annotations, AffineTransform initialTransform) {
        return performRefinement(
                gui,
                annotations,
                initialTransform,
                PersistentPreferences.isTrustSiftAlignment(),
                PersistentPreferences.getSiftConfidenceThreshold());
    }

    /**
     * Multi-tile refinement with explicit SIFT settings.
     *
     * @param trustSift attempt SIFT auto-align at each point before falling back to manual capture
     * @param confidenceThreshold minimum SIFT inlier ratio to auto-accept a point (0.0-1.0)
     */
    public static CompletableFuture<SingleTileRefinement.RefinementResult> performRefinement(
            QuPathGUI gui,
            List<PathObject> annotations,
            AffineTransform initialTransform,
            boolean trustSift,
            double confidenceThreshold) {

        CompletableFuture<SingleTileRefinement.RefinementResult> future = new CompletableFuture<>();
        // Forget the previous slide's focus points before measuring this one's.
        focusPointsThisRun.clear();
        // Camera View before any tile is picked, so the operator chooses on a map oriented like
        // the Live Viewer.
        MultiSlideExistingImageWorkflow.ensureCameraView("multi-tile refinement start");
        logger.info(
                "Starting multi-tile refinement (trustSift={}, threshold={}, annotations={})",
                trustSift,
                confidenceThreshold,
                annotations == null ? 0 : annotations.size());
        // In an automatic multi-slide batch, pick the reference tiles up front so each capture
        // step consumes one instead of waiting for a click. An empty list (tissue thinner than
        // three tiles, or no grid measurements) falls straight back to manual picking -- the
        // operator is asked rather than a boundary tile being chosen silently.
        if (!ReferenceTileSelector.wouldAutoPick()) {
            logger.info(
                    "Multi-tile refinement: picking tiles by hand -- {}",
                    qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.inactiveReason());
            Platform.runLater(
                    () -> showPanel(gui, initialTransform, trustSift, confidenceThreshold, future, List.of()));
            return future;
        }
        // Selection scores texture by reading an image region per candidate tile, and this
        // method can be reached on the FX thread, so do the picking on a worker and open the
        // panel from its result. Same reason AffineTransformationController hops here.
        new Thread(
                        () -> {
                            List<PathObject> autoTiles = resolveAutoTiles(gui, annotations);
                            Platform.runLater(() -> showPanel(
                                    gui, initialTransform, trustSift, confidenceThreshold, future, autoTiles));
                        },
                        "ReferenceTile-Pick")
                .start();
        return future;
    }

    /**
     * Reference tiles chosen by {@link ReferenceTileSelector}, or an empty list when the
     * operator should pick by hand: manual mode, a slide the operator has taken over, or a
     * slide where nothing survives the interior filter.
     */
    private static List<PathObject> resolveAutoTiles(QuPathGUI gui, List<PathObject> annotations) {
        return ReferenceTileSelector.autoPickIfArmed(gui, annotations, ReferenceTileSelector.DEFAULT_TILE_COUNT);
    }

    private static void showPanel(
            QuPathGUI gui,
            AffineTransform initialTransform,
            boolean trustSift,
            double confidenceThreshold,
            CompletableFuture<SingleTileRefinement.RefinementResult> future,
            List<PathObject> autoTiles) {

        // Consumed in order by successive capture steps; empty means "ask the operator".
        java.util.Deque<PathObject> pendingAutoTiles = new java.util.ArrayDeque<>(autoTiles);
        List<PointMeasure> points = new ArrayList<>();
        // The transform used to PREDICT the next point's stage position. Starts as the
        // initial alignment and is refined after every captured point (translation-only
        // after 1 point, full similarity after 2+), so each successive point is predicted
        // closer to the truth instead of repeating the initial transform's error.
        final AffineTransform[] workingEstimate = {new AffineTransform(initialTransform)};

        Stage stage = new Stage();
        QpscWindows.track(stage);
        stage.setTitle("Multi-Tile Alignment Refinement");
        // Dropped setAlwaysOnTop(true): floating over the multi-slide panel occluded
        // its Abort All. Own the QuPath main window instead so this co-floats.
        // TODO(increment: owner=panel) own the consolidated MS panel Stage once
        // reachable; the body fold into Section C is a later increment.
        if (gui != null && gui.getStage() != null) {
            stage.initOwner(gui.getStage());
        }
        // In a multi-slide batch, dock beside the progress panel so this dialog does not cover the
        // Stage Map / live view during refinement (no-op for single-slide runs).
        stage.setOnShown(e -> qupath.ext.qpsc.ui.DialogPlacement.dockBesideBatchAnchor(stage));
        stage.setResizable(false);

        VBox content = new VBox(12);
        content.setPadding(new Insets(18));
        content.setAlignment(Pos.CENTER_LEFT);
        content.setPrefWidth(460);

        Label header = new Label("Multi-Tile Alignment Refinement");
        header.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");

        // Numbered, color-coded alignment steps. Each step's color matches its button so the
        // operator can associate a step with the control that performs it. Spread points out (far
        // apart, not in a line) for the best rotation estimate; each captured point improves the
        // prediction for the next.
        Label stepsHeader = new Label("Alignment steps (repeat 1-3 for each point, then 4):");
        stepsHeader.setStyle("-fx-font-weight: bold;");
        javafx.scene.text.TextFlow step1 = stepLabel(
                "1.  Select a tile with tissue on the QuPath image where you want to image -- the blue "
                        + "\"Select tile\" button moves the stage to its predicted position.",
                "q-step-blue");
        javafx.scene.text.TextFlow step1b =
                stepLabel("1b. Autofocus then runs automatically at that position (no click needed).", null);
        javafx.scene.text.TextFlow step2 = stepLabel(
                "2.  Click the amber \"Auto-Align (SIFT)\" to snap the stage onto that tile.", "q-step-orange");
        Hyperlink siftHelp = new Hyperlink("SIFT struggling? Open the alignment docs, then adjust \"Settings...\"");
        siftHelp.setStyle("-fx-text-fill: " + ThemeColors.WARNING + ";");
        siftHelp.setWrapText(true);
        siftHelp.setMinHeight(Region.USE_PREF_SIZE);
        siftHelp.setOnAction(e -> DocumentationHelper.openDocumentation("microscopeAlignment"));
        javafx.scene.text.TextFlow step2b = stepLabel(
                "2b. If it lands off-target, nudge the stage toward the tile via the Stage Map, then run "
                        + "SIFT again.",
                "q-step-orange");
        javafx.scene.text.TextFlow step3 = stepLabel(
                "3.  Click the teal \"Add reference point\" once the live view matches the tile.", "q-step-teal");
        javafx.scene.text.TextFlow step4 =
                stepLabel("4.  With 2 or more points captured, click the green \"Solve & Save\".", "q-step-green");
        VBox instructions = new VBox(4, stepsHeader, step1, step1b, step2, siftHelp, step2b, step3, step4);

        Label pointsLabel = new Label("Points captured: 0");
        pointsLabel.setStyle("-fx-font-weight: bold;");

        // The "Point N capture" slot from the folded wireframe: a per-point
        // SiftCapturePane is swapped in here while a point is being captured,
        // then cleared. Embedding it (rather than opening a separate always-on-top
        // Stage per point, as showCaptureDialog used to) is what eliminates the
        // stacked capture dialogs.
        VBox captureSlot = new VBox();
        captureSlot.setFillWidth(true);

        Label diagLabel = new Label("Add at least 2 points to solve a correction.");
        diagLabel.setStyle("-fx-font-style: italic; -fx-text-fill: " + ThemeColors.MUTED + ";");
        diagLabel.setWrapText(true);
        diagLabel.setMaxWidth(420);
        diagLabel.setMinHeight(Region.USE_PREF_SIZE);

        Button addButton = new Button("Select tile");
        addButton.setDefaultButton(true);
        // Blue = step 1 "Select tile" in the numbered step list.
        addButton.getStyleClass().add("q-fill-step-blue");
        addButton.setTooltip(new Tooltip("Select an unused tile on the QuPath image, then click; the stage moves "
                + "to it.\nDisabled until exactly one tile is selected that has not already been captured."));

        Button solveButton = new Button("Solve & Save");
        // Green = step 4 "Solve & Save".
        solveButton.getStyleClass().add("q-fill-step-green");
        solveButton.setDisable(true);

        // Skip = acquire with the prior alignment; Cancel (and the window's X) = no
        // acquisition: closing the window must not start a run.
        Button skipButton = new Button("Skip refinement");
        skipButton.setTooltip(new Tooltip("Acquire with the prior alignment, without refining it."));
        Button cancelButton = new Button("Cancel workflow");
        cancelButton.setTooltip(new Tooltip("Close without acquiring. The prior alignment is kept."));

        // Wraps onto a second row in a narrow window instead of cutting the button names.
        javafx.scene.layout.FlowPane buttons =
                new javafx.scene.layout.FlowPane(10, 8, addButton, solveButton, skipButton, cancelButton);
        buttons.setAlignment(Pos.CENTER_LEFT);
        for (Button b : List.of(addButton, solveButton, skipButton, cancelButton)) {
            b.setMinWidth(Region.USE_PREF_SIZE);
        }

        // Live-state row: filled in by the prep pass below. Starts neutral so the dialog does
        // not claim a state it has not checked yet.
        Label liveStateLabel = new Label("Preparing live view...");
        liveStateLabel.setWrapText(true);
        liveStateLabel.setMaxWidth(420);
        liveStateLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: " + ThemeColors.MUTED + ";");

        // The same reminder every other SIFT dialog carries (SingleTileRefinement and the
        // per-tile confirm). Multi-tile is the one that runs unattended batches, so its absence
        // here was the worst place for it to be missing.
        Label focusWarning = SiftAutoAlignHelper.buildFocusSaturationWarning();

        content.getChildren()
                .addAll(
                        header,
                        focusWarning,
                        liveStateLabel,
                        instructions,
                        pointsLabel,
                        captureSlot,
                        diagLabel,
                        buttons);
        stage.setScene(new Scene(content));

        // Set by the countdown wiring further down; invoked once the rig is ready and again after
        // every captured point. A holder because the prep callback below is registered before
        // that wiring exists -- safe because the callback runs via runLater, so it cannot fire
        // until this method has returned and the holder is filled.
        final Runnable[] advanceAutomatically = {() -> {}};

        // Drive the rig into a state SIFT can work in (live running, modality at its alignment
        // reference state), then report. Manual mode: a failure is a visible warning and the
        // operator fixes it by hand. Automatic mode: nobody is watching, so a failure that could
        // not be corrected ends the refinement rather than producing a silently bad alignment.
        AlignmentLivePrep.runForDialog(
                stage,
                liveStateLabel,
                ready -> {
                    addButton.setDisable(!ready);
                    // Only start counting down once the live view is actually usable. Firing
                    // into a disabled "Select tile" would trip the disabled-primary guard and
                    // hand the slide back for a reason that is about to resolve itself.
                    if (ready) {
                        advanceAutomatically[0].run();
                    }
                },
                () -> future.complete(SingleTileRefinement.RefinementResult.blocked(initialTransform, null)));

        // Guides the operator to the next OUTER action: pulse "Select tile" (blue) until 2 points
        // are captured, then pulse "Solve & Save" (green). The embedded SiftCapturePane guides the
        // SIFT/capture sub-steps within a point; the outer pulse is cleared while a point is being
        // captured so the two never compete.
        AttentionPulse outerPulse = new AttentionPulse();

        Runnable refreshDiagnostics = () -> {
            pointsLabel.setText("Points captured: " + points.size());
            if (points.size() < MIN_POINTS) {
                diagLabel.setText("Add at least " + MIN_POINTS + " points to solve a correction.");
                solveButton.setDisable(true);
                outerPulse.highlight(addButton, Fill.STEP_BLUE);
                return;
            }
            TransformationFunctions.SimilarityFit fit = solve(points, initialTransform);
            boolean rotationSuspect = Math.abs(fit.rotationDeg()) > ROTATION_WARN_DEG;
            boolean scaleSuspect = fit.scale() < SCALE_WARN_LOW || fit.scale() > SCALE_WARN_HIGH;
            if (rotationSuspect || scaleSuspect) {
                // The correction is far larger than slide play -> the base alignment does not
                // match the stage. Flag it hard (red) at the earliest point it is knowable.
                logger.warn(
                        "Multi-tile correction implausible after {} points: rotation {} deg, scale {} "
                                + "-- base alignment likely does not match the stage (axis swap / wrong orientation)",
                        fit.pointCount(),
                        String.format("%.2f", fit.rotationDeg()),
                        String.format("%.4f", fit.scale()));
                diagLabel.setStyle("-fx-text-fill: " + ThemeColors.ERROR + "; -fx-font-weight: bold;");
                diagLabel.setText(String.format(
                        "WARNING: correction is rotation %.1f deg, scale %.3f -- much larger than slide play. "
                                + "The base alignment likely does NOT match the stage (a rotation near 90/180/270 "
                                + "means the transform is still axis-swapped -- e.g. a stale per-slide alignment, or "
                                + "the wrong entry orientation). Re-check the alignment before saving; Solve is still "
                                + "available if you are sure.",
                        fit.rotationDeg(), fit.scale()));
            } else if (shouldAskForThirdPoint(fit)) {
                // Not implausible enough to be an axis swap, but too large to accept from two
                // points that cannot contradict each other. A third point is the only thing that
                // can tell "the slide really is rotated" from "one of these two clicks is off".
                logger.warn(
                        "Multi-tile correction from {} points is rotation {} deg, scale {} -- larger than "
                                + "slide play and not checkable at this point count (a 2-point similarity fit is "
                                + "exactly determined, so its RMS is always 0). Advising a third point.",
                        fit.pointCount(),
                        String.format("%.3f", fit.rotationDeg()),
                        String.format("%.5f", fit.scale()));
                diagLabel.setStyle("-fx-text-fill: " + ThemeColors.WARNING + "; -fx-font-weight: bold;");
                diagLabel.setText(String.format(
                        "Add a third point. From %d points the correction is rotation %.2f deg, scale %.4f -- "
                                + "bigger than slide play usually accounts for. Two points fit a rotation and scale "
                                + "exactly, so the fit RMS is 0 no matter how good the points are, and a single "
                                + "mis-measured point looks identical to a genuinely rotated slide. A third point "
                                + "makes the RMS meaningful and settles which it is. Solve is still available.",
                        fit.pointCount(), fit.rotationDeg(), fit.scale()));
                // Keep the operator pointed at "Select tile" rather than "Solve & Save".
                solveButton.setDisable(false);
                outerPulse.highlight(addButton, Fill.STEP_ORANGE);
                return;
            } else {
                diagLabel.setStyle("-fx-font-style: italic; -fx-text-fill: " + ThemeColors.MUTED + ";");
                String rmsText = isExactlyDetermined(fit)
                        // Do not print a residual that is zero by construction: it reads as a
                        // perfect fit when it is really "no check was possible".
                        ? "fit RMS n/a (2 points fit exactly; a third point makes it meaningful)"
                        : String.format("fit RMS %.1f um", fit.rmsResidualUm());
                diagLabel.setText(String.format(
                        "Correction from %d points: rotation %.2f deg, scale %.4f, %s.%s",
                        fit.pointCount(),
                        fit.rotationDeg(),
                        fit.scale(),
                        rmsText,
                        !isExactlyDetermined(fit) && fit.rmsResidualUm() > 25.0
                                ? "  High RMS -- check the captured points before saving."
                                : ""));
            }
            solveButton.setDisable(false);
            outerPulse.highlight(solveButton, Fill.STEP_GREEN);
        };

        // Drives the panel through its own steps during an automatic batch: count down onto
        // "Select tile" while auto-picked tiles remain, then onto "Solve & Save" once enough
        // points are captured. Re-armed after each point because a countdown is one-shot --
        // it fires its button once and stops.
        //
        // Called only when the panel is idle (prep just finished, or a capture just completed
        // and re-enabled the buttons), so it never counts down onto a control that a capture
        // in flight is about to re-enable underneath it.
        advanceAutomatically[0] = () -> {
            String inactive = qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.inactiveReason();
            if (inactive != null) {
                // Say so. Returning silently here is what makes a deliberate stop look like a
                // hang: the panel simply sits there and the log's last line is whatever
                // succeeded just before.
                logger.info("Multi-tile refinement: waiting for the operator -- {}", inactive);
                return;
            }
            if (!pendingAutoTiles.isEmpty()) {
                qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.attach(stage, addButton);
                return;
            }
            if (points.size() >= MIN_POINTS) {
                qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.attach(stage, solveButton);
                return;
            }
            // Out of auto-picked tiles without a solvable set: every remaining point would need
            // a human to pick a tile, and this panel has no countdown that can do that. Say so
            // and notify rather than sitting on an idle dialog for the rest of the batch.
            qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.requestOperatorAttention(
                    "Multi-tile alignment refinement",
                    points.size() + " of " + MIN_POINTS + " reference points captured and no auto-picked tiles left");
        };

        // The next auto-picked tile, or null to open the selection dialog. Gated on the
        // override rather than just on the queue: once the operator has taken this slide back
        // -- by interacting, or because SIFT confidence was too low -- clicking "Select tile"
        // must give them the picker. Handing them the next pre-picked tile instead would move
        // the stage somewhere they did not choose, which is the opposite of taking over. The
        // queue is drained at the same moment so a later re-arm cannot resurrect stale picks.
        java.util.function.Supplier<PathObject> nextAutoTile = () -> {
            if (!ReferenceTileSelector.wouldAutoPick()) {
                if (!pendingAutoTiles.isEmpty()) {
                    logger.info(
                            "Multi-tile refinement: operator has taken this slide over; discarding {} "
                                    + "auto-picked tile(s) and asking instead",
                            pendingAutoTiles.size());
                    pendingAutoTiles.clear();
                }
                return null;
            }
            return pendingAutoTiles.poll();
        };

        // Enabled only when the operator has actually selected a usable tile: one tile, and not
        // one already captured. Discovering either AFTER clicking would leave the picker open
        // with Confirm dead, or accept the click and then reject it with "tile already
        // used" once the stage had already been asked to move.
        java.util.function.Supplier<PathObject> selectedTile = () -> {
            try {
                List<PathObject> tiles = qupath.lib.scripting.QP.getSelectedObjects().stream()
                        .filter(PathObject::isDetection)
                        .filter(o -> o.getMeasurements().containsKey("TileNumber"))
                        .toList();
                return tiles.size() == 1 ? tiles.get(0) : null;
            } catch (Exception ex) {
                logger.debug("Could not read the tile selection: {}", ex.getMessage());
                return null;
            }
        };
        Runnable refreshAddButton = () -> {
            // An auto-picked tile needs no selection: the queue supplies it.
            boolean autoAvailable = ReferenceTileSelector.wouldAutoPick() && !pendingAutoTiles.isEmpty();
            if (autoAvailable) {
                addButton.setDisable(false);
                return;
            }
            PathObject tile = selectedTile.get();
            addButton.setDisable(tile == null || isTileAlreadySelected(tile, points));
        };
        refreshAddButton.run();
        // QuPath fires no event this dialog can bind to for "selection changed", so poll it --
        // the same 500 ms cadence the tile picker itself uses.
        Timeline selectionWatch = new Timeline(new KeyFrame(Duration.millis(500), ev -> refreshAddButton.run()));
        selectionWatch.setCycleCount(Timeline.INDEFINITE);
        selectionWatch.play();
        stage.setOnHidden(ev -> selectionWatch.stop());

        addButton.setOnAction(e -> {
            selectionWatch.pause();
            addButton.setDisable(true);
            solveButton.setDisable(true);
            skipButton.setDisable(true);
            cancelButton.setDisable(true);
            // A point is being captured -- the pane guides SIFT/capture; drop the outer pulse.
            outerPulse.clear();
            // Predict this point with the running estimate (refined by prior points), NOT
            // the raw initial transform.
            capturePoint(
                            stage,
                            gui,
                            workingEstimate[0],
                            points.size() + 1,
                            trustSift,
                            confidenceThreshold,
                            captureSlot,
                            points,
                            nextAutoTile.get())
                    .whenComplete((measure, ex) -> Platform.runLater(() -> {
                        if (ex != null) {
                            logger.warn("Multi-tile point capture failed: {}", ex.getMessage());
                        } else if (measure != null) {
                            points.add(measure);
                            // Fold the new point into the estimate used to predict the next one.
                            workingEstimate[0] = computeWorkingEstimate(points, initialTransform);
                            logger.info(
                                    "Captured multi-tile point {} on tile '{}': centroid=({}, {}), measured=({}, {}); "
                                            + "estimate updated for next prediction",
                                    points.size(),
                                    measure.tile().getName(),
                                    measure.tileCentroidQP()[0],
                                    measure.tileCentroidQP()[1],
                                    measure.measuredStage()[0],
                                    measure.measuredStage()[1]);
                        }
                        // After the first tile is captured, every later pick must be a DIFFERENT
                        // tile -- relabel so the operator knows to move on (the re-selection guard
                        // in capturePoint rejects re-picking an already-used tile).
                        addButton.setText(points.isEmpty() ? "Select tile" : "Select a new tile");
                        // Re-gate rather than blanket-enable: the tile just captured is usually
                        // still selected, and it is not a legal pick.
                        selectionWatch.play();
                        refreshAddButton.run();
                        skipButton.setDisable(false);
                        cancelButton.setDisable(false);
                        refreshDiagnostics.run();
                        // Panel is idle again -- re-arm the countdown for the next step.
                        advanceAutomatically[0].run();
                    }));
        });

        solveButton.setOnAction(e -> {
            outerPulse.clear();
            TransformationFunctions.SimilarityFit fit = solve(points, initialTransform);
            AffineTransform refined = new AffineTransform(fit.correction());
            refined.concatenate(initialTransform);
            // The RMS of an exactly-determined fit is zero by construction. Logging "RMS=0.00"
            // put a false quality signal in the run record, which lets a 1.418 deg correction
            // from two disagreeing points go unquestioned.
            logger.info(
                    "Multi-tile refinement accepted: {} points, rotation={} deg, scale={}, RMS={}",
                    fit.pointCount(),
                    String.format("%.3f", fit.rotationDeg()),
                    String.format("%.5f", fit.scale()),
                    isExactlyDetermined(fit)
                            ? "n/a (exactly determined by 2 points)"
                            : String.format("%.2f um", fit.rmsResidualUm()));
            if (shouldAskForThirdPoint(fit)) {
                logger.warn(
                        "Multi-tile refinement saved with an unchecked correction: rotation={} deg, scale={} "
                                + "from only {} points. If this slide's acquisition lands off-target, this fit is "
                                + "the first thing to re-examine.",
                        String.format("%.3f", fit.rotationDeg()),
                        String.format("%.5f", fit.scale()),
                        fit.pointCount());
            }
            SiftAutoAlignHelper.clearSearchRangeOnStageMap();
            Dialogs.showInfoNotification(
                    "Multi-Tile Refinement",
                    String.format(
                            "Alignment refined from %d points (rotation %.2f deg, scale %.4f).",
                            fit.pointCount(), fit.rotationDeg(), fit.scale()));
            stage.close();
            future.complete(SingleTileRefinement.RefinementResult.accepted(
                    refined, points.get(0).tile()));
        });

        skipButton.setOnAction(e -> {
            outerPulse.clear();
            logger.info(
                    "Multi-tile refinement skipped ({} points captured); acquiring with the prior alignment",
                    points.size());
            SiftAutoAlignHelper.clearSearchRangeOnStageMap();
            stage.close();
            future.complete(SingleTileRefinement.RefinementResult.skipped(
                    initialTransform, points.isEmpty() ? null : points.get(0).tile()));
        });

        cancelButton.setOnAction(e -> {
            outerPulse.clear();
            logger.info(
                    "Multi-tile refinement canceled ({} points captured); no acquisition, prior alignment kept",
                    points.size());
            SiftAutoAlignHelper.clearSearchRangeOnStageMap();
            stage.close();
            future.complete(SingleTileRefinement.RefinementResult.cancelled(
                    initialTransform, points.isEmpty() ? null : points.get(0).tile()));
        });

        stage.setOnCloseRequest(e -> {
            outerPulse.clear();
            if (!future.isDone()) {
                logger.info("Multi-tile refinement window closed with the window's X; refinement canceled");
                SiftAutoAlignHelper.clearSearchRangeOnStageMap();
                future.complete(SingleTileRefinement.RefinementResult.cancelled(
                        initialTransform,
                        points.isEmpty() ? null : points.get(0).tile()));
            }
        });

        refreshDiagnostics.run();
        stage.show();
    }

    /**
     * Captures one reference point: prompt for a tile, move to its predicted stage
     * position, then hand off to an embedded {@link SiftCapturePane} (SIFT auto-align
     * or manual nudge + capture) hosted in {@code captureSlot}. Returns the
     * predicted/measured correspondence, or {@code null} if the operator cancels the
     * tile selection or skips the point.
     *
     * <p>The pane is embedded in the refinement panel's own capture slot rather than
     * opened as a separate always-on-top Stage per point, which removes the stacked
     * capture dialogs. The trust-SIFT auto-accept gate now lives in the pane
     * ({@code capture(trustSift, confidenceThreshold)}) -- same predicate as before
     * ({@code confidence >= confidenceThreshold}).
     */
    private static CompletableFuture<PointMeasure> capturePoint(
            Stage stage,
            QuPathGUI gui,
            AffineTransform estimate,
            int pointNumber,
            boolean trustSift,
            double confidenceThreshold,
            VBox captureSlot,
            List<PointMeasure> alreadySelected,
            PathObject preselectedTile) {

        CompletableFuture<PointMeasure> future = new CompletableFuture<>();

        // A pre-picked tile skips the selection dialog entirely; everything downstream (move,
        // autofocus, SIFT / manual capture, the already-used guard) is identical either way.
        CompletableFuture<PathObject> tileSource;
        if (preselectedTile != null) {
            logger.info(
                    "Multi-tile point {}: using auto-picked tile '{}' (no selection dialog)",
                    pointNumber,
                    preselectedTile.getName());
            tileSource = CompletableFuture.completedFuture(preselectedTile);
        } else {
            tileSource = qupath.ext.qpsc.ui.UIFunctions.promptTileSelectionDialogAsync("Select reference tile #"
                    + pointNumber
                    + " for multi-tile refinement.\n"
                    + "The microscope will move to its predicted position, then SIFT (or a manual nudge) "
                    + "captures where it actually is.");
        }
        tileSource.thenAccept(tile -> {
            if (tile == null || tile.getROI() == null) {
                logger.info("Multi-tile: tile selection canceled for point {}", pointNumber);
                future.complete(null);
                return;
            }
            if (isTileAlreadySelected(tile, alreadySelected)) {
                String label = tile.getName() != null ? tile.getName() : ("TileNumber " + tileNumber(tile));
                logger.info("Multi-tile: tile '{}' already captured for a prior point; rejecting re-selection", label);
                Platform.runLater(() -> Dialogs.showWarningNotification(
                        "Tile already used",
                        "That tile was already captured for this refinement. Select a different tile."));
                future.complete(null);
                return;
            }
            double[] tileCoords = {tile.getROI().getCentroidX(), tile.getROI().getCentroidY()};
            double[] predictedStage = TransformationFunctions.transformQuPathFullResToStage(tileCoords, estimate);
            // DIAGNOSTIC: the actual QuPath->stage
            // mapping for a real tile, using the running estimate. QuPath-X
            // should drive stage-X (not stage-Y). The first point's move (raw
            // initial transform) should land near the picked tile; 90-deg-off means the
            // transform is still axis-swapped -- stop and re-check.
            logger.info(
                    "Multi-tile point {}: tile '{}' QuPath centroid ({}, {}) -> predicted stage ({}, {})",
                    pointNumber,
                    tile.getName(),
                    tileCoords[0],
                    tileCoords[1],
                    predictedStage[0],
                    predictedStage[1]);
            Platform.runLater(() -> WorkflowHelpers.centerAndSelectTile(gui, tile));

            // Stage move is socket I/O: run off the FX thread. Then embed the shared
            // capture pane on the FX thread and let it drive SIFT / manual capture.
            // Camera View for this point before the stage moves and focuses, not after: the
            // operator watches the move and the autofocus on the map. Every point, since the
            // operator may have switched views between points.
            MultiSlideExistingImageWorkflow.ensureCameraView("multi-tile refinement point " + pointNumber);
            new Thread(
                            () -> {
                                try {
                                    MicroscopeController.getInstance()
                                            .moveStageXY(predictedStage[0], predictedStage[1]);
                                    Thread.sleep(500);
                                    // Autofocus-on-jump before capture, so the tile is in
                                    // focus when the capture pane appears. Honors the same
                                    // multiSlideAutofocusOnJump preference as the slot jump
                                    // (default on; no-op when disabled/disconnected). We are
                                    // off the FX thread here, so block until AF settles -- the
                                    // returned future always completes.
                                    // EVERY point, not just the first. Restricting this to point 1
                                    // confused two different things: the 26 um figure that justified
                                    // it is about where a point LANDS, and the search is about
                                    // whether there is tissue to focus on WHERE IT LANDED. Point 2
                                    // can land exactly on its target tile and still find a field
                                    // that is 20% tissue -- observed on an FNA slide, where the
                                    // focus scan then failed and SIFT matched against blur.
                                    //
                                    // The cost argument was wrong too. The search's first offset is
                                    // always (0, 0), so when the field already has tissue it returns
                                    // on attempt 1 of 17 having taken a single frame; every run so
                                    // far has done exactly that. It only actually searches when the
                                    // field is poor, which is precisely when it is worth it.
                                    SlotJumpAutofocus.TissueSearchHint tissueSearch =
                                            SlotJumpAutofocus.tissueSearchForFirstLandmark(
                                                    gui.getImageData()
                                                            .getHierarchy()
                                                            .getDetectionObjects(),
                                                    predictedStage,
                                                    estimate);
                                    SlotJumpAutofocus.runAfterSlotMove(tissueSearch)
                                            .join();
                                    // The point's focus is recorded when it is CAPTURED (see
                                    // hostCapturePane), not here: a scan that failed leaves
                                    // the stage at a Z that describes nothing, and the operator
                                    // may yet focus by hand before capturing.
                                    Platform.runLater(() -> {
                                        // Multi-slide alignment-step start: force Camera View
                                        // + zoom to tissue once, at the first point (no-op
                                        // outside a batch / when the map is closed).
                                        if (pointNumber == 1) {
                                            MultiSlideExistingImageWorkflow.applyAlignStartViewAssists();
                                        }
                                        SiftAutoAlignHelper.drawSearchRangeOnStageMap(
                                                gui, tile, predictedStage[0], predictedStage[1]);
                                        hostCapturePane(
                                                stage,
                                                captureSlot,
                                                gui,
                                                tile,
                                                tileCoords,
                                                pointNumber,
                                                trustSift,
                                                confidenceThreshold,
                                                future);
                                    });
                                } catch (Exception ex) {
                                    logger.warn(
                                            "Multi-tile point {} stage move failed: {} -- falling back to MANUAL "
                                                    + "capture for this point (no auto-SIFT). The move goes over the "
                                                    + "same serial link as the stage, so repeated hits here usually "
                                                    + "mean the controller, not the refinement.",
                                            pointNumber,
                                            ex.getMessage());
                                    // Move failed: present the pane in manual mode (no auto-SIFT).
                                    //
                                    // The view assists run here too. They are pure Stage Map view changes with no
                                    // hardware involvement, so a failed stage move is no reason to skip them -- and
                                    // skipping them is what made a serial fault look like "Camera View stopped
                                    // working": the feature was fine, the run was just taking this branch.
                                    Platform.runLater(() -> {
                                        if (pointNumber == 1) {
                                            MultiSlideExistingImageWorkflow.applyAlignStartViewAssists();
                                        }
                                        hostCapturePane(
                                                stage,
                                                captureSlot,
                                                gui,
                                                tile,
                                                tileCoords,
                                                pointNumber,
                                                false,
                                                confidenceThreshold,
                                                future);
                                    });
                                }
                            },
                            "MultiTile-Point-" + pointNumber)
                    .start();
        });

        return future;
    }

    /**
     * True if {@code tile} was already captured for an earlier point in this refinement
     * session. Matched by the stable {@code TileNumber} measurement when both carry it,
     * else by object identity (the same detection objects persist in the hierarchy).
     */
    private static boolean isTileAlreadySelected(PathObject tile, List<PointMeasure> selected) {
        Double id = tileNumber(tile);
        for (PointMeasure pm : selected) {
            PathObject prior = pm.tile();
            if (prior == tile) {
                return true;
            }
            Double priorId = tileNumber(prior);
            if (id != null && priorId != null && id.doubleValue() == priorId.doubleValue()) {
                return true;
            }
        }
        return false;
    }

    /** The stable {@code TileNumber} measurement of a tile detection, or null when absent. */
    private static Double tileNumber(PathObject tile) {
        if (tile == null
                || tile.getMeasurements() == null
                || !tile.getMeasurements().containsKey("TileNumber")) {
            return null;
        }
        double v = tile.getMeasurements().get("TileNumber").doubleValue();
        return Double.isNaN(v) ? null : v;
    }

    /**
     * Embeds a fresh {@link SiftCapturePane} into {@code captureSlot} and wires its
     * result to {@code future}: a captured/auto-accepted stage position becomes a
     * {@link PointMeasure} (with the tile's QuPath centroid preserved for the solve),
     * a skip completes with {@code null}. Clears the slot when the pane settles. Must
     * be called on the FX thread.
     */
    /**
     * One instruction line: the quoted button name in the button's color and bold, the rest in
     * the theme's normal text color.
     *
     * @param text       the line; its first double-quoted part is the button name
     * @param stepClass  {@code q-step-blue}, {@code -orange}, {@code -teal} or {@code -green}
     *                   (qpsc.css); null for a line with no button
     */
    static javafx.scene.text.TextFlow stepLabel(String text, String stepClass) {
        String[] parts = splitAtQuoted(text);
        javafx.scene.text.TextFlow flow = new javafx.scene.text.TextFlow();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) {
                continue;
            }
            javafx.scene.text.Text t = new javafx.scene.text.Text(parts[i]);
            t.getStyleClass().add(i == 1 && stepClass != null ? stepClass : "q-text-run");
            flow.getChildren().add(t);
        }
        // Wrap at a fixed width and keep the wrapped height, so the VBox cannot squeeze the line
        // when a tall SiftCapturePane is embedded below it (the window is not resizable).
        flow.setMaxWidth(420);
        flow.setPrefWidth(420);
        flow.setMinHeight(Region.USE_PREF_SIZE);
        return flow;
    }

    /**
     * {@code text} split around its first double-quoted part: before, the quoted part (quotes
     * kept), after. Without a quoted part, the whole text is the first element.
     */
    static String[] splitAtQuoted(String text) {
        int open = text.indexOf('"');
        int close = open < 0 ? -1 : text.indexOf('"', open + 1);
        if (close < 0) {
            return new String[] {text, "", ""};
        }
        return new String[] {text.substring(0, open), text.substring(open, close + 1), text.substring(close + 1)};
    }

    private static void hostCapturePane(
            Stage stage,
            VBox captureSlot,
            QuPathGUI gui,
            PathObject tile,
            double[] tileCoords,
            int pointNumber,
            boolean autoRunSift,
            double confidenceThreshold,
            CompletableFuture<PointMeasure> future) {
        // gateCaptureOnSift=false: multi-tile allows a manual nudge + capture without
        // a prior SIFT run (unlike single-tile's Save-after-SIFT gate). SIFT moves the
        // stage by -offset with no rig transform (the match resolves orientation), so
        // the pane needs no alignment transform.
        SiftCapturePane pane = new SiftCapturePane(gui, tile, false, "Add reference point", true);
        captureSlot.getChildren().setAll(pane);
        // The window is non-resizable, so grow it to fit the embedded pane instead of squeezing the
        // instruction labels above it. Paired with the clear() below to shrink back when the pane exits.
        stage.sizeToScene();
        pane.capture(autoRunSift, confidenceThreshold)
                .whenComplete((measured, ex) -> Platform.runLater(() -> {
                    captureSlot.getChildren().clear();
                    stage.sizeToScene();
                    if (ex != null) {
                        logger.warn("Multi-tile capture pane failed: {}", ex.getMessage());
                        future.complete(null);
                    } else if (measured != null) {
                        // The stage is where the operator (or SIFT) confirmed the tile, in
                        // whatever focus they confirmed it in: this is the measurement the
                        // slide's focus surface wants.
                        recordFocusPoint(pointNumber);
                        future.complete(new PointMeasure(tileCoords, measured, tile));
                    } else {
                        future.complete(null);
                    }
                }));
    }

    /**
     * Solves the stage-space similarity from the captured correspondences. Predicted
     * positions are recomputed against the ORIGINAL {@code initialTransform} (not the
     * running estimate) so every point is compared on the same footing, regardless of the
     * progressively-refined estimate each was predicted with.
     */
    private static TransformationFunctions.SimilarityFit solve(
            List<PointMeasure> points, AffineTransform initialTransform) {
        double[][] predicted = new double[points.size()][];
        double[][] measured = new double[points.size()][];
        for (int i = 0; i < points.size(); i++) {
            predicted[i] = TransformationFunctions.transformQuPathFullResToStage(
                    points.get(i).tileCentroidQP(), initialTransform);
            measured[i] = points.get(i).measuredStage();
        }
        return TransformationFunctions.computeStageSpaceSimilarity(predicted, measured);
    }

    /**
     * The transform used to PREDICT the next reference point, refined by the points captured
     * so far. With 1 point it applies a translation-only correction (shift the initial
     * transform so that point lands exactly), which already removes most of the initial
     * offset. With 2+ points it applies the full similarity (rotation + scale + translation).
     * Composed onto {@code initialTransform} so it maps QuPath pixels -> stage.
     */
    private static AffineTransform computeWorkingEstimate(List<PointMeasure> points, AffineTransform initialTransform) {
        if (points.isEmpty()) {
            return new AffineTransform(initialTransform);
        }
        if (points.size() == 1) {
            double[] centroid = points.get(0).tileCentroidQP();
            double[] predicted = TransformationFunctions.transformQuPathFullResToStage(centroid, initialTransform);
            double[] measured = points.get(0).measuredStage();
            AffineTransform est =
                    AffineTransform.getTranslateInstance(measured[0] - predicted[0], measured[1] - predicted[1]);
            est.concatenate(initialTransform);
            return est;
        }
        TransformationFunctions.SimilarityFit fit = solve(points, initialTransform);
        AffineTransform est = new AffineTransform(fit.correction());
        est.concatenate(initialTransform);
        return est;
    }
}
