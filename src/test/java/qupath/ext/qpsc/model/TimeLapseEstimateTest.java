package qupath.ext.qpsc.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The progress windows count a time-lapse's remaining timepoints and the interval between
 * them. They used to expect one timepoint's files per region, so the time left ran out
 * after the first timepoint and the waits were never counted.
 */
class TimeLapseEstimateTest {

    // 5 timepoints, 10 minutes apart, 100 files per timepoint at 1 s each (100 s per timepoint).
    private static final int T = 5;
    private static final double INTERVAL_S = 600;
    private static final int PER_TP = 100;
    private static final double MS_PER_FILE = 1000;

    @Test
    void atTheStartTheWholeRunIsCounted() {
        long ms = TimeLapseEstimate.remainingMs(T, INTERVAL_S, PER_TP, 0, MS_PER_FILE, 0);
        // Four intervals to the last start, then the last timepoint.
        assertThat(ms).isEqualTo(4 * 600_000L + 100_000L);
    }

    @Test
    void waitingBetweenTimepointsCountsDown() {
        // 50 files into timepoint 2, which started 50 s ago: 50 s to finish it, the next
        // start is 550 s away, then two more intervals and the last timepoint.
        long ms = TimeLapseEstimate.remainingMs(T, INTERVAL_S, PER_TP, PER_TP + 50, MS_PER_FILE, 50_000);
        assertThat(ms).isEqualTo(550_000L + 2 * 600_000L + 100_000L);
    }

    @Test
    void theLastTimepointIsJustItsFiles() {
        long ms = TimeLapseEstimate.remainingMs(T, INTERVAL_S, PER_TP, 4 * PER_TP + 40, MS_PER_FILE, 40_000);
        assertThat(ms).isEqualTo(60_000L);
    }

    @Test
    void aTimepointLongerThanTheIntervalRunsBackToBack() {
        // 30 s interval, 100 s per timepoint: the interval never holds anything up.
        long ms = TimeLapseEstimate.remainingMs(T, 30, PER_TP, 0, MS_PER_FILE, 0);
        assertThat(ms).isEqualTo(5 * 100_000L);
    }

    @Test
    void timepointsAreCountedFromTheFilesDone() {
        assertThat(TimeLapseEstimate.timepointOf(0, 500, 5)).isZero();
        assertThat(TimeLapseEstimate.timepointOf(99, 500, 5)).isZero();
        assertThat(TimeLapseEstimate.timepointOf(100, 500, 5)).isZero();
        assertThat(TimeLapseEstimate.timepointOf(101, 500, 5)).isEqualTo(1);
        assertThat(TimeLapseEstimate.timepointOf(500, 500, 5)).isEqualTo(4);
        assertThat(TimeLapseEstimate.timepointOf(40, 100, 1)).isZero();
    }

    /**
     * The LC-PolScope run of 2026-12-11: 360 timepoints 60 s apart, 5 files of 1.5 s each.
     * The window showed about 7.4 h left for a 6 h run, and up to 27 h on the first files of
     * each timepoint, because the wait before a timepoint was counted as time per file.
     */
    @Test
    void theWaitBetweenTimepointsIsNotCountedAsTimePerFile() {
        int timepoints = 360;
        int perTp = 5;
        double interval = 60;
        long fileMs = 1500;
        TimeLapseEstimate.Series series = TimeLapseEstimate.series(TimeLapseOrder.REGION, perTp, perTp, 1);
        TimeLapseEstimate.Clock clock = new TimeLapseEstimate.Clock(series, timepoints, interval);
        long runStart = fileMs; // the window starts its clock at the first file
        double worstError = 0;
        for (long now = runStart; now < 10 * 60_000L; now += 500) {
            int tp = (int) (now / 60_000L);
            long inTp = now - tp * 60_000L;
            int filesDone = tp * perTp + (int) Math.min(perTp, inTp / fileMs);
            if (filesDone == 0) {
                continue;
            }
            long trueLeft = (timepoints - 1) * 60_000L + perTp * fileMs - now;
            long shown = clock.remainingMs(now, runStart, filesDone);
            worstError = Math.max(worstError, Math.abs(shown - trueLeft) / (double) trueLeft);
        }
        assertThat(worstError).as("worst relative error of the time left").isLessThan(0.02);
    }

    @Test
    void theLastFileOfATimepointStillBelongsToIt() {
        assertThat(TimeLapseEstimate.timepointOf(5, TimeLapseEstimate.series(TimeLapseOrder.REGION, 5, 5, 1), 360))
                .isZero();
        assertThat(TimeLapseEstimate.timepointOf(6, TimeLapseEstimate.series(TimeLapseOrder.REGION, 5, 5, 1), 360))
                .isEqualTo(1);
        // All of timepoint 0 done, 52 s into it: what is left is the wait, then 359 more.
        long ms = TimeLapseEstimate.remainingMs(
                TimeLapseEstimate.series(TimeLapseOrder.REGION, 5, 5, 1), 360, 60, 5, 1500, 52_000);
        assertThat(ms).isEqualTo(8_000 + 358 * 60_000L + 7_500);
    }

    @Test
    void bothProgressWindowsCountTheTimepoints() throws Exception {
        String manager =
                Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/AcquisitionManager.java"));
        assertThat(manager).contains("tilesPerAngle * stepsPerPositionForProgress * timepointsForProgress");
        assertThat(manager).contains("progressDialog.setTimeLapse(");
        assertThat(manager).contains("PersistentPreferences.getTimeLapseOrder(),");
        String bounded =
                Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/BoundedAcquisitionWorkflow.java"));
        assertThat(bounded).contains("regionTiles * expectedFilesPerTile * timepoints;");
        String dialogs = Files.readString(Path.of("src/main/java/qupath/ext/qpsc/ui/components/WorkflowDialogs.java"));
        assertThat(dialogs).contains("long allowedMs = timeoutMs + (timepointsFinal > 1");
    }
}
