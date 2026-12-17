package qupath.ext.qpsc.controller.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.controller.workflow.AlignmentVerification.Status;
import qupath.ext.qpsc.controller.workflow.AlignmentVerification.Verdict;

/**
 * What a SIFT measurement is allowed to conclude.
 *
 * <p>The three-way outcome is the substance here. A failure to match and a measured
 * disagreement are different facts with different recoveries, and collapsing them would
 * either miss the case this exists for -- a slide displaced far enough to land on its label,
 * where there is nothing to match -- or stop good runs on a defocused field.
 */
class AlignmentVerificationTest {

    @AfterEach
    void tearDown() {
        AlignmentVerificationGate.clear();
    }

    /** PPM at 20x: 357.5 x 267.4 um, so one field diagonal. Read from config at runtime. */
    private static final double PPM_20X_TOLERANCE = AlignmentVerification.toleranceUm(357.4848, 267.4208);

    /** A server match: offset X, offset Y, inliers, confidence. */
    private static double[] match(double dx, double dy, int inliers, double confidence) {
        return new double[] {dx, dy, inliers, confidence};
    }

    // ----------------------------------------------------------------------
    // judge
    // ----------------------------------------------------------------------

    @Test
    void aCloseConfidentMatchConfirmsTheAlignment() {
        // The refined residuals actually measured on 2026-10-02: 20-40 um on every slide.
        assertThat(AlignmentVerification.judge(match(20.8, 8.0, 269, 0.996), PPM_20X_TOLERANCE))
                .isEqualTo(Status.CONFIRMED);
        assertThat(AlignmentVerification.judge(match(36.3, -3.9, 1019, 0.999), PPM_20X_TOLERANCE))
                .isEqualTo(Status.CONFIRMED);
    }

    @Test
    void aWeakButConfidentMatchStillCounts() {
        // 91 inliers at 0.958 was the weakest real match in that run, and it was correct.
        assertThat(AlignmentVerification.judge(match(-49.5, -60.6, 91, 0.958), PPM_20X_TOLERANCE))
                .isEqualTo(Status.CONFIRMED);
    }

    @Test
    void aDistantConfidentMatchIsMisalignment() {
        // Matched, so the number is believed: the slide is 3 mm from where it should be.
        assertThat(AlignmentVerification.judge(match(3000, 0, 800, 0.999), PPM_20X_TOLERANCE))
                .isEqualTo(Status.MISALIGNED);
    }

    @Test
    void offsetIsMeasuredAsDistanceNotPerAxis() {
        // 400 um on each axis is 566 um of real disagreement; a per-axis test passes both.
        assertThat(AlignmentVerification.judge(match(400, 400, 800, 0.999), 500))
                .isEqualTo(Status.MISALIGNED);
        assertThat(AlignmentVerification.judge(match(400, 0, 800, 0.999), 500)).isEqualTo(Status.CONFIRMED);
    }

    @Test
    void noMatchAtAllIsInconclusiveNotMisaligned() {
        // This is the slide-4 case: nothing recognisable under the objective. It must not be
        // reported as a measurement, because no distance was measured.
        assertThat(AlignmentVerification.judge(null, PPM_20X_TOLERANCE)).isEqualTo(Status.INCONCLUSIVE);
    }

    @Test
    void aLowConfidenceMatchIsInconclusiveEitherWay() {
        // Believing it would stop a run on a number we do not trust; dismissing it would
        // clear an alignment on the same number. Neither is honest.
        assertThat(AlignmentVerification.judge(match(5, 5, 12, 0.4), PPM_20X_TOLERANCE))
                .isEqualTo(Status.INCONCLUSIVE);
        assertThat(AlignmentVerification.judge(match(9000, 0, 12, 0.4), PPM_20X_TOLERANCE))
                .isEqualTo(Status.INCONCLUSIVE);
    }

    @Test
    void malformedOrNonFiniteMeasurementsAreInconclusive() {
        assertThat(AlignmentVerification.judge(new double[] {1, 2}, 500)).isEqualTo(Status.INCONCLUSIVE);
        assertThat(AlignmentVerification.judge(match(Double.NaN, 0, 800, 0.999), 500))
                .isEqualTo(Status.INCONCLUSIVE);
    }

    // ----------------------------------------------------------------------
    // what stops a run
    // ----------------------------------------------------------------------

    @Test
    void bothFailureKindsStopTheRunAndSuccessDoesNot() {
        assertThat(Verdict.of(Status.CONFIRMED, 20, 800, 0.99, 1, "").shouldStop())
                .isFalse();
        assertThat(Verdict.of(Status.SKIPPED, Double.NaN, 0, 0, 0, "").shouldStop())
                .isFalse();
        assertThat(Verdict.of(Status.MISALIGNED, 3000, 800, 0.99, 1, "").shouldStop())
                .isTrue();
        // Unconfirmed stops too. Not stopping here would miss the only case that produced
        // thirty hours of slide label, since a slide that far off cannot be matched.
        assertThat(Verdict.of(Status.INCONCLUSIVE, Double.NaN, 0, 0, 3, "").shouldStop())
                .isTrue();
        // A check that never reached the microscope proves nothing either way, so it stops too.
        assertThat(Verdict.of(Status.NOT_MEASURED, Double.NaN, 0, 0, 3, "").shouldStop())
                .isTrue();
    }

    @Test
    void laterPointsStartFromTheFocusAnEarlierPointFound() {
        // 2026-11-16, MetroHealth_189: stored 72.6, first point focused at 27.6.
        assertThat(AlignmentVerification.startZForPoint(72.6, null)).isEqualTo(72.6);
        assertThat(AlignmentVerification.startZForPoint(72.6, 27.6)).isEqualTo(27.6);
        assertThat(AlignmentVerification.startZForPoint(null, 27.6)).isEqualTo(27.6);
        assertThat(AlignmentVerification.startZForPoint(null, null)).isNull();
        assertThat(AlignmentVerification.startZForPoint(Double.NaN, Double.NaN)).isNull();
    }

    // ----------------------------------------------------------------------
    // the gate
    // ----------------------------------------------------------------------

    @Test
    void theGateStartsOpenAndRemembersTheFirstFailure() {
        assertThat(AlignmentVerificationGate.isBlocked()).isFalse();

        Verdict first = Verdict.of(Status.MISALIGNED, 3000, 800, 0.99, 1, "first failure");
        AlignmentVerificationGate.record("PDAC_2", first);
        assertThat(AlignmentVerificationGate.isBlocked()).isTrue();
        assertThat(AlignmentVerificationGate.reason()).contains("PDAC_2").contains("first failure");
        assertThat(AlignmentVerificationGate.lastVerdict()).isSameAs(first);

        // A later slide must not overwrite the first explanation: the operator needs to know
        // which slide stopped the batch, not which one failed last.
        AlignmentVerificationGate.record("PDAC_3", Verdict.of(Status.INCONCLUSIVE, Double.NaN, 0, 0, 3, "second"));
        assertThat(AlignmentVerificationGate.reason()).contains("PDAC_2");
        assertThat(AlignmentVerificationGate.lastVerdict()).isSameAs(first);
    }

    @Test
    void onlyAnExplicitClearReopensTheGate() {
        AlignmentVerificationGate.record("PDAC_4", Verdict.of(Status.INCONCLUSIVE, Double.NaN, 0, 0, 3, "x"));
        assertThat(AlignmentVerificationGate.isBlocked()).isTrue();
        AlignmentVerificationGate.clear();
        assertThat(AlignmentVerificationGate.isBlocked()).isFalse();
        assertThat(AlignmentVerificationGate.lastVerdict()).isNull();
    }

    @Test
    void aNullVerdictStillBlocksWithSomethingReadable() {
        AlignmentVerificationGate.record("PDAC_5", null);
        assertThat(AlignmentVerificationGate.isBlocked()).isTrue();
        assertThat(AlignmentVerificationGate.reason()).contains("PDAC_5");
    }

    // ----------------------------------------------------------------------
    // candidate points
    // ----------------------------------------------------------------------

    @Test
    void severalPointsAreTriedBeforeConcludingNothingMatches() {
        // One point with no features is indistinguishable from a displaced slide, so a
        // single attempt would turn an empty corner into a halted batch.
        var roi = qupath.lib.roi.ROIs.createRectangleROI(1000, 2000, 600, 400, null);
        var points = AlignmentVerification.candidatePoints(roi);
        assertThat(points).hasSizeGreaterThanOrEqualTo(3);
        // First the centroid, where the operator drew the region.
        assertThat(points.get(0)[0]).isEqualTo(roi.getCentroidX());
        assertThat(points.get(0)[1]).isEqualTo(roi.getCentroidY());
        // The rest are distinct and inside the region.
        for (double[] p : points) {
            assertThat(p[0]).isBetween(1000.0, 1600.0);
            assertThat(p[1]).isBetween(2000.0, 2400.0);
        }
        assertThat(points.get(1)).isNotEqualTo(points.get(2));
    }

    // ----------------------------------------------------------------------
    // wiring
    // ----------------------------------------------------------------------

    @Test
    void theCheckRunsOnlyForUnattendedAcquisitionAndHonoursTheMode() throws Exception {
        String src = Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/ExistingImageWorkflowV2.java"));
        // An interactive single-slide run with a saved alignment must not suddenly spend a
        // minute matching; the risk being covered is the unattended batch.
        assertThat(src).contains("if (mode == Mode.ACQUIRE_ONLY) {");
        assertThat(src).contains("verifyAlignmentBeforeUnattendedAcquire(state)");
        assertThat(src).contains("QPPreferenceDialog.getAlignmentCheckMode()");
        // warn must acquire anyway, so the numbers can be learned before it stops a run.
        assertThat(src).contains("\"warn\".equalsIgnoreCase(checkMode)");
    }

    @Test
    void aFailedCheckHaltsTheWholePassNotJustTheSlide() throws Exception {
        String src = Files.readString(
                Path.of("src/main/java/qupath/ext/qpsc/controller/MultiSlideExistingImageWorkflow.java"));
        int driver = src.indexOf("private static void driveSequential(");
        assertThat(driver).isGreaterThan(0);
        String body = src.substring(driver);
        int check = body.indexOf("AlignmentVerificationGate.reason()");
        assertThat(check).isGreaterThan(0);
        String after = body.substring(check, check + 500);
        assertThat(after).contains("onDone.run();").contains("return;");
        // Both passes clear it when the operator deliberately starts again.
        assertThat(src.split("AlignmentVerificationGate\\.clear\\(\\);", -1).length - 1)
                .isEqualTo(2);
    }

    // ----------------------------------------------------------------------
    // the Z the check measures becomes the acquisition's baseline
    // ----------------------------------------------------------------------

    @Test
    void aVerdictCarriesTheFocusItMeasured() {
        // Needed on EVERY outcome, not just failures: a confirmed slide that was refocused
        // must still hand the fresh Z to the tile loop.
        Verdict confirmed = new Verdict(Status.CONFIRMED, 25, 900, 0.998, 1, "ok", -405.6);
        assertThat(confirmed.focusedZUm()).isEqualTo(-405.6);
        assertThat(Verdict.of(Status.CONFIRMED, 25, 900, 0.998, 1, "ok").focusedZUm())
                .as("no refocus happened, so there is nothing to adopt")
                .isNull();
    }

    @Test
    void theAcquisitionAdoptsTheMeasuredZRatherThanTheStoredOne() throws Exception {
        String src = Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/ExistingImageWorkflowV2.java"));
        // state.seedZ seeds the first tile's autofocus. After refocusing at a point inside
        // this region, the setup-pass value is the stale one.
        int verify = src.indexOf("AlignmentVerification.verify(");
        assertThat(verify).isGreaterThan(0);
        String after = src.substring(verify, verify + 2400);
        assertThat(after).contains("verdict.focusedZUm()");
        assertThat(after).contains("state.seedZ = verdict.focusedZUm();");
        // Adopted before the stop decision, so a confirmed slide benefits too.
        assertThat(after.indexOf("state.seedZ = verdict.focusedZUm();"))
                .isLessThan(after.indexOf("verdict.shouldStop()"));
    }

    @Test
    void focusEscalatesOnlyWhereTheApproachIsLicensed() throws Exception {
        String src =
                Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/SlotJumpAutofocus.java"));
        int m = src.indexOf("private static Double focusForAlignmentCheck(");
        assertThat(m).isGreaterThan(0);
        String body = src.substring(m, m + 4000);
        // Narrow first.
        int narrow = body.indexOf("streamingFocus(configPath, null, modality, Double.NaN)");
        assertThat(narrow).isPositive();
        assertThat(narrow).isLessThan(body.indexOf("resolveApproachPlan("));
        // And the approach only when measured for this combination: it drives the objective
        // the whole way toward the sample, which is why it is licensed rather than assumed.
        assertThat(body).contains("if (!plan.enabled())");
        assertThat(body.indexOf("if (!plan.enabled())")).isLessThan(body.indexOf("plan.safeZUm()"));
    }

    // ----------------------------------------------------------------------
    // nothing about the tolerance or the focus range is invented in Java
    // ----------------------------------------------------------------------

    @Test
    void theToleranceIsOneCameraFieldDiagonal() {
        // Physical criterion, not a tuned number: beyond one diagonal the field the
        // acquisition would image does not overlap the one the alignment intended.
        assertThat(AlignmentVerification.toleranceUm(357.4848, 267.4208)).isCloseTo(446.4, within(0.5));
        // And it scales with the objective, which a constant could not.
        assertThat(AlignmentVerification.toleranceUm(714.97, 534.84))
                .as("10x sees twice the field, so tolerates twice the offset")
                .isCloseTo(892.8, within(1.0));
    }

    @Test
    void noSearchRangeOrToleranceConstantIsHardcoded() throws Exception {
        // The autofocus YAML already declares sweep_range_um, and the config already declares
        // the FOV. A number here would be a second, invisible answer to the same question.
        String src = Files.readString(
                Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/AlignmentVerification.java"));
        assertThat(src).doesNotContain("REFOCUS_RANGE_UM").doesNotContain("MAX_OFFSET_UM");
        assertThat(src).contains("Math.hypot(fovXUm, fovYUm)");

        String slotJump =
                Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/SlotJumpAutofocus.java"));
        int m = slotJump.indexOf("private static Double focusForAlignmentCheck(");
        assertThat(m).isGreaterThan(0);
        String body = slotJump.substring(m, m + 3200);
        // No override, so the server reads sweep_range_um from autofocus_<scope>.yml.
        assertThat(body).contains("streamingFocus(configPath, null, modality, Double.NaN)");
    }

    // ----------------------------------------------------------------------
    // the unattended check sets up the camera, off the FX thread
    // ----------------------------------------------------------------------

    /**
     * The unattended check (ACQUIRE_ONLY, no refinement) snapped SIFT with whatever camera state
     * the last step left, and failed every point on MetroHealth_FNA_PDAC_4 (2026-10-13). It must
     * apply the modality's alignment state first, and it must run off the FX thread: the Live
     * Viewer start it needs is queued on that thread, and the 2026-10-12 log shows the check
     * holding it for 30 s per slide.
     */
    @Test
    void theUnattendedCheckSetsUpTheCameraBeforeMatchingAndRunsOffTheFxThread() throws Exception {
        String src = Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/ExistingImageWorkflowV2.java"));
        int check = src.indexOf("private CancellationException verifyAlignmentBeforeUnattendedAcquire(");
        assertThat(check).isPositive();
        String body = src.substring(check, src.indexOf("private double[] resolveFovUm(", check));
        int prep = body.indexOf("AlignmentLivePrep.prepare(");
        int verify = body.indexOf("AlignmentVerification.verify(");
        assertThat(prep).as("the camera is set up in the check").isPositive();
        assertThat(prep).as("before the first snap").isLessThan(verify);
        assertThat(body).contains("AlignmentVerificationGate.record(");

        int none = src.indexOf("case NONE:");
        String noneBranch = src.substring(none, src.indexOf("case SINGLE_TILE:", none));
        assertThat(noneBranch).contains("checkAlignmentOffFxThread(state)");
        assertThat(noneBranch).doesNotContain("verifyAlignmentBeforeUnattendedAcquire(state)");

        int offFx = src.indexOf("private CompletableFuture<WorkflowState> checkAlignmentOffFxThread(");
        String worker = src.substring(offFx, src.indexOf("private double[] resolveFovUm(", offFx));
        assertThat(worker)
                .contains("new Thread(", "verifyAlignmentBeforeUnattendedAcquire(state)", "Platform.runLater(");
    }

    // ----------------------------------------------------------------------
    // a cancel stops the check (2026-12-16: Abort All was followed by two more minutes of focus)
    // ----------------------------------------------------------------------

    /**
     * Abort All sent ABORTAF and the server stopped the scan, but the check read "ABORTED" as a
     * failed narrow search, ran the retract-and-approach scan, and went on through all three
     * points (focus and SIFT) for 2.5 minutes. The focus showed only "Autofocusing...".
     */
    @Test
    void aCanceledFocusDoesNotEscalateAndHasACancel() throws Exception {
        String src =
                Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/SlotJumpAutofocus.java"));
        int wrapper = src.indexOf("static Double focusForAlignmentCheck(String configPath");
        String head = src.substring(wrapper, src.indexOf("private static Double focusForAlignmentCheck(", wrapper));
        // Both Cancels and their release come from the shared handle, closed by try-with-resources.
        assertThat(head).contains("try (WorkflowAutofocusCancel cancel", "WorkflowAutofocusCancel.open(");
        String handle = Files.readString(
                Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/WorkflowAutofocusCancel.java"));
        assertThat(handle)
                .contains(
                        "LiveViewerWindow.beginExternalAutofocus(",
                        "AutofocusCancelWindow.show(",
                        "LiveViewerWindow.endExternalAutofocus()");

        int inner = src.indexOf("private static Double focusForAlignmentCheck(");
        String body = src.substring(
                inner,
                src.indexOf("static ApproachPlan", inner) > 0
                        ? src.indexOf("static ApproachPlan", inner)
                        : inner + 4000);
        int aborted = body.indexOf("Status.ABORTED");
        assertThat(aborted).as("an aborted narrow search is recognized").isPositive();
        assertThat(aborted).as("before the approach is considered").isLessThan(body.indexOf("resolveApproachPlan("));
    }

    @Test
    void abortAllStopsTheCheckBetweenPointsAndEndsTheRun() throws Exception {
        String av = Files.readString(
                Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/AlignmentVerification.java"));
        int loop = av.indexOf("for (double[] centre : points)");
        String loopBody = av.substring(loop, av.indexOf("SiftAutoAlignHelper.measureOffsetWithoutMoving", loop));
        assertThat(loopBody.indexOf("cancelled.getAsBoolean()"))
                .as("checked before each point")
                .isLessThan(loopBody.indexOf("mc.moveStageXY("));
        assertThat(loopBody.lastIndexOf("cancelled.getAsBoolean()"))
                .as("and again after each focus")
                .isGreaterThan(loopBody.indexOf("refocusBeforeMatching("));

        String wf = Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/ExistingImageWorkflowV2.java"));
        int verify = wf.indexOf("AlignmentVerification.verify(");
        String after = wf.substring(verify, verify + 1400);
        assertThat(after).contains("state.cancellationToken.isCancelled()");
        int canceled = after.indexOf("Status.CANCELED");
        assertThat(canceled).isPositive();
        assertThat(canceled).as("before any focus is adopted or saved").isLessThan(after.indexOf("state.seedZ ="));
    }

    /**
     * 2026-12-16: at alignment points over empty glass the narrow search found nothing around the
     * slide's known focus (about 141-150 um), and the check then ran the retract-and-approach
     * scan from safe Z 200 um toward the -200 um limit over blank glass, about a minute a point.
     */
    @Test
    void aKnownFocusMeansAnEmptyPointIsSkippedNotApproached() throws Exception {
        assertThat(SlotJumpAutofocus.approachAfterNarrowFailure(150.4)).isFalse();
        assertThat(SlotJumpAutofocus.approachAfterNarrowFailure(null)).isTrue();
        assertThat(SlotJumpAutofocus.approachAfterNarrowFailure(Double.NaN)).isTrue();

        String src =
                Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/SlotJumpAutofocus.java"));
        int inner = src.indexOf("private static Double focusForAlignmentCheck(");
        String body = src.substring(inner, inner + 4000);
        assertThat(body.indexOf("approachAfterNarrowFailure(knownFocusZUm)"))
                .isPositive()
                .isLessThan(body.indexOf("resolveApproachPlan("));

        String av = Files.readString(
                Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/AlignmentVerification.java"));
        assertThat(av).contains("refocusBeforeMatching(modalityForServer, objectiveId, startZ)");
    }

    /**
     * 2026-12-16: a false peak at an empty alignment point (SIFT found no match) became the next
     * point's start Z and the slide's saved focus seed, and each later check started lower:
     * 150.7, then about 90, then 63 um, with the tissue at 150.
     */
    @Test
    void onlyAFocusWhereTheSlideMatchedIsKept() throws Exception {
        assertThat(AlignmentVerification.focusToKeep(AlignmentVerification.Status.INCONCLUSIVE, 63.1, 150.7))
                .isEqualTo(150.7);
        assertThat(AlignmentVerification.focusToKeep(AlignmentVerification.Status.INCONCLUSIVE, 63.1, null))
                .isNull();
        assertThat(AlignmentVerification.focusToKeep(AlignmentVerification.Status.CONFIRMED, 150.6, 140.8))
                .isEqualTo(150.6);
        assertThat(AlignmentVerification.focusToKeep(AlignmentVerification.Status.MISALIGNED, 150.6, null))
                .isEqualTo(150.6);

        String av = Files.readString(
                Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/AlignmentVerification.java"));
        int loop = av.indexOf("for (double[] centre : points)");
        String loopBody = av.substring(loop, av.indexOf("if (measured == 0 && lastError != null)", loop));
        assertThat(loopBody).doesNotContain("focusedZUm = focused;");
        assertThat(loopBody.indexOf("focusedZUm = focusToKeep(status, focused, focusedZUm)"))
                .as("kept only after the match is judged")
                .isGreaterThan(loopBody.indexOf("Status status = judge("));
    }
}
