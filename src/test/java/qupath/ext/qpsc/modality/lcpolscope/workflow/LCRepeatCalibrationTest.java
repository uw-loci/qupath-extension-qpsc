package qupath.ext.qpsc.modality.lcpolscope.workflow;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class LCRepeatCalibrationTest {

    private static JsonObject result(double extA, double extB) {
        return JsonParser.parseString("{\"success\": true, \"assessment\": \"good\", \"extinction_ratio\": 251.43,"
                        + " \"wavelength_nm\": 549.0, \"black_level\": 41.0,"
                        + " \"black_level_estimate\": {\"black_level\": 42.8, \"r_squared\": 0.99999},"
                        + " \"signal\": {\"extinction\": 5694.22, \"swing_contrast\": 34713.35},"
                        + " \"elapsed_s\": 144.2, \"metadata_path\": \"C:\\\\cal\\\\lc_calibration_1.json\","
                        + " \"palette_waves\": {\"State0\": [" + extA + ", " + extB + "],"
                        + " \"State1\": [0.2066, 0.5105], \"State2\": [0.2566, 0.5604],"
                        + " \"State3\": [0.3117, 0.5105], \"State4\": [0.2566, 0.4634]}}")
                .getAsJsonObject();
    }

    private static String column(List<String> row, String name) {
        return row.get(LCRepeatCalibrationWorkflow.HEADER.indexOf(name));
    }

    @Test
    void aRowHasOneValuePerHeaderColumn() {
        JsonObject first = result(0.2566, 0.5105);
        List<String> row =
                LCRepeatCalibrationWorkflow.row(1, LocalDateTime.of(2026, 12, 11, 14, 0), 0.0, first, first, null);
        assertEquals(LCRepeatCalibrationWorkflow.HEADER.size(), row.size());
        assertEquals("ok", column(row, "result"));
        assertEquals("251.43", column(row, "extinction_ratio"));
        assertEquals("0.25660", column(row, "State0_lc_a_waves"));
        assertEquals("0.46340", column(row, "State4_lc_b_waves"));
        assertEquals("42.80", column(row, "black_level_measured"));
        assertEquals("0.000", column(row, "extinction_lc_a_change_nm"));
    }

    @Test
    void theChangeIsTheExtinctionStateSinceTheFirstRunInNanometers() {
        JsonObject first = result(0.2566, 0.5105);
        JsonObject later = result(0.2586, 0.5145);
        double[] change = LCRepeatCalibrationWorkflow.extinctionChangeNm(later, first);
        assertEquals(0.0020 * 549.0, change[0], 1e-9);
        assertEquals(0.0040 * 549.0, change[1], 1e-9);
        List<String> row =
                LCRepeatCalibrationWorkflow.row(4, LocalDateTime.of(2026, 12, 11, 15, 0), 60.0, later, first, null);
        assertEquals("1.098", column(row, "extinction_lc_a_change_nm"));
        assertEquals("2.196", column(row, "extinction_lc_b_change_nm"));
    }

    @Test
    void aFailedRunKeepsItsRowWithTheReason() {
        List<String> row = LCRepeatCalibrationWorkflow.row(
                3,
                LocalDateTime.of(2026, 12, 11, 14, 40),
                40.0,
                null,
                result(0.25, 0.5),
                "Error in device \"Flash4\", x");
        assertEquals(LCRepeatCalibrationWorkflow.HEADER.size(), row.size());
        assertEquals("failed", column(row, "result"));
        assertEquals("", column(row, "State0_lc_a_waves"));
        String line = LCRepeatCalibrationWorkflow.csvLine(row);
        assertTrue(line.endsWith(",\"Error in device \"\"Flash4\"\", x\""), line);
    }

    @Test
    void runsKeepTheirScheduleAndALateRunStartsAtOnce() {
        long first = 1_000_000L;
        assertEquals(0, LCRepeatCalibrationWorkflow.millisUntilRun(first, 0, 20.0, first));
        assertEquals(20 * 60000L, LCRepeatCalibrationWorkflow.millisUntilRun(first, 1, 20.0, first));
        // Run 2 is due 40 min after the first even when run 1 took 3 min.
        assertEquals(37 * 60000L, LCRepeatCalibrationWorkflow.millisUntilRun(first, 2, 20.0, first + 3 * 60000L));
        assertEquals(0, LCRepeatCalibrationWorkflow.millisUntilRun(first, 1, 2.0, first + 3 * 60000L));
    }
}
