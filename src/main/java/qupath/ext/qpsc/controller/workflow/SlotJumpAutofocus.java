package qupath.ext.qpsc.controller.workflow;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.controller.TestAutofocusWorkflow;
import qupath.ext.qpsc.focus.SafeZClearanceMonitor;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient;
import qupath.ext.qpsc.service.microscope.MountedHardware;
import qupath.ext.qpsc.ui.focus.AutofocusCancelWindow;
import qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;

/**
 * Autofocus-on-slot-jump for the multi-slide alignment step.
 *
 * <p>Fires the Live Viewer's autofocus once the stage has reached a slot, BEFORE the operator
 * aligns, so the tissue is already in focus. Honors the {@code LiveViewerAutofocusMethod}
 * preference the Live Viewer button reads: when it is STREAMING and a Live Viewer stream is open,
 * it runs the STREAMING focus scan ({@code streamingFocus} / STRMAFZ) -- a full focus SEARCH,
 * which is what a slot jump needs since each slide can be at a very different Z. When the
 * preference is SWEEP, or no stream is open, it runs the stepped wide search
 * ({@code testAdaptiveAutofocus} with {@code wideSearch} / TESTADAF {@code --wide-search}), the
 * search an acquisition runs at its first tissue tile. It never runs a drift check here: a drift check can
 * refuse a 20 um move on a new slide and report that as focused.
 *
 * <p><b>Settle-gate.</b> The caller ({@code AffineTransformationController}) issues the slot
 * auto-move via {@link MicroscopeController#moveStageXY} immediately before calling
 * {@link #runAfterSlotMove()}. That move is a BLOCKING socket round-trip (the {@code MOVE}
 * command returns its 8-byte ack only after the stage arrives -- see
 * {@code documentation/developer/SOCKET_PROTOCOL.md}), so the stage move is COMPLETE by the time
 * this method runs. Autofocus then runs on a daemon thread and the caller sequences the
 * tile-selection confirm dialog on the returned future, so AF never fires mid-move and the
 * operator cannot start aligning until focus finishes.
 *
 * <p>Autofocus is an aid, not a gate: the returned future ALWAYS completes (even on AF failure),
 * so the alignment step proceeds to tile selection regardless.
 *
 * <p>Streaming path keeps the live stream RUNNING (the server-side scan analyzes streamed frames),
 * unlike the stepped search, which stops all live viewing for exclusive camera access. Both run on the
 * same {@code MultiSlide-SlotJumpAF} daemon thread and complete the returned future when done.
 */
public final class SlotJumpAutofocus {

    private static final Logger logger = LoggerFactory.getLogger(SlotJumpAutofocus.class);

    /**
     * Edge-retry attempt budget for the slot-jump streaming scan, passed as {@code --max-attempts}.
     *
     * <p>This is deliberately higher than the server default (MAX_EDGE_RETRIES + 1 = 3) BECAUSE this
     * is the slide-change case: we have just traveled to a fresh slide whose true focus depends on
     * its mounting-media thickness and can sit well beyond one narrow sweep from the previous slide's
     * Z. Rather than widen the per-scan {@code sweep_range_um} (which the config intentionally keeps
     * small, and which the operator is warned against enlarging globally), we let the designed
     * edge-retry march take MORE narrow steps toward focus. Extra attempts cost time only when focus
     * is actually far -- a near-seed scan still commits on attempt 1 and stops. Worst-case wall time
     * stays within the 180 s STRMAFZ read timeout (each attempt ~5-6 s, so 6 attempts + Brent ~40 s).
     */
    private static final int SLOT_JUMP_MAX_AF_ATTEMPTS = 6;

    /**
     * Attempt budget once focus is already known on this slide (a later refinement point): the
     * server's own default. Its focus is microns from the one measured, so a scan that has not
     * found it in three narrow steps is marching away from it, not toward it.
     */
    private static final int SAME_SLIDE_MAX_AF_ATTEMPTS = 3;

    /** Sink for the AF-phase status line (Section B of the multi-slide panel). */
    public interface StatusSink {
        /**
         * @param message ASCII status text (e.g. "Focusing...", "Ready")
         * @param error true to render as a failure (amber), false for a normal phase
         */
        void update(String message, boolean error);
    }

    private static volatile StatusSink statusSink;

    private SlotJumpAutofocus() {}

    /** Registers the status sink (the panel's Section-B AF label). Pass null to clear. */
    public static void setStatusSink(StatusSink sink) {
        statusSink = sink;
    }

    /** Clears the status sink (call when the multi-slide panel closes). */
    public static void clearStatusSink() {
        statusSink = null;
    }

    /**
     * Announces that autofocus did NOT run, and why.
     *
     * <p>A {@code logger.info} alone would not do, since {@link #publish} reaches a
     * sink that ONLY the multi-slide panel registers -- in a single-slide refinement the
     * message would go nowhere, and an operator could align against an out-of-focus tile with
     * no indication that focusing had been skipped. This always surfaces: to the panel when
     * there is one, and as a notification when there is not.
     *
     * @param what short reason, e.g. "microscope not connected"
     */
    /**
     * Flags a SUCCESS whose numbers do not describe a validated focus peak.
     *
     * <p>The server reports {@code n} and {@code span} for its FINAL attempt only, while the
     * total travel accumulates across up to six re-centred attempts. Two shapes are worth
     * saying out loud, because both look identical to a good result in the log otherwise:
     * <ul>
     *   <li><b>Too few samples.</b> A peak cannot be validated from a handful of points. A
     *       slot jump has returned SUCCESS on {@code n=3} while moving 194.7 um.</li>
     *   <li><b>Travel far exceeding the sampled span.</b> Legitimate after several attempts,
     *       but it also means the final scan never saw the starting position, so nothing
     *       cross-checks the direction it walked.</li>
     * </ul>
     *
     * <p>This does not reject the result -- such a scan can still land near true focus.
     * It makes a marginal success visible instead of indistinguishable from a clean one.
     */
    private static void warnIfImplausible(MicroscopeSocketClient.StreamingFocusResult result) {
        boolean fewSamples = result.nSamples < MIN_PLAUSIBLE_AF_SAMPLES;
        boolean movedBeyondScan = result.zSpan > 0 && Math.abs(result.zShift) > result.zSpan;
        if (!fewSamples && !movedBeyondScan) {
            return;
        }
        String why = fewSamples
                ? ("only " + result.nSamples + " samples in the final scan")
                : String.format("moved %.1f um but the final scan covered only %.1f um", result.zShift, result.zSpan);
        logger.warn(
                "Slot-jump AF reported SUCCESS but the result is weakly supported: {} (z {} -> {}). "
                        + "Check focus before aligning.",
                why,
                result.initialZ,
                result.finalZ);
        publish("Focus uncertain -- " + why, true);
    }

    /**
     * Below this many samples in the final scan, a reported peak is not meaningfully validated.
     * Normal scans in practice return 20-100 samples.
     */
    private static final int MIN_PLAUSIBLE_AF_SAMPLES = 10;

    /**
     * The focus Z saved on the open slide's per-slide alignment JSON, or null when that slide
     * has never been aligned.
     *
     * <p>Uses the same lookup key {@code checkForSlideAlignment} uses to find the alignment
     * itself, so the seed and the transform always come from the same record. Returns null on
     * any failure -- a missing seed costs a slower scan, whereas a seed read from the WRONG
     * slide's record would drive the stage somewhere arbitrary before scanning.
     */
    private static Double resolveSavedFocusZ() {
        try {
            QuPathGUI gui = QuPathGUI.getInstance();
            if (gui == null || gui.getProject() == null || gui.getImageData() == null) {
                return null;
            }
            String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
            if (imageName == null) {
                return null;
            }
            String key = AlignmentHelper.resolveMacroLookupKey(gui.getProject(), gui.getImageData(), imageName);
            return (key == null) ? null : AffineTransformManager.loadSlideFocusZ(gui.getProject(), key);
        } catch (Exception e) {
            logger.debug("Slot-jump AF: no saved focus Z available ({})", e.getMessage());
            return null;
        }
    }

    /**
     * Whether this slot jump may use approach-from-safe-Z, and with what bounds.
     *
     * @param safeZUm           retracted position, or NaN to use the standard scan
     * @param approachMaxUm     signed travel bound from the safe Z, or NaN
     * @param requireTissueGate commit only where tissue is detected
     */
    private record ApproachPlan(
            double safeZUm, double approachMaxUm, boolean requireTissueGate, String disabledReason) {
        static ApproachPlan disabled(String reason) {
            return new ApproachPlan(Double.NaN, Double.NaN, false, reason);
        }

        boolean enabled() {
            return !Double.isNaN(safeZUm) && !Double.isNaN(approachMaxUm);
        }
    }

    /**
     * Focuses for the pre-acquisition alignment check, escalating only if it has to.
     *
     * <p>Narrow search first, because the correction wanted is drift since the slide was
     * aligned rather than a fresh hunt: it is quick and it cannot wander. Only when that
     * fails does this reach for approach-from-safe-Z, and only when
     * {@link #resolveApproachPlan} licenses it for this combination -- the approach drives
     * the objective the whole way toward the sample along a path nobody watches, which is
     * why it is measured rather than assumed. Unlicensed, the narrow failure stands.
     *
     * <p>Neither range is chosen here. The narrow scan passes no override, so the server uses
     * {@code sweep_range_um} from {@code autofocus_<scope>.yml} -- the same value every other
     * narrow drift check on this rig uses, and the one an operator tunes when the stage
     * changes. The approach distance comes from the Focus Approach Validation measurement. A
     * range invented in Java would be a third, invisible answer to a question the
     * configuration already answers.
     *
     * <p>Lives here rather than in the caller so the licensing rule has one home.
     *
     * @param configPath server-side microscope config path
     * @param modality   modality the server resolves autofocus settings by
     * @param objective  objective id, for the approach licence
     * @param knownFocusZUm the slide's focus from setup or an earlier point, or null when unknown
     * @return the focused Z (um) if either attempt succeeded, else null
     */
    static Double focusForAlignmentCheck(String configPath, String modality, String objective, Double knownFocusZUm) {
        if (configPath == null || configPath.isBlank() || modality == null || modality.isBlank()) {
            return null;
        }
        MicroscopeSocketClient client = MicroscopeController.getInstance().getSocketClient();
        // A Cancel on the Live Viewer's Autofocus button and in a small window, as for the
        // slot-jump autofocus: the check's focus otherwise showed only "Autofocusing...".
        Runnable cancelSearch = () -> {
            Thread abortThread = new Thread(
                    () -> {
                        try {
                            client.abortStreamingFocus();
                        } catch (IOException e) {
                            logger.warn("Alignment-check focus cancel: ABORTAF failed: {}", e.getMessage());
                        }
                    },
                    "AlignmentCheck-AF-Cancel");
            abortThread.setDaemon(true);
            abortThread.start();
        };
        LiveViewerWindow.beginExternalAutofocus(cancelSearch);
        AutofocusCancelWindow cancelWindow =
                AutofocusCancelWindow.show("Focusing for the alignment check.", cancelSearch);
        try {
            return focusForAlignmentCheck(client, configPath, modality, objective, knownFocusZUm);
        } finally {
            LiveViewerWindow.endExternalAutofocus();
            cancelWindow.close();
        }
    }

    private static Double focusForAlignmentCheck(
            MicroscopeSocketClient client, String configPath, String modality, String objective, Double knownFocusZUm) {
        try {
            MicroscopeSocketClient.StreamingFocusResult narrow =
                    // Double.NaN = no override, so the server uses sweep_range_um from the
                    // autofocus YAML. It logs the value it picked, so the log still says what ran.
                    client.streamingFocus(configPath, null, modality, Double.NaN);
            if (narrow.status == MicroscopeSocketClient.StreamingFocusResult.Status.SUCCESS) {
                logger.info(
                        "Alignment-check focus: narrow search succeeded, z {} -> {}",
                        String.format("%.2f", narrow.initialZ),
                        String.format("%.2f", narrow.finalZ));
                return narrow.finalZ;
            }
            if (narrow.status == MicroscopeSocketClient.StreamingFocusResult.Status.ABORTED) {
                // Canceled (the Cancel button, or Abort All): no second, longer search.
                logger.info("Alignment-check focus: canceled; matching at the Z the stage has");
                return null;
            }
            logger.warn(
                    "Alignment-check focus: narrow search did not succeed ({}); trying the "
                            + "retract-and-approach scan",
                    narrow.status);
        } catch (Exception e) {
            logger.warn("Alignment-check focus: narrow search failed ({}); trying the approach scan", e.getMessage());
        }

        if (!approachAfterNarrowFailure(knownFocusZUm)) {
            logger.info(
                    "Alignment-check focus: nothing to focus on near the slide's known focus Z {}; this point is"
                            + " probably empty glass, so no approach scan. Matching at that Z",
                    String.format("%.2f", knownFocusZUm));
            return null;
        }
        ApproachPlan plan = resolveApproachPlan(configPath, modality, objective);
        if (!plan.enabled()) {
            logger.warn(
                    "Alignment-check focus: approach-from-safe-Z is not licensed here ({}), so the narrow "
                            + "failure stands. The check will match at the Z it has.",
                    plan.disabledReason());
            return null;
        }
        try {
            MicroscopeSocketClient.StreamingFocusResult approach = client.streamingFocus(
                    configPath,
                    null,
                    modality,
                    Double.NaN,
                    false,
                    SLOT_JUMP_MAX_AF_ATTEMPTS,
                    plan.safeZUm(),
                    plan.approachMaxUm(),
                    plan.requireTissueGate());
            if (approach.status == MicroscopeSocketClient.StreamingFocusResult.Status.SUCCESS) {
                logger.info(
                        "Alignment-check focus: approach scan succeeded, z {} -> {}",
                        String.format("%.2f", approach.initialZ),
                        String.format("%.2f", approach.finalZ));
                return approach.finalZ;
            }
            logger.warn("Alignment-check focus: approach scan did not succeed ({})", approach.status);
        } catch (Exception e) {
            logger.warn("Alignment-check focus: approach scan failed ({})", e.getMessage());
        }
        return null;
    }

    /**
     * Whether a failed narrow search should escalate to the retract-and-approach scan. Only when
     * the slide's focus is unknown: a narrow search around a known focus that finds nothing means
     * the field is empty, and an approach scan there drives hundreds of micrometres over glass.
     *
     * @param knownFocusZUm the slide's focus from setup or an earlier point, or null
     * @return true when the approach may run
     */
    static boolean approachAfterNarrowFailure(Double knownFocusZUm) {
        return knownFocusZUm == null || !Double.isFinite(knownFocusZUm);
    }

    /**
     * Licenses approach-from-safe-Z only when a Focus Approach Validation run has measured
     * this combination and still applies.
     *
     * <p>This is the gate, and it matters because the approach is the MORE DANGEROUS option --
     * it drives the objective the whole way toward the sample along a path nobody watches,
     * where the standard scan creeps in 30 um steps near the last focus. The two things that
     * make that defensible -- that the metric peaks at the sample rather than on glass, and how
     * far the sample is from the retraction point -- are measurements, not settings. Without
     * them the standard scan runs instead: slower, but it assumes nothing unverified about this
     * rig. Never make the approach the default for an unvalidated combination.
     *
     * <p>Deliberately NOT a hard block on the workflow. Refusing to acquire because a
     * characterisation is missing would strand a rig that has been focusing fine for months;
     * the operator is told (in the multi-slide assignment dialog) and the run proceeds on the
     * old path.
     */
    private static ApproachPlan resolveApproachPlan(String configPath, String modality, String objective) {
        try {
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
            String scope = mgr.getString("microscope", "name");
            if (scope == null || modality == null || objective == null) {
                return ApproachPlan.disabled("scope, modality or objective is unknown");
            }
            var record = qupath.ext.qpsc.focus.FocusApproachValidationStore.find(scope, modality, objective);
            if (record == null) {
                logger.info(
                        "Slot-jump AF: no focus-approach validation for {}/{}/{}; using the standard scan",
                        scope,
                        modality,
                        objective);
                return ApproachPlan.disabled("no focus-approach validation for this modality/objective");
            }
            if (!record.usable()) {
                logger.warn(
                        "Slot-jump AF: focus-approach validation FAILED for {}/{}; using the standard scan ({})",
                        modality,
                        objective,
                        String.join("; ", record.reasons()));
                return ApproachPlan.disabled("focus-approach validation failed when it was measured");
            }
            // Per insert: a dish stands far taller than a slide, so the scope-wide safe Z
            // clears only whatever was mounted when it was measured.
            String insertId = qupath.ext.qpsc.preferences.PersistentPreferences.getStageMapInsert();
            Double currentSafeZ = mgr.getSafeZUm(insertId, modality);
            String stale = record.isStaleAgainst(currentSafeZ);
            if (stale != null) {
                logger.warn("Slot-jump AF: focus-approach validation is stale ({}); using the standard scan", stale);
                return ApproachPlan.disabled(stale);
            }
            // Travel bound: the measured distance plus headroom for slide-to-slide variation,
            // SIGNED from the two positions the validation actually measured. The sign is what
            // lets the server avoid inferring which way retracts; an unsigned bound sends the
            // scan away from the sample on a rig where retract is the positive direction.
            double bound = record.signedApproachBoundUm(APPROACH_HEADROOM_UM);
            if (Double.isNaN(bound)) {
                logger.info("Slot-jump AF: validation record has no usable approach bound; using the standard scan");
                return ApproachPlan.disabled("the validated approach distance is unusable");
            }
            // A focus already measured on THIS carrier in THIS run outranks the record. The
            // record is keyed by scope, modality and objective only -- not by insert, and not by
            // the Z frame a Prior stage loses at every power cycle -- so its distance can be
            // hundreds of micrometres wrong for the carrier that is actually mounted, and the
            // headroom then becomes the travel the scan spends PAST the sample. E.g. a
            // record saying 443 um while the slide is in focus 121 um from safe
            // Z: the approach drives through the sample plane and 450 um beyond it.
            String disagreement = approachDistanceProblem(
                    currentSafeZ,
                    record.approachDistanceUm(),
                    SafeZClearanceMonitor.focusPositionsThisRun(),
                    APPROACH_HEADROOM_UM);
            if (disagreement != null) {
                logger.warn("Slot-jump AF: approach-from-safe-Z refused ({}); using the standard scan", disagreement);
                return ApproachPlan.disabled(disagreement);
            }
            // Where the stage is NOW must agree with the record: safe Z has to be a retraction
            // from here. E.g. a record saying focus lies below safe Z 0 while the
            // slide is in focus at +258: "retract to safe Z" then drives 258 um the other way and
            // the scan continues 330 um further, far from any focus.
            double currentZ;
            try {
                currentZ = qupath.ext.qpsc.service.microscope.MicroscopeController.getInstance()
                        .getStagePositionZ();
            } catch (Exception e) {
                logger.warn("Slot-jump AF: stage Z unreadable ({}); using the standard scan", e.getMessage());
                return ApproachPlan.disabled("the stage Z could not be read to check the approach direction");
            }
            String wrongSide = approachSideProblem(currentSafeZ, bound, currentZ);
            if (wrongSide == null) {
                wrongSide = mgr.validateSafeZDirection(currentSafeZ, currentZ);
            }
            if (wrongSide != null) {
                logger.warn("Slot-jump AF: approach-from-safe-Z refused ({}); using the standard scan", wrongSide);
                return ApproachPlan.disabled(wrongSide);
            }
            logger.info(
                    "Slot-jump AF: approach-from-safe-Z licensed -- safe Z {} um, bound {} um, tissue gate {}",
                    currentSafeZ,
                    String.format("%.1f", bound),
                    record.requiresTissueGate());
            return new ApproachPlan(currentSafeZ, bound, record.requiresTissueGate(), null);
        } catch (Exception e) {
            logger.debug(
                    "Slot-jump AF: could not resolve an approach plan ({}); using the standard scan", e.getMessage());
            return ApproachPlan.disabled("could not read the focus-approach validation");
        }
    }

    /**
     * Why an approach from {@code safeZUm} toward {@code safeZUm + boundUm} does not fit a stage
     * now at {@code currentZUm}, or null when it does.
     *
     * <p>The validated geometry puts the sample on the {@code boundUm} side of safe Z, so the
     * stage, which sits near the last focus, must be on that side too. A current Z on the other
     * side means the Z frame or the mounting has changed since the validation (a stage re-zero,
     * another insert): retracting to safe Z would then move TOWARD the sample, and the scan would
     * search where the sample is not.
     *
     * @param safeZUm the retraction point
     * @param boundUm signed travel from safe Z toward the sample
     * @param currentZUm the stage Z now
     */
    static String approachSideProblem(double safeZUm, double boundUm, double currentZUm) {
        if (Double.isNaN(safeZUm) || Double.isNaN(boundUm) || Double.isNaN(currentZUm) || boundUm == 0) {
            return null;
        }
        double fromSafe = currentZUm - safeZUm;
        if (Math.abs(fromSafe) < 1.0) {
            return null; // at safe Z: nothing to retract past
        }
        if (Math.signum(fromSafe) != Math.signum(boundUm)) {
            return String.format(
                    "the stage is at Z %.1f, on the far side of safe Z %.1f from the validated approach toward"
                            + " %.1f; the Z frame or the mounting has changed since Focus Approach Validation."
                            + " Re-run Focus Approach Validation",
                    currentZUm, safeZUm, safeZUm + boundUm);
        }
        return null;
    }

    /**
     * Why the validated approach distance cannot be trusted on the carrier now mounted, or null
     * when every focus measured on it so far agrees with the record.
     *
     * <p>Each measured focus implies its own safe-Z-to-focus distance. One that differs from the
     * record's by more than the headroom means the record was measured on different glass, in a
     * different holder, or in a different Z frame -- and a bound built from it would either stop
     * short of this carrier's samples or run that far past them. Either way the standard scan,
     * which starts from the focus just measured, is the right tool.
     *
     * @param safeZUm            the retraction point
     * @param recordDistanceUm   the unsigned safe-Z-to-focus distance the validation measured
     * @param measuredFocusZUm   focus positions measured on this carrier in this run
     * @param headroomUm         the extra travel the bound allows beyond the record's distance
     */
    static String approachDistanceProblem(
            double safeZUm, double recordDistanceUm, List<Double> measuredFocusZUm, double headroomUm) {
        if (Double.isNaN(safeZUm) || Double.isNaN(recordDistanceUm) || measuredFocusZUm == null) {
            return null;
        }
        for (Double z : measuredFocusZUm) {
            if (z == null || Double.isNaN(z)) {
                continue;
            }
            double measuredDistance = Math.abs(z - safeZUm);
            if (Math.abs(measuredDistance - recordDistanceUm) > headroomUm) {
                return String.format(
                        "a focus measured on this carrier this run (Z %.1f, %.1f um from safe Z %.1f) is more than"
                                + " %.0f um from the validated approach distance of %.1f um; the validation was"
                                + " measured on different glass or in a different Z frame. Re-run Focus Approach"
                                + " Validation with this carrier mounted",
                        z, measuredDistance, safeZUm, headroomUm, recordDistanceUm);
            }
        }
        return null;
    }

    /**
     * Extra travel, in micrometres, allowed beyond the validated approach distance.
     *
     * <p>The validation measures ONE slide. What this covers is the spread across the others --
     * glass thickness, how each slide seats in its slot -- which is an ABSOLUTE distance and
     * does not scale with how deep this objective's focus sits. It was a 1.4x multiplier, whose
     * own comment cited a measured spread of 236 um but which only added 85 um on a 212 um
     * approach: the scan stopped short of the sample and could not have found it however good
     * the metric was.
     *
     * <p>Measured on one 4-slide carrier: focus at -212.7, -230, -320, -324 and
     * -392. That is 180 um of spread from the validated slide, so 250 um covers it with about
     * 70 um to spare. It is also the TRAVEL CAP, so it is not free -- the objective is driven
     * this much further toward the slide before the scan gives up, and the scan always
     * traverses the whole bound rather than stopping when it finds the sample. At 11.5 um/s a
     * 460 um bound is about 40 s per reference point. The stage's configured Z limit remains
     * the hard stop.
     */
    private static final double APPROACH_HEADROOM_UM = 250.0;

    private static void publishSkip(String what) {
        logger.warn("Slot-jump AF SKIPPED: {}", what);
        publish("Focus skipped -- " + what, true);
        if (statusSink == null) {
            Platform.runLater(() -> Dialogs.showWarningNotification(
                    "Autofocus skipped",
                    "Autofocus did not run before this alignment step (" + what
                            + "). The tile may be out of focus, which makes SIFT matching fail or misalign."));
        }
    }

    private static void publish(String message, boolean error) {
        StatusSink sink = statusSink;
        if (sink == null) {
            return;
        }
        if (Platform.isFxApplicationThread()) {
            sink.update(message, error);
        } else {
            Platform.runLater(() -> sink.update(message, error));
        }
    }

    /**
     * Publishes the "Moving to slot..." phase, if AF-on-jump is enabled. Called by the alignment
     * controller just before the (blocking) slot auto-move. Note: because the auto-move blocks the
     * FX thread, this text may not repaint until the move returns; the "Focusing..." / "Ready"
     * phases (published from the AF daemon thread) render normally.
     */
    public static void publishMoving() {
        if (PersistentPreferences.isMultiSlideAutofocusOnJump()) {
            publish("Moving to slot...", false);
        }
    }

    /**
     * A request to look for tissue before focusing, for the ONE case that needs it.
     *
     * <p>Measured over 8 slides: a slide's FIRST predicted landmark lands a
     * median 613 um from its target (worst 1507 um), which often puts the camera on blank
     * glass where a focus scan has nothing to find. The SECOND landmark, corrected by the
     * first's translation, lands within 26 um -- so the base transform's error is very nearly
     * a constant per-slide offset and only the first landmark needs this. That is why the
     * search is a parameter rather than something {@link #runAfterSlotMove()} always does:
     * every other caller is already on target, and searching there would spend a minute
     * confirming it.
     *
     * @param dirX stage-space X of a hint pointing at where tissue is believed to be
     * @param dirY stage-space Y of that hint; {@code NaN} in either means "no hint" and the
     *             server sweeps the compass instead of fanning around a bearing
     */
    public record TissueSearchHint(double dirX, double dirY) {}

    /**
     * A stage-space vector from {@code fromStageXY} toward the center of the tile grid.
     *
     * <p>The tile grid is where the tissue is -- tiles are only generated over annotations --
     * so its center is the best cheap answer to "which way should I look". This is the same
     * heuristic the command server's own first-tile search uses, computed here instead
     * because the caller is the only side that holds the tile geometry and the transform.
     *
     * @param tiles       tile detections carrying {@code TileNumber}
     * @param fromStageXY the predicted stage position the search will start from
     * @param estimate    the QuPath-full-res to stage transform used to predict it
     * <p><b>Why this needs no flip or polarity reasoning.</b> Both ends of the vector are put
     * through the SAME transform into the SAME stage frame -- the predicted position the
     * caller has already driven to, and the grid center -- so the subtraction is taken
     * entirely within that frame and any orientation error common to both cancels. The
     * server then adds the offsets to a position it read from the stage itself. Nothing here
     * asserts which way is right or up, which is what {@code ORIENTATION_STACK.md} asks of
     * new directional code.
     *
     * @return {@code {dx, dy}}, or {@code null} when there is no usable direction -- no tiles,
     *         or a start point already at the grid center, where no bearing is better than
     *         any other and the caller should let the server sweep the compass
     */
    public static double[] tissueDirectionHint(
            java.util.Collection<qupath.lib.objects.PathObject> tiles,
            double[] fromStageXY,
            java.awt.geom.AffineTransform estimate) {
        if (tiles == null || tiles.isEmpty() || fromStageXY == null || estimate == null) {
            return null;
        }
        double sumX = 0;
        double sumY = 0;
        int n = 0;
        for (qupath.lib.objects.PathObject tile : tiles) {
            var roi = tile.getROI();
            // An EMPTY roi is not a null one: its centroid reads (0, 0), which would drag the
            // grid center toward the image origin and send the search off in a direction
            // nothing measured.
            if (roi == null || roi.isEmpty()) {
                continue;
            }
            sumX += roi.getCentroidX();
            sumY += roi.getCentroidY();
            n++;
        }
        if (n == 0) {
            return null;
        }
        double[] centreStage = qupath.ext.qpsc.geometry.TransformationFunctions.transformQuPathFullResToStage(
                new double[] {sumX / n, sumY / n}, estimate);
        double dx = centreStage[0] - fromStageXY[0];
        double dy = centreStage[1] - fromStageXY[1];
        // Below a micrometre the two points are the same place as far as the stage is
        // concerned, and normalizing would amplify rounding noise into a confident bearing.
        if (Math.hypot(dx, dy) < 1.0) {
            return null;
        }
        return new double[] {dx, dy};
    }

    /**
     * A tissue search for a landmark predicted by the RAW base transform, or null when this
     * caller should not search.
     *
     * <p>Every measured point calls this, on whichever route the slide is being aligned by:
     * {@code MultiTileRefinement}'s points, {@code SingleTileRefinement}'s single point, or
     * {@code AffineTransformationController}'s landmarks.
     *
     * <p>It was once restricted to the FIRST point, on the reasoning that later points are
     * predicted by an already-corrected estimate and land within 26 um. That conflated two
     * different things: 26 um is about where a point LANDS, and this is about whether there is
     * tissue to focus on WHERE IT LANDED. A point can land exactly on its target tile and
     * still find a field that is mostly background -- routine on sparse samples like an FNA,
     * and observed there as a focus failure followed by SIFT matching against blur.
     *
     * <p>Running it everywhere is close to free when it is not needed: the search's first
     * offset is always (0, 0), so a field that already has tissue returns on attempt 1 having
     * cost a single frame. It only searches when the field is genuinely poor.
     *
     * <p>Restricted to automatic batches. In a manual run the operator is watching the live
     * view and can drive the stage themselves; a stage wandering several hundred micrometres
     * unbidden would be worse than the problem it solves.
     *
     * @param tiles           tile detections, for the direction hint
     * @param predictedStageXY the position the transform predicted, which the search starts from
     * @param estimate        the transform that predicted it
     */
    public static TissueSearchHint tissueSearchForFirstLandmark(
            java.util.Collection<qupath.lib.objects.PathObject> tiles,
            double[] predictedStageXY,
            java.awt.geom.AffineTransform estimate) {
        if (!qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.isArmed()
                || qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.isOverriddenThisSlide()) {
            return null;
        }
        double[] hint = tissueDirectionHint(tiles, predictedStageXY, estimate);
        if (hint == null) {
            // No usable bearing (no tiles, or already at the grid center). Still search --
            // the server sweeps the compass, which is the honest answer when nothing says
            // which way tissue lies.
            logger.info("Tissue search: no direction hint available; the server will sweep the compass");
            return new TissueSearchHint(Double.NaN, Double.NaN);
        }
        logger.info(
                "Tissue search: hint toward the tile-grid center ({}, {}) um",
                String.format("%.1f", hint[0]),
                String.format("%.1f", hint[1]));
        return new TissueSearchHint(hint[0], hint[1]);
    }

    /**
     * Looks for tissue before focusing, then focuses. See {@link TissueSearchHint} for why
     * only one caller passes a hint.
     *
     * <p>The search runs on the SAME background thread as autofocus, so it never blocks the
     * FX thread -- which matters because it can take several stage moves, and the multi-slide
     * panel's Abort All has to stay clickable throughout.
     *
     * @param search where to look; {@code null} skips the search entirely
     */
    public static synchronized CompletableFuture<Boolean> runAfterSlotMove(TissueSearchHint search) {
        pendingTissueSearch = search;
        return runAfterSlotMove();
    }

    /**
     * Set by {@link #runAfterSlotMove(TissueSearchHint)} for the duration of one call and
     * consumed by the AF thread it starts. Not a parameter on the private path because the
     * guard chain in {@link #runAfterSlotMove()} has a dozen early returns, each of which
     * would have to thread it through unchanged.
     */
    private static volatile TissueSearchHint pendingTissueSearch;

    /**
     * Focus Z already established on the slide currently being worked on, or null when none is.
     *
     * <p>This is what decides between the two very different scans available. Approach-from-safe-Z
     * retracts to the safe Z and traverses the whole travel bound -- currently ~460 um, about 40
     * seconds -- because it assumes focus could be anywhere. That assumption is true exactly ONCE
     * per slide: on arrival. Every reference point after the first is a few hundred micrometres
     * away IN XY on the same piece of glass, so its focus is microns from the one just measured,
     * and re-running the full traverse costs a minute and a half per slide to rediscover a number
     * already in hand.
     *
     * <p>Set by whichever focus succeeds on the slide: this scan, the Live Viewer's autofocus
     * button, the post-SIFT refocus, a sweep. Every focus source must set it: if the first point's scan fails and the
     * operator focuses by hand, the second point -- 12 um away in Z on the same slide -- would
     * otherwise run the full approach from the safe Z toward a 693 um bound, through the focus
     * plane and 450 um past it.
     *
     * <p>Cleared by {@link #beginSlide()}, because the next slide's focus genuinely is unknown
     * again -- the measured spread across one carrier was 180 um.
     */
    private static volatile Double focusZThisSlide;

    /**
     * Records a focus measured on the slide currently being worked on, by any route, so the next
     * slot-jump scan on it searches from there instead of retracting and traversing the whole
     * approach bound.
     *
     * @param focusZUm the focus Z the microscope settled on, in micrometers; NaN is ignored
     */
    public static void noteFocusOnThisSlide(double focusZUm) {
        if (Double.isNaN(focusZUm)) {
            return;
        }
        focusZThisSlide = focusZUm;
    }

    /**
     * Forget the focus established for the previous slide. Call as each slot's turn begins,
     * alongside the other per-slide resets.
     */
    public static void beginSlide() {
        if (focusZThisSlide != null) {
            logger.debug("Slot-jump AF: new slide; forgetting the previous slide's focus Z");
        }
        focusZThisSlide = null;
    }

    /**
     * Runs the tissue search, if one was requested. Best-effort: a failure leaves the stage
     * where the prediction put it and lets autofocus try anyway, because a focus scan on
     * glass is a worse outcome than a slow one but not a worse outcome than no scan at all.
     *
     * <p><b>The search borrows the stage; it does not get to keep it.</b> The caller has
     * driven to a predicted position, and the step AFTER autofocus -- SIFT -- matches the
     * camera against a WSI region extracted around the TILE, expanded by the SIFT search
     * margin (160 um by default). A camera parked hundreds of micrometres away has no
     * overlap with that region at all, so leaving the stage at the tissue would trade a
     * focus scan over glass for an alignment that cannot match: a worse failure, and a
     * self-inflicted one. What the search is actually for is a Z value, and Z carries back
     * -- the sample plane is flat to a couple of micrometres over the ring or two the search
     * covers, the same assumption per-tile AF seeding already makes. So the position is
     * captured here and the caller returns to it once focus has been found.
     *
     * @return the stage XY to return to after focusing, or null when the stage never moved
     */
    private static double[] runTissueSearch(
            MicroscopeController controller,
            String configPath,
            String modality,
            String objective,
            TissueSearchHint search) {
        if (search == null) {
            return null;
        }
        double[] beforeSearch;
        try {
            beforeSearch = controller.getStagePositionXY();
        } catch (Exception e) {
            // Without a position to come back to, moving the stage away would strand the
            // alignment step somewhere it cannot match from. Focus where we are instead.
            logger.warn(
                    "Slot-jump tissue search skipped: could not read the stage position to return to ({})",
                    e.getMessage());
            return null;
        }
        publish("Looking for tissue...", false);
        try {
            MicroscopeSocketClient.FindTissueResult result = controller
                    .getSocketClient()
                    .findTissue(configPath, modality, objective, search.dirX(), search.dirY(), Double.NaN, 0);
            switch (result.status()) {
                case FOUND -> {
                    logger.info(
                            "Slot-jump tissue search: tissue at ({}, {}) on attempt {} of {}; "
                                    + "focusing there, then returning to ({}, {})",
                            String.format("%.1f", result.x()),
                            String.format("%.1f", result.y()),
                            result.attempt(),
                            result.attempts(),
                            String.format("%.1f", beforeSearch[0]),
                            String.format("%.1f", beforeSearch[1]));
                    return beforeSearch;
                }
                case ABORTED -> {
                    // The operator canceled. Say nothing alarming and do not hand the slide
                    // back for "no tissue" -- they stopped it on purpose, and the AF path
                    // below reports the cancel itself.
                    logger.info("Slot-jump tissue search canceled by the operator");
                }
                case NOT_FOUND -> {
                    // The server has already put the stage back where it started, so the
                    // prediction is intact -- but a scan from here may be a scan over glass.
                    //
                    // Deliberately NOT a hand-back to the operator. This search is an
                    // OPTIMISATION on a step that already worked without it: autofocus still
                    // runs from the predicted position, exactly as it did before this existed,
                    // so a failed search is weak evidence that the slide is in trouble. On a
                    // small or sparse
                    // section the pattern can easily miss while everything downstream
                    // succeeds -- and stopping the batch there would make the feature that
                    // exists to keep an unattended run moving the thing that halts it. The
                    // steps that CAN tell (autofocus, and the SIFT confidence gate in
                    // SiftCapturePane / SingleTileRefinement) hand the slide back themselves
                    // if they actually fail.
                    logger.warn(
                            "Slot-jump tissue search found nothing in {} position(s); "
                                    + "focusing from the predicted position anyway",
                            result.attempts());
                    publish("No tissue found nearby -- focus may be unreliable", true);
                }
                default -> logger.warn("Slot-jump tissue search unavailable: {}", result.reason());
            }
        } catch (IOException | RuntimeException e) {
            // An older command server does not know FINDTISS. That must not stop the slide:
            // focusing from the predicted position is exactly what happened before this
            // existed, so fall through to it.
            logger.warn("Slot-jump tissue search failed ({}); focusing from the predicted position", e.getMessage());
        }
        // Every non-FOUND outcome leaves the stage where it started (the server returns it
        // itself on NOTFOUND and ABORTED), so there is nothing to undo.
        return null;
    }

    /**
     * Puts the stage back where the tissue search borrowed it from, keeping the Z that
     * focusing just found. Failure is logged, not thrown: the alignment step that follows
     * reports its own problem far more usefully than a stack trace here would.
     */
    private static void returnFromTissueSearch(MicroscopeController controller, double[] restoreXY) {
        if (restoreXY == null) {
            return;
        }
        try {
            logger.info(
                    "Slot-jump tissue search: returning to the predicted position ({}, {}) with the focus it found",
                    String.format("%.1f", restoreXY[0]),
                    String.format("%.1f", restoreXY[1]));
            controller.moveStageXY(restoreXY[0], restoreXY[1]);
        } catch (Exception e) {
            logger.error(
                    "Slot-jump tissue search: could not return to ({}, {}) -- alignment will be attempted from "
                            + "wherever the search stopped, which is very likely outside the SIFT search margin: {}",
                    String.format("%.1f", restoreXY[0]),
                    String.format("%.1f", restoreXY[1]),
                    e.getMessage());
        }
    }

    /**
     * Runs autofocus after the slot move has completed, if AF-on-jump is enabled and the guards
     * pass. Returns a future that completes when AF finishes (or immediately when skipped). The
     * future ALWAYS completes -- AF failure is surfaced on the status line but never blocks the
     * alignment step.
     *
     * @return a future that completes once AF settles or is skipped, with true when a focus was
     *         actually measured and false when the scan was skipped, failed or was canceled
     */
    public static synchronized CompletableFuture<Boolean> runAfterSlotMove() {
        // Consume the hint here, once, so every early return below leaves it cleared and a
        // skipped AF cannot leak a search into the next caller.
        final TissueSearchHint tissueSearch = pendingTissueSearch;
        pendingTissueSearch = null;
        if (!PersistentPreferences.isMultiSlideAutofocusOnJump()) {
            return CompletableFuture.completedFuture(false);
        }

        MicroscopeController controller = MicroscopeController.getInstance();
        if (controller == null || !controller.isConnected()) {
            publishSkip("microscope not connected");
            return CompletableFuture.completedFuture(false);
        }
        // Same guard as the Live Viewer Autofocus button: never AF during an acquisition.
        if (controller.isAcquisitionActive()) {
            publishSkip("an acquisition is in progress");
            return CompletableFuture.completedFuture(false);
        }

        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        if (configPath == null || configPath.isBlank()) {
            publishSkip("microscope config not set");
            return CompletableFuture.completedFuture(false);
        }
        MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
        String objective = MountedHardware.currentObjective(configManager);
        if (objective == null) {
            publishSkip("could not determine the current objective");
            return CompletableFuture.completedFuture(false);
        }
        String outputPath = TestAutofocusWorkflow.getDefaultOutputPath();

        String method = PersistentPreferences.getLiveViewerAutofocusMethod();
        // A slot jump can land far from the previous slide's focus, so a full focus SEARCH is
        // needed. When the configured method is STREAMING and a Live Viewer stream is open, run
        // the streaming scan, which needs the stream RUNNING, so it must NOT stop live viewing.
        // Otherwise run the stepped wide search, which needs no stream.
        boolean useStreaming = "STREAMING".equals(method) && LiveViewerWindow.isStreamingActive();

        // Resolve the active modality ONCE for both consumers below. It has to come from
        // GETCAP -- the modality the microscope reports it is actually in -- not from QuPath's
        // ModalityState combo: the two are different names for the same idea and need not
        // agree, and both the focus metric and the tissue/background thresholds are looked up
        // by this string on the server. A name the server cannot match silently drops to
        // per-objective defaults, which is a wrong answer that looks like a right one.
        // Best-effort: null lets the server pick.
        String resolvedModality = null;
        if (useStreaming || tissueSearch != null) {
            try {
                MicroscopeSocketClient.CapabilityResult cap =
                        controller.getSocketClient().getCapabilities(null);
                if (cap != null && cap.modality != null && cap.modality.name != null) {
                    resolvedModality = cap.modality.name;
                }
            } catch (Exception capEx) {
                logger.warn(
                        "Slot-jump AF: GETCAP failed ({}); falling back to the selected modality", capEx.getMessage());
            }
            if (resolvedModality == null || resolvedModality.isBlank()) {
                // GETCAP reports the ACTIVE ACQUISITION PROFILE, which is null until an
                // acquisition has activated one -- and during alignment none has. Observed on
                // PPM: "GETCAP: profile='(current)' (active='None') ... modality=None", after
                // which the focus scan ran as the 'unknown' modality with default thresholds
                // and the tissue search fell back to per-objective ones. The server resolves
                // its modality bindings from the CLIENT-SUPPLIED name anyway (acquisition does
                // the same), so QuPath's own selection is the right answer when the scope has
                // nothing better to say.
                // modalityProperty().get(), not getModality(): the validating accessor can CLAMP
                // and call setModality, whose listeners are UI combos and fire synchronously on
                // the calling thread -- and this runs on the AF daemon. The raw value is the
                // right one to send regardless: it is a protocol string the server matches
                // against its bindings, and a value the config does not know falls back to
                // defaults exactly as null would.
                resolvedModality = qupath.ext.qpsc.state.ModalityState.getInstance()
                        .modalityProperty()
                        .get();
                logger.info(
                        "Slot-jump AF: GETCAP reported no modality; using the selected modality '{}'",
                        resolvedModality);
            }
        }
        if (!useStreaming && !"SWEEP".equals(method)) {
            logger.info(
                    "Slot-jump AF: method is {} but no Live Viewer stream is open; using the stepped search", method);
        }

        // Seed Z from THIS slide's saved focus before scanning. Without it the scan starts
        // wherever the previous slide left the stage, and slide-to-slide focus variation is
        // large and normal: across 8 slides in one carrier the focus Z spread was
        // 236 um. One slot jump there had to hunt 195 um, exhausted all six 30 um attempts (every
        // one classifying edge_high, i.e. "the peak is above this window"), fell through to a
        // Brent bracket that never bracketed, and committed the top edge on 3 samples.
        //
        // The seed is only available once that slide has been aligned at least once -- a
        // first-time setup pass has nothing to seed from and still scans from where it lands.
        // Prefer a focus measured on THIS slide moments ago over the saved one, which may be
        // from another session at another temperature.
        Double seedZ = (focusZThisSlide != null) ? focusZThisSlide : resolveSavedFocusZ();
        if (seedZ != null) {
            try {
                double before = controller.getStagePositionZ();
                if (Math.abs(before - seedZ) > 1.0) {
                    logger.info("Slot-jump AF: seeding Z from this slide's saved focus: {} -> {} um", before, seedZ);
                    controller.moveStageZ(seedZ);
                }
            } catch (Exception e) {
                logger.warn(
                        "Slot-jump AF: could not seed Z from saved focus ({}); scanning from current Z",
                        e.getMessage());
            }
        }

        publish("Focusing...", false);
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        final boolean runStreaming = useStreaming;
        final String modalityForServer = resolvedModality;

        // Lock the Live Viewer's stage-movement controls while AF runs, and turn its
        // Autofocus button into a Cancel toggle -- the same affordance as a single-slide
        // scan. Cancel sends ABORTAF (aborts both the streaming and sweep paths); the
        // scan then returns ABORTED/cancelled and the completion below clears the lock.
        final MicroscopeSocketClient socketForCancel = controller.getSocketClient();
        Runnable cancelSearch = () -> {
            Thread abortThread = new Thread(
                    () -> {
                        try {
                            socketForCancel.abortStreamingFocus();
                        } catch (IOException e) {
                            logger.warn("Slot-jump AF cancel: ABORTAF failed: {}", e.getMessage());
                        }
                    },
                    "MultiSlide-SlotJumpAF-Cancel");
            abortThread.setDaemon(true);
            abortThread.start();
        };
        LiveViewerWindow.beginExternalAutofocus(cancelSearch);
        // The Live Viewer's button is not enough: with the Live Viewer closed there was no Cancel
        // anywhere, and single-tile refinement opens its dialog only after this returns.
        final AutofocusCancelWindow cancelWindow = AutofocusCancelWindow.show(
                tissueSearch != null
                        ? "Searching for tissue, then focusing at the new stage position."
                        : "Focusing at the new stage position.",
                cancelSearch);

        Thread afThread = new Thread(
                () -> {
                    String errorMsg = null;
                    boolean cancelled = false;
                    boolean focused = false;
                    // Tissue first, focus second: a scan started over blank glass finds
                    // coverslip contrast or nothing, and no amount of attempt budget fixes
                    // that. Off the FX thread by construction (we are on the AF daemon).
                    double[] returnToAfterFocus =
                            runTissueSearch(controller, configPath, modalityForServer, objective, tissueSearch);
                    if (returnToAfterFocus != null) {
                        // Restore the phase the status line was showing before the search
                        // borrowed it, so the sequence reads Moving -> Looking -> Focusing.
                        publish("Focusing...", false);
                    }
                    try {
                        if (runStreaming) {
                            // Streaming scan: MUST keep the live stream running (no
                            // withAllLiveViewingOff). Blocking; returns a typed result. Objective is
                            // null -- the server auto-detects it from the live pixel size, exactly as
                            // the Live Viewer streaming-focus button does.
                            // Approach ONLY when this slide's focus is genuinely unknown. Once a
                            // point on this slide has focused, the next one is a few hundred
                            // micrometres away in XY on the same glass -- its focus is microns
                            // from the number already measured, and a full retract-and-traverse
                            // spends 40 s rediscovering it. Three points per slide made that
                            // ~2 minutes of pure travel.
                            ApproachPlan plan = (focusZThisSlide == null)
                                    ? resolveApproachPlan(configPath, modalityForServer, objective)
                                    : ApproachPlan.disabled("focus already established on this slide");
                            // Say which focus is running. The approach is the quiet one: when its
                            // licence lapses -- most often because stage.safe_z_um was re-measured
                            // since the validation -- everything still works, just slower and with
                            // a wandering scan, and only a log line said so.
                            if (focusZThisSlide == null && !plan.enabled()) {
                                publish("Focusing (standard scan: " + plan.disabledReason() + ")", false);
                            }
                            if (focusZThisSlide != null) {
                                logger.info(
                                        "Slot-jump AF: focus already established on this slide at {} um; "
                                                + "using the standard scan from there instead of a "
                                                + "retract-and-traverse",
                                        String.format("%.1f", focusZThisSlide));
                            }
                            MicroscopeSocketClient.StreamingFocusResult result = controller
                                    .getSocketClient()
                                    .streamingFocus(
                                            configPath,
                                            null,
                                            modalityForServer,
                                            Double.NaN,
                                            false,
                                            focusZThisSlide != null
                                                    ? SAME_SLIDE_MAX_AF_ATTEMPTS
                                                    : SLOT_JUMP_MAX_AF_ATTEMPTS,
                                            plan.safeZUm(),
                                            plan.approachMaxUm(),
                                            plan.requireTissueGate());
                            if (result.status == MicroscopeSocketClient.StreamingFocusResult.Status.ABORTED) {
                                cancelled = true;
                            } else if (result.status != MicroscopeSocketClient.StreamingFocusResult.Status.SUCCESS) {
                                errorMsg = result.reason == null ? result.status.name() : result.reason;
                                logger.warn("Slot-jump streaming AF did not succeed: {} ({})", result.status, errorMsg);
                            } else {
                                logger.info(
                                        "Slot-jump streaming AF complete: z_shift={} um ({} -> {}), n={}, span={}",
                                        result.zShift,
                                        result.initialZ,
                                        result.finalZ,
                                        result.nSamples,
                                        result.zSpan);
                                warnIfImplausible(result);
                                // Remember it for the remaining points on THIS slide.
                                noteFocusOnThisSlide(result.finalZ);
                                // Feed the safe-Z clearance monitor: this is a real,
                                // measured sample plane for the insert currently loaded.
                                SafeZClearanceMonitor.recordFocus(result.finalZ);
                                focused = true;
                            }
                        } else {
                            // The wide search through the shared run + parse + AF-history core. It
                            // records the measured focus for this slide and for the clearance
                            // monitor. Finding no focus throws, so a Z that was only held is
                            // never reported as focused or kept as this slide's focus.
                            SweepAutofocusRunner.SweepResult result =
                                    SweepAutofocusRunner.run(controller, configPath, outputPath, objective, true);
                            cancelled = result.cancelled();
                            if (!cancelled) {
                                logger.info(
                                        "Slot-jump AF (stepped search) complete: z_shift={} um ({} -> {})",
                                        result.zShift(),
                                        result.initialZ(),
                                        result.finalZ());
                                focused = result.finalZ() != null;
                            }
                        }
                    } catch (IOException ex) {
                        errorMsg = ex.getMessage();
                        logger.error("Slot-jump AF failed: {}", errorMsg, ex);
                    } catch (RuntimeException ex) {
                        errorMsg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                        logger.error("Slot-jump AF failed: {}", errorMsg, ex);
                    }
                    // Hand the stage back before anything else looks at it -- including on a
                    // failed or canceled scan, where the caller's predicted position is the
                    // only sane place to leave it.
                    returnFromTissueSearch(controller, returnToAfterFocus);
                    // Release the Live Viewer stage-movement lock and restore the Autofocus
                    // button (whether AF succeeded, failed, or was canceled).
                    LiveViewerWindow.endExternalAutofocus();
                    cancelWindow.close();
                    if (errorMsg != null || cancelled) {
                        publish("Focus failed -- align manually", true);
                    } else {
                        publish("Ready", false);
                    }
                    done.complete(focused && errorMsg == null && !cancelled);
                },
                "MultiSlide-SlotJumpAF");
        afThread.setDaemon(true);
        afThread.start();
        return done;
    }
}
