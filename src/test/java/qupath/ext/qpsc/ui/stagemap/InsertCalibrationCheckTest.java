package qupath.ext.qpsc.ui.stagemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What the insert calibration refuses to save. PPM 2026-12-04, dish insert: two of four
 * coverslip corners were captured and saved with the other two at their earlier values (a 27.2 x
 * 26.0 mm box for a 22 mm coverslip, reaching 10.6 mm past the stage limit), and a Z limit of 0
 * that nobody entered was written because a field for a missing key started at "0.0".
 */
class InsertCalibrationCheckTest {

    private static Map<String, Object> dish() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("coverslip_size_mm", 22);
        cfg.put("coverslip_c1_x_um", -14336);
        cfg.put("coverslip_c1_y_um", -11562);
        cfg.put("coverslip_c2_x_um", 7664);
        cfg.put("coverslip_c2_y_um", -11562);
        cfg.put("coverslip_c3_x_um", 7664);
        cfg.put("coverslip_c3_y_um", 10438);
        cfg.put("coverslip_c4_x_um", -14336);
        cfg.put("coverslip_c4_y_um", 10438);
        return cfg;
    }

    private static Map<String, Double> corners(double... xy) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < 4; i++) {
            m.put("coverslip_c" + (i + 1) + "_x_um", xy[2 * i]);
            m.put("coverslip_c" + (i + 1) + "_y_um", xy[2 * i + 1]);
        }
        return m;
    }

    @Test
    void twoNewCornersWithTwoEarlierOnesAreRefusedAndTheEarlierOnesNamed() {
        List<String> problems = InsertCalibrationDialog.saveProblems(
                corners(5261, 36441, -19498, 36441, 7664, 10438, -14336, 10438), dish(), 1.0);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("27.2 x 26.0 mm"), problems.get(0));
        assertTrue(problems.get(0).contains("Corner(s) 3, 4 still have their earlier values"), problems.get(0));
    }

    @Test
    void fourCornersOfTheDeclaredSizeAreAccepted() {
        assertTrue(InsertCalibrationDialog.saveProblems(
                        corners(1000, 2000, 23100, 2050, 23050, 24000, 950, 23900), dish(), 1.0)
                .isEmpty());
    }

    @Test
    void anInsertWithNoDeclaredSizeIsNotChecked() {
        Map<String, Object> cfg = dish();
        cfg.remove("coverslip_size_mm");
        assertTrue(InsertCalibrationDialog.saveProblems(
                        corners(5261, 36441, -19498, 36441, 7664, 10438, -14336, 10438), cfg, 1.0)
                .isEmpty());
    }

    @Test
    void aSafeZOnTheSampleSideOfTheZLimitIsRefused() {
        Map<String, Double> z = new LinkedHashMap<>();
        z.put("safe_z_um", -259.6);
        z.put("z_limit_um", 0.0);
        List<String> problems = InsertCalibrationDialog.saveProblems(z, Map.of(), 1.0);
        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("Safe Z (-259.6) is not on the retract side of the Z limit (0.0)"));

        z.put("safe_z_um", 200.0);
        z.put("z_limit_um", -260.0);
        assertTrue(InsertCalibrationDialog.saveProblems(z, Map.of(), 1.0).isEmpty());
        assertEquals(1, InsertCalibrationDialog.saveProblems(z, Map.of(), -1.0).size(), "retract sign reversed");
        assertTrue(
                InsertCalibrationDialog.saveProblems(z, Map.of(), null).isEmpty(),
                "an undeclared retract sign cannot orient the two, so nothing is refused");
    }

    @Test
    void aKeyTheInsertDoesNotHaveStartsEmptySoItIsNotWritten() {
        assertEquals("", InsertCalibrationDialog.initialText(Map.of(), "z_limit_um"));
        assertEquals("", InsertCalibrationDialog.initialText(null, "safe_z_um"));
        assertEquals("-200", InsertCalibrationDialog.initialText(Map.of("z_limit_um", -200), "z_limit_um"));
    }
}
