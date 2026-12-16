package qupath.ext.qpsc.controller.workflow;

import java.awt.geom.AffineTransform;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.geometry.TransformationFunctions;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.alignment.SiftAutoAlignHelper;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.roi.ROIs;
import qupath.lib.roi.interfaces.ROI;

/**
 * Confirms, against the sample itself, that a stored alignment still describes where the
 * sample is -- before spending hours acquiring on it.
 *
 * <h2>Why nothing cheaper will do</h2>
 * The Prior XY stage is open loop. It reports the step count it was given, so a commanded
 * position and the position it reports back agree whether or not the stage actually
 * traveled that far, and a slip during a move leaves no discontinuity for a position
 * monitor to find. A four-slide run can show a provably clean counter (hundreds of
 * thousands of position reads with no unexplained change, no device re-initialization and
 * no serial fault) while three of the four slides come out offset in Y, the last badly
 * enough to image the slide label.
 *
 * <p>So the only instrument that can see this is an EXTERNAL reference. Matching the live
 * camera against the macro image is the one we have: it asks "is the sample where the
 * coordinates say", which is the actual question, rather than "did the controller do as it
 * was told", which it always did.
 *
 * <h2>Three outcomes, not two</h2>
 * A failure to match is not the same as a measured disagreement, and conflating them would
 * either miss the case that matters or stop good runs:
 * <ul>
 *   <li>{@link Status#CONFIRMED} -- matched, offset within tolerance. Proceed.</li>
 *   <li>{@link Status#MISALIGNED} -- matched, offset too large. This is a measurement, so
 *       it is trusted: the number says how far off the slide is.</li>
 *   <li>{@link Status#INCONCLUSIVE} -- could not match at all. This is the gross case --
 *       a slide metres off in frame terms lands on the label or on glass, where there is
 *       nothing to match -- but it is ALSO what defocus or a blank field looks like. So
 *       several points are tried before concluding it, and the caller is told which
 *       outcome it got so the operator can be told the difference.</li>
 *   <li>{@link Status#NOT_MEASURED} -- the check never got as far as matching, because the
 *       microscope did not answer or the camera could not be set up. It says nothing about
 *       the slide, so the operator is told to restore the microscope, not to set the slides
 *       up again.</li>
 * </ul>
 *
 * @since 0.9.3
 */
public final class AlignmentVerification {

    private static final Logger logger = LoggerFactory.getLogger(AlignmentVerification.class);

    /**
     * How far the camera may sit from the matched point before the alignment is called wrong.
     *
     * <p>Derived from the camera field rather than chosen: one field DIAGONAL, computed from
     * the FOV the config already supplies for the modality, objective and detector in use. The
     * criterion is then physical instead of numeric -- beyond one diagonal, the field the
     * acquisition would image does not overlap the field the alignment intended at all, so the
     * tissue is simply not there. It also scales with the objective for free, where a constant
     * tuned at 20x would be wrong at 10x and wrong again at 40x.
     *
     * <p>Comfortably clear of both things it must separate: refined alignments
     * typically sit 20-40 um out, and the failure being caught was millimetres. At 20x on
     * PPM (357.5 x 267.4 um) this works out near 446 um.
     *
     * @param fovWidthUm  camera field width (um), from the microscope config
     * @param fovHeightUm camera field height (um), from the microscope config
     * @return the tolerance in um
     */
    public static double toleranceUm(double fovXUm, double fovYUm) {
        return Math.hypot(fovXUm, fovYUm);
    }

    /**
     * Minimum match confidence to treat the offset as a measurement rather than a guess.
     *
     * <p>Every confident match on that run was at least 0.958 (the weakest, 91 inliers);
     * most were 0.996 or better. Below this the number is not worth acting on, so the
     * result is inconclusive rather than misaligned.
     */
    public static final double MIN_CONFIDENCE = 0.9;

    /** How many points to try before concluding nothing can be matched. */
    private static final int MAX_ATTEMPTS = 3;

    public enum Status {
        /** Matched, and the alignment is good. */
        CONFIRMED,
        /** Matched, and the sample is not where the alignment says. */
        MISALIGNED,
        /** Nothing could be matched, so the alignment is unconfirmed either way. */
        INCONCLUSIVE,
        /**
         * The check could not run at any point (the microscope did not answer, or the camera
         * could not be set up), so nothing was compared against the macro image.
         */
        NOT_MEASURED,
        /** Not attempted (disabled, or nothing to check against). */
        SKIPPED,
        /** Stopped part way because the run was canceled (Abort All). */
        CANCELED
    }

    /**
     * The outcome of one verification.
     *
     * @param status     what was concluded
     * @param offsetUm   matched offset magnitude (um), NaN when nothing matched
     * @param inliers    inlier count of the match used, 0 when nothing matched
     * @param confidence confidence of the match used, 0 when nothing matched
     * @param attempts   how many points were tried
     * @param message    operator-facing sentence, suitable for a dialog
     * @param focusedZUm the Z the last successful refocus found, or null when none did
     * @param confirmedFocus where focus was found at the point that confirmed the
     *     alignment, or null: a stage position whose camera image both focused and matched
     *     the macro image, which makes it a measured point of the slide's focus surface
     */
    public record Verdict(
            Status status,
            double offsetUm,
            int inliers,
            double confidence,
            int attempts,
            String message,
            Double focusedZUm,
            FocusPoint confirmedFocus) {

        /** A verdict with no confirmed focus point. */
        public Verdict(
                Status status,
                double offsetUm,
                int inliers,
                double confidence,
                int attempts,
                String message,
                Double focusedZUm) {
            this(status, offsetUm, inliers, confidence, attempts, message, focusedZUm, null);
        }

        /** Convenience for the cases that never focused. */
        static Verdict of(Status status, double offsetUm, int inliers, double confidence, int attempts, String msg) {
            return new Verdict(status, offsetUm, inliers, confidence, attempts, msg, null);
        }

        /** True when the run should not continue on this alignment. */
        public boolean shouldStop() {
            return status == Status.MISALIGNED || status == Status.INCONCLUSIVE || status == Status.NOT_MEASURED;
        }
    }

    /**
     * A focus measured at a stage position, in um.
     *
     * @param stageXUm stage X
     * @param stageYUm stage Y
     * @param zUm focus Z
     */
    public record FocusPoint(double stageXUm, double stageYUm, double zUm) {

        /** As {stageX, stageY, focusZ}, the form the slide focus surface is fitted from. */
        public double[] toArray() {
            return new double[] {stageXUm, stageYUm, zUm};
        }
    }

    private AlignmentVerification() {}

    /**
     * The Z a check point starts its refocus from: the focus measured at an earlier point of
     * this check when there is one, otherwise the slide's stored focus. The stored value can be
     * hours old; on 2026-11-16 it was 45 um from the focus the first point found, and the next
     * two points, sent back to it, refocused on nothing and could not match.
     *
     * @param storedZUm  the slide's focus Z from setup, or null
     * @param measuredZUm the focus found at an earlier point of this check, or null
     * @return the Z to move to, or null to leave Z where it is
     */
    static Double startZForPoint(Double storedZUm, Double measuredZUm) {
        if (measuredZUm != null && Double.isFinite(measuredZUm)) {
            return measuredZUm;
        }
        if (storedZUm != null && Double.isFinite(storedZUm)) {
            return storedZUm;
        }
        return null;
    }

    /**
     * Decides what one SIFT measurement means. Pure, so it can be tested without hardware.
     *
     * @param measurement {@code [offsetX, offsetY, inliers, confidence]} from
     *     {@link SiftAutoAlignHelper#measureOffsetWithoutMoving}, or null when the server
     *     could not match
     * @param maxOffsetUm tolerance for a matched offset
     * @return CONFIRMED, MISALIGNED, or INCONCLUSIVE; never SKIPPED
     */
    public static Status judge(double[] measurement, double maxOffsetUm) {
        if (measurement == null || measurement.length < 4) {
            return Status.INCONCLUSIVE;
        }
        double dx = measurement[0];
        double dy = measurement[1];
        double confidence = measurement[3];
        if (!Double.isFinite(dx) || !Double.isFinite(dy)) {
            return Status.INCONCLUSIVE;
        }
        // A low-confidence match is not a measurement. Calling it MISALIGNED would stop a
        // run on a number we do not believe; calling it CONFIRMED would clear an alignment
        // on the same number. Neither is honest, so it counts as nothing matched.
        if (confidence < MIN_CONFIDENCE) {
            return Status.INCONCLUSIVE;
        }
        double offset = Math.hypot(dx, dy);
        return offset <= maxOffsetUm ? Status.CONFIRMED : Status.MISALIGNED;
    }

    /**
     * Verifies one slide's alignment by matching the camera against the macro image.
     *
     * <p>Moves the stage to each candidate point in turn and measures there. Stops at the
     * first confident answer, good or bad. Never throws: a verification that cannot be made
     * returns {@link Status#INCONCLUSIVE} with the reason in its message, because the caller
     * decides what an unconfirmed alignment costs.
     *
     * @param gui        QuPath GUI, for the macro image and project entry
     * @param annotation the region about to be acquired, used to choose where to look
     * @param transform  the alignment being checked (QuPath full-res to stage)
     * @param focusZUm   the slide's focus Z from setup, used as the starting point for the
     *                   first refocus (later points start from the focus an earlier point
     *                   found); null to start from wherever Z is
     * @param fovWidthUm  camera field width (um), for the size of the matched patch
     * @param fovHeightUm camera field height (um)
     * @param modalityForServer modality name the server resolves autofocus settings by, or
     *                   null to skip the refocus and match at the stored Z
     * @param objectiveId objective id, used to decide whether the escalated
     *                   approach-from-safe-Z scan is licensed on this rig
     * @return the verdict; never null
     */
    public static Verdict verify(
            QuPathGUI gui,
            PathObject annotation,
            AffineTransform transform,
            Double focusZUm,
            double fovXUm,
            double fovYUm,
            String modalityForServer,
            String objectiveId,
            java.util.function.BooleanSupplier cancelled) {

        if (gui == null || annotation == null || annotation.getROI() == null || transform == null) {
            return Verdict.of(Status.SKIPPED, Double.NaN, 0, 0, 0, "Nothing to verify the alignment against.");
        }

        double pixelSize = pixelSizeUm(gui);
        if (!Double.isFinite(pixelSize) || pixelSize <= 0) {
            return Verdict.of(
                    Status.SKIPPED,
                    Double.NaN,
                    0,
                    0,
                    0,
                    "The macro image has no pixel-size calibration, so it cannot be matched against the camera.");
        }

        double maxOffsetUm = toleranceUm(fovXUm, fovYUm);
        double patchW = fovXUm / pixelSize;
        double patchH = fovYUm / pixelSize;
        List<double[]> points = tissuePoints(slideServer(gui), annotation.getROI(), patchW, patchH);

        MicroscopeController mc = MicroscopeController.getInstance();
        int attempt = 0;
        int measured = 0;
        String lastError = null;
        Double focusedZUm = null;
        for (double[] centre : points) {
            if (attempt >= MAX_ATTEMPTS) {
                break;
            }
            if (cancelled != null && cancelled.getAsBoolean()) {
                return canceled(attempt, focusedZUm);
            }
            attempt++;
            try {
                ROI roi = ROIs.createRectangleROI(
                        centre[0] - patchW / 2.0,
                        centre[1] - patchH / 2.0,
                        patchW,
                        patchH,
                        annotation.getROI().getImagePlane());
                // A throwaway detection, never added to the hierarchy: the SIFT helper reads
                // only the ROI bounds, so this is the cheapest way to name a patch of macro
                // to match without needing the acquisition's tile detections to exist yet.
                PathObject patch = PathObjects.createDetectionObject(roi);

                double[] predicted = TransformationFunctions.transformQuPathFullResToStage(
                        new double[] {centre[0], centre[1]}, transform);
                logger.info(
                        "Alignment check {}/{}: moving to predicted stage ({}, {}) um for '{}'",
                        attempt,
                        Math.min(points.size(), MAX_ATTEMPTS),
                        String.format("%.1f", predicted[0]),
                        String.format("%.1f", predicted[1]),
                        annotation.getName());
                mc.moveStageXY(predicted[0], predicted[1]);
                Double startZ = startZForPoint(focusZUm, focusedZUm);
                if (startZ != null) {
                    mc.moveStageZ(startZ);
                }
                Double focused = refocusBeforeMatching(modalityForServer, objectiveId, startZ);
                if (cancelled != null && cancelled.getAsBoolean()) {
                    return canceled(attempt, focusedZUm);
                }
                FocusPoint focusHere = focused != null && Double.isFinite(focused)
                        ? new FocusPoint(predicted[0], predicted[1], focused)
                        : null;
                double[] measurement = SiftAutoAlignHelper.measureOffsetWithoutMoving(gui, patch);
                measured++;
                Status status = judge(measurement, maxOffsetUm);
                // Only a focus where the camera matched the slide is known to be on tissue.
                focusedZUm = focusToKeep(status, focused, focusedZUm);
                if (status == Status.INCONCLUSIVE) {
                    logger.warn(
                            "Alignment check {}/{}: no usable match at this point{}",
                            attempt,
                            Math.min(points.size(), MAX_ATTEMPTS),
                            measurement == null
                                    ? ""
                                    : String.format(
                                            " (confidence %.3f, %d inliers)", measurement[3], (int) measurement[2]));
                    continue;
                }
                double offset = Math.hypot(measurement[0], measurement[1]);
                int inliers = (int) measurement[2];
                double confidence = measurement[3];
                if (status == Status.CONFIRMED) {
                    // Focus found here and the in-focus field matched the macro image: a
                    // measured point of this slide's focus surface, at a known position.
                    return new Verdict(
                            status,
                            offset,
                            inliers,
                            confidence,
                            attempt,
                            String.format(
                                    "Alignment confirmed against the sample: %.0f um off, within the %.0f um "
                                            + "tolerance of one camera field diagonal (%d inliers, "
                                            + "confidence %.3f).",
                                    offset, maxOffsetUm, inliers, confidence),
                            focusedZUm,
                            focusHere);
                }
                return new Verdict(
                        status,
                        offset,
                        inliers,
                        confidence,
                        attempt,
                        String.format(
                                "The sample is %.0f um from where this slide's alignment says it is, which is "
                                        + "beyond the %.0f um tolerance -- one camera field diagonal, so the intended "
                                        + "tissue is not in frame at all (%d inliers, confidence %.3f). "
                                        + "Acquiring now would image the wrong part of the slide.",
                                offset, maxOffsetUm, inliers, confidence),
                        focusedZUm);
            } catch (Exception e) {
                logger.warn("Alignment check {} could not be completed: {}", attempt, e.getMessage());
                lastError = e.getMessage();
            }
        }

        if (measured == 0 && lastError != null) {
            return new Verdict(
                    Status.NOT_MEASURED,
                    Double.NaN,
                    0,
                    0,
                    attempt,
                    String.format(
                            "The alignment check could not be completed at any of %d points, so nothing was "
                                    + "compared against the macro image and this says nothing about where the slide "
                                    + "is. Last error: %s",
                            attempt, lastError),
                    focusedZUm);
        }

        return new Verdict(
                Status.INCONCLUSIVE,
                Double.NaN,
                0,
                0,
                attempt,
                String.format(
                        "The camera could not be matched to the macro image at any of %d points on this slide. "
                                + "That is what a slide displaced by more than a field looks like -- there is "
                                + "nothing recognisable under the objective -- but a badly defocused or blank "
                                + "field looks the same, so this is unconfirmed rather than proven wrong.",
                        attempt),
                focusedZUm);
    }

    /**
     * The focus the check keeps after a point: the one just measured when SIFT matched the slide
     * there (so it was on tissue), else the one kept so far. A focus at an unmatched point may be
     * a false peak on blank glass; kept, it became the next point's start and the slide's saved
     * seed, and each later run started lower (2026-12-16: 150.7, then about 90, then 63 um).
     *
     * @param status what this point's match showed
     * @param focusedHere the focus measured at this point, or null
     * @param keptSoFar the focus kept from earlier points, or null
     * @return the focus to keep
     */
    static Double focusToKeep(Status status, Double focusedHere, Double keptSoFar) {
        boolean matched = status == Status.CONFIRMED || status == Status.MISALIGNED;
        if (matched && focusedHere != null && Double.isFinite(focusedHere)) {
            return focusedHere;
        }
        return keptSoFar;
    }

    private static Verdict canceled(int attempts, Double focusedZUm) {
        logger.info("Alignment check canceled after {} point(s)", attempts);
        return new Verdict(
                Status.CANCELED, Double.NaN, 0, 0, attempts, "The alignment check was canceled.", focusedZUm);
    }

    /**
     * Brings the field into focus before matching, so defocus cannot masquerade as a
     * displaced slide.
     *
     * <p>The stored focus Z is measured during setup and used up to thirty hours later in a
     * four-slide batch. Thermal drift over that interval, or any Z shift, leaves the field
     * blurred -- and a blurred field yields few SIFT features, which this check would read
     * as "nothing could be matched" and stop the run on. The setup pass that produced the
     * alignment ran autofocus before matching; so must the check that re-tests it, or the
     * two are not comparing like with like.
     *
     * <p>Narrow search first, at the {@code sweep_range_um} the autofocus YAML already
     * declares for this rig. Only if that fails does
     * {@link SlotJumpAutofocus#focusForAlignmentCheck} escalate to the retract-and-approach
     * scan, and only where a Focus Approach Validation licenses it for this combination.
     *
     * <p><b>Failure is not a verdict.</b> Autofocus can fail for its own reasons -- a blank
     * field, no tissue under the chosen point -- and letting that halt a batch would make
     * this check less trustworthy than no check. So a failure is logged and the match is
     * attempted anyway at the stored Z: if the slide really is where it should be, SIFT can
     * still succeed, and if it cannot, the next candidate point gets a turn.
     *
     * @param modalityForServer modality the server resolves autofocus settings by; null skips
     * @param objectiveId objective id, for the approach licence
     * @param knownFocusZUm the slide's focus from setup or an earlier point, or null
     * @return the focused Z (um) if focusing succeeded, else null
     */
    private static Double refocusBeforeMatching(String modalityForServer, String objectiveId, Double knownFocusZUm) {
        if (modalityForServer == null || modalityForServer.isBlank()) {
            logger.debug("Alignment check: no modality given, matching at the stored Z without refocusing");
            return null;
        }
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        if (configPath == null || configPath.isBlank()) {
            logger.debug("Alignment check: no microscope config path, matching at the stored Z");
            return null;
        }
        return SlotJumpAutofocus.focusForAlignmentCheck(configPath, modalityForServer, objectiveId, knownFocusZUm);
    }

    /** Most candidate patches measured for tissue before choosing the points to check. */
    private static final int MAX_TISSUE_CANDIDATES = 120;

    /**
     * Points to check, chosen where the slide image shows tissue: camera-field patches over the
     * region, ranked by their tissue fraction, the best first and kept at least two fields apart.
     * Falls back to {@link #candidatePoints} when the image cannot be read. The region's
     * centroid alone can sit on blank glass (a curved strip of tissue), where the check focused
     * on nothing (2026-12-16).
     *
     * @param server the open slide image, or null
     * @param roi the acquisition region
     * @param patchW camera field width in full-resolution pixels
     * @param patchH camera field height in full-resolution pixels
     * @return points to check, in order
     */
    static List<double[]> tissuePoints(
            qupath.lib.images.servers.ImageServer<java.awt.image.BufferedImage> server,
            ROI roi,
            double patchW,
            double patchH) {
        if (server == null) {
            return candidatePoints(roi);
        }
        try {
            List<double[]> scored = new ArrayList<>();
            for (double[] c : patchCenters(roi, patchW, patchH, MAX_TISSUE_CANDIDATES)) {
                ROI patch = ROIs.createRectangleROI(
                        c[0] - patchW / 2.0, c[1] - patchH / 2.0, patchW, patchH, roi.getImagePlane());
                double tissue = ReferenceTileSelector.measureRegion(server, patch)[0];
                scored.add(new double[] {c[0], c[1], tissue});
            }
            List<double[]> chosen = mostTissueSpreadOut(scored, MAX_ATTEMPTS, 2.0 * Math.max(patchW, patchH));
            if (!chosen.isEmpty()) {
                logger.info(
                        "Alignment check points by tissue in the slide image: {}",
                        chosen.stream()
                                .map(p -> String.format("(%.0f, %.0f) %.0f%%", p[0], p[1], 100 * p[2]))
                                .toList());
                return chosen;
            }
        } catch (RuntimeException e) {
            logger.warn(
                    "Alignment check: could not score tissue in the slide image ({}); using the region's shape",
                    e.getMessage());
        }
        return candidatePoints(roi);
    }

    /**
     * Centers of a grid of camera fields over the region, keeping those inside it, thinned evenly
     * to at most {@code max}.
     *
     * @param roi the region
     * @param patchW field width in pixels
     * @param patchH field height in pixels
     * @param max most centers returned
     * @return field centers {x, y}
     */
    static List<double[]> patchCenters(ROI roi, double patchW, double patchH, int max) {
        List<double[]> centers = new ArrayList<>();
        for (double y = roi.getBoundsY() + patchH / 2.0; y < roi.getBoundsY() + roi.getBoundsHeight(); y += patchH) {
            for (double x = roi.getBoundsX() + patchW / 2.0; x < roi.getBoundsX() + roi.getBoundsWidth(); x += patchW) {
                if (roi.contains(x, y)) {
                    centers.add(new double[] {x, y});
                }
            }
        }
        if (centers.size() <= max) {
            return centers;
        }
        List<double[]> thinned = new ArrayList<>();
        double stride = centers.size() / (double) max;
        for (int i = 0; i < max; i++) {
            thinned.add(centers.get((int) (i * stride)));
        }
        return thinned;
    }

    /**
     * The candidates with the most tissue, best first, skipping any closer than
     * {@code minSeparation} to one already chosen. Candidates with no tissue are never chosen.
     *
     * @param scored candidates {x, y, tissueFraction}
     * @param count how many to choose
     * @param minSeparation smallest distance between chosen points, in pixels
     * @return the chosen candidates, {x, y, tissueFraction}
     */
    static List<double[]> mostTissueSpreadOut(List<double[]> scored, int count, double minSeparation) {
        List<double[]> sorted = new ArrayList<>(scored);
        sorted.sort((a, b) -> Double.compare(b[2], a[2]));
        List<double[]> chosen = new ArrayList<>();
        for (double[] c : sorted) {
            if (chosen.size() >= count || c[2] <= 0) {
                break;
            }
            boolean farEnough = chosen.stream().allMatch(p -> Math.hypot(p[0] - c[0], p[1] - c[1]) >= minSeparation);
            if (farEnough) {
                chosen.add(c);
            }
        }
        return chosen;
    }

    /**
     * Points to try, in order: the region's centroid first, then pulled toward its center.
     *
     * <p>The centroid is where an operator drew the region, so it is the likeliest tissue.
     * The fallbacks exist because a bounding box's centroid can land in a gap, and a point
     * with no features is indistinguishable from a displaced slide -- trying more than one
     * place is what keeps that from being reported as a fault.
     */
    static List<double[]> candidatePoints(ROI roi) {
        List<double[]> points = new ArrayList<>();
        double cx = roi.getCentroidX();
        double cy = roi.getCentroidY();
        points.add(new double[] {cx, cy});

        double bx = roi.getBoundsX();
        double by = roi.getBoundsY();
        double bw = roi.getBoundsWidth();
        double bh = roi.getBoundsHeight();
        points.add(new double[] {bx + bw * 0.33, by + bh * 0.33});
        points.add(new double[] {bx + bw * 0.67, by + bh * 0.67});
        return points;
    }

    private static qupath.lib.images.servers.ImageServer<java.awt.image.BufferedImage> slideServer(QuPathGUI gui) {
        try {
            return gui.getImageData().getServer();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static double pixelSizeUm(QuPathGUI gui) {
        try {
            return gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();
        } catch (Exception e) {
            logger.debug("Could not read the macro pixel size: {}", e.getMessage());
            return Double.NaN;
        }
    }
}
