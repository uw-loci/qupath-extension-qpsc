package qupath.ext.qpsc.ui.stagemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.stagemap.SingleSlideCalibrationDialog.Limits;

class SingleSlideCalibrationDialogTest {

    private static final Limits OLD = new Limits(-37200, 37800, -9000, 17000);

    @Test
    void lowAndHighMustDiffer() {
        var c = SingleSlideCalibrationDialog.check(OLD, new Limits(10, 10, 0, 100), null, 0, 0);
        assertEquals(1, c.errors().size());
        assertTrue(c.errors().get(0).startsWith("X low"));
    }

    @Test
    void aDescendingPairFromTheEdgesIsSavedWithoutWarnings() {
        // LC-PolScope, 2026-12-16: the left edge reads 22200 and the right edge -53324.5.
        var c = SingleSlideCalibrationDialog.check(
                new Limits(22200, -52800, -9000, 17000),
                new Limits(22200, -53324.5, -9000, 17000),
                new double[] {10573.2, -700.8},
                75000,
                25000);
        assertTrue(c.errors().isEmpty() && c.warnings().isEmpty(), c.toString());
    }

    @Test
    void goodLimitsAroundTheStagePassWithoutWarnings() {
        var c = SingleSlideCalibrationDialog.check(
                OLD, new Limits(-38000, 38000, -9000, 17000), new double[] {100, 200}, 75000, 25000);
        assertTrue(c.errors().isEmpty() && c.warnings().isEmpty(), c.toString());
    }

    @Test
    void aStageOutsideTheNewLimitsASmallTravelAndASignChangeAreWarned() {
        var c = SingleSlideCalibrationDialog.check(
                new Limits(30000, 60000, -30000, -10000),
                new Limits(-60000, -30000, 10000, 30000),
                new double[] {0, 0},
                75000,
                25000);
        assertTrue(c.errors().isEmpty());
        assertEquals(3, c.warnings().size(), c.warnings().toString());
    }

    @Test
    void theLabelSideComesFromThePlacementCaption() {
        assertEquals("right", SingleSlideCalibrationDialog.labelSide("Label on your right (A)"));
        assertEquals("left", SingleSlideCalibrationDialog.labelSide("Label on your left (B)"));
        assertNull(SingleSlideCalibrationDialog.labelSide("Placement A (as scanned)"));
    }

    @Test
    void theTextNamesTheEdgesForTheStagePolarity() {
        var ctx = new SingleSlideCalibrationDialog.Context(
                null, OLD, null, java.util.Map.of(), 75000, 25000, false, true, "Label on your right (A)", null);
        String t = SingleSlideCalibrationDialog.orientationText(ctx);
        assertTrue(t.contains("Label on your right (A)") && t.contains("X low, high") && t.contains("Y high, low"), t);
    }

    @Test
    void zLimitsWithTheFocusOutsideThemAreWarnedAbout() {
        var ok = SingleSlideCalibrationDialog.checkZ(
                new SingleSlideCalibrationDialog.ZRange(-20, 480), 28.3, java.util.Map.of("stage safe Z", 200.0));
        assertTrue(ok.errors().isEmpty() && ok.warnings().isEmpty(), ok.toString());

        // The 2026-12-10 LC-PolScope case: limits from before the stage's zero moved.
        var stale =
                SingleSlideCalibrationDialog.checkZ(new SingleSlideCalibrationDialog.ZRange(-800, -300), 28.3, null);
        assertTrue(stale.warnings().get(0).contains("Z = 28.3"), stale.toString());

        var inserts = new java.util.LinkedHashMap<String, Double>();
        inserts.put("stage safe Z", 200.0);
        inserts.put("quad_v sample-side Z limit", -200.0);
        inserts.put("dish35 safe Z", 50.0);
        var safe =
                SingleSlideCalibrationDialog.checkZ(new SingleSlideCalibrationDialog.ZRange(-20, 100), 28.3, inserts);
        String w = safe.warnings().get(0);
        assertTrue(w.contains("stage safe Z = 200.0") && w.contains("quad_v sample-side Z limit = -200.0"), w);
        assertFalse(w.contains("dish35"), "a value inside the range is not listed: " + w);

        var bad = SingleSlideCalibrationDialog.checkZ(new SingleSlideCalibrationDialog.ZRange(10, -10), null, null);
        assertEquals(1, bad.errors().size());
    }

    @Test
    void theZNoteSaysWhenTheConfigurationHasNoZLimits() {
        var none = new SingleSlideCalibrationDialog.Context(
                null, OLD, null, java.util.Map.of(), 75000, 25000, false, true, null, null);
        assertTrue(SingleSlideCalibrationDialog.zNote(none).contains("no Z limits yet"));
        var set = new SingleSlideCalibrationDialog.Context(
                null,
                OLD,
                new SingleSlideCalibrationDialog.ZRange(-800, -300),
                java.util.Map.of("quad_v safe Z", 200.0),
                75000,
                25000,
                false,
                true,
                null,
                null);
        assertFalse(SingleSlideCalibrationDialog.zNote(set).contains("no Z limits yet"));
        assertTrue(SingleSlideCalibrationDialog.zNote(set).contains("quad_v safe Z 200.0"));
    }
}
