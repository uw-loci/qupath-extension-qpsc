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
    void lowMustBeBelowHigh() {
        var c = SingleSlideCalibrationDialog.check(OLD, new Limits(10, 5, 0, 100), null, 0, 0);
        assertEquals(1, c.errors().size());
        assertTrue(c.errors().get(0).startsWith("X low"));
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
                null, OLD, null, null, 75000, 25000, false, true, "Label on your right (A)", null);
        String t = SingleSlideCalibrationDialog.orientationText(ctx);
        assertTrue(t.contains("Label on your right (A)") && t.contains("X low, high") && t.contains("Y high, low"), t);
    }

    @Test
    void zLimitsWithTheFocusOutsideThemAreWarnedAbout() {
        var ok = SingleSlideCalibrationDialog.checkZ(new SingleSlideCalibrationDialog.ZRange(-20, 480), 28.3, 200.0);
        assertTrue(ok.errors().isEmpty() && ok.warnings().isEmpty(), ok.toString());

        // The 2026-12-10 LC-PolScope case: limits from before the stage's zero moved.
        var stale =
                SingleSlideCalibrationDialog.checkZ(new SingleSlideCalibrationDialog.ZRange(-800, -300), 28.3, null);
        assertTrue(stale.warnings().get(0).contains("Z = 28.3"), stale.toString());

        var safe = SingleSlideCalibrationDialog.checkZ(new SingleSlideCalibrationDialog.ZRange(-20, 100), 28.3, 200.0);
        assertTrue(safe.warnings().get(0).contains("safe_z_um = 200.0"), safe.toString());

        var bad = SingleSlideCalibrationDialog.checkZ(new SingleSlideCalibrationDialog.ZRange(10, -10), null, null);
        assertEquals(1, bad.errors().size());
    }

    @Test
    void theZNoteSaysWhenTheConfigurationHasNoZLimits() {
        var none =
                new SingleSlideCalibrationDialog.Context(null, OLD, null, null, 75000, 25000, false, true, null, null);
        assertTrue(SingleSlideCalibrationDialog.zNote(none).contains("no Z limits yet"));
        var set = new SingleSlideCalibrationDialog.Context(
                null,
                OLD,
                new SingleSlideCalibrationDialog.ZRange(-800, -300),
                null,
                75000,
                25000,
                false,
                true,
                null,
                null);
        assertFalse(SingleSlideCalibrationDialog.zNote(set).contains("no Z limits yet"));
    }
}
