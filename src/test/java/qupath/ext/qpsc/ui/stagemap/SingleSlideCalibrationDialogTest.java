package qupath.ext.qpsc.ui.stagemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
                null, OLD, 75000, 25000, false, true, "Label on your right (A)", null);
        String t = SingleSlideCalibrationDialog.orientationText(ctx);
        assertTrue(t.contains("Label on your right (A)") && t.contains("X low, high") && t.contains("Y high, low"), t);
    }
}
