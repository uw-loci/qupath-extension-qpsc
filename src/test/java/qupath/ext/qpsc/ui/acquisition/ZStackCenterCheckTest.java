package qupath.ext.qpsc.ui.acquisition;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ZStackCenterCheckTest {

    @Test
    void aCenterMoreThanHalfAStepFromTheStageIsAskedAbout() {
        assertTrue(AcquisitionDialogBuilder.centerIsAwayFromStage(-26.0, -24.0, 2.0));
        assertFalse(AcquisitionDialogBuilder.centerIsAwayFromStage(-26.0, -25.5, 2.0));
        assertFalse(
                AcquisitionDialogBuilder.centerIsAwayFromStage(-26.0, -25.85, 0.1),
                "stage readback jitter under 0.2 um is not asked about");
        assertTrue(AcquisitionDialogBuilder.centerIsAwayFromStage(-26.0, -25.7, 0.1));
    }

    @Test
    void nothingIsAskedWithoutACenterOrAStageReading() {
        assertFalse(AcquisitionDialogBuilder.centerIsAwayFromStage(null, -24.0, 2.0));
        assertFalse(AcquisitionDialogBuilder.centerIsAwayFromStage(-26.0, null, 2.0));
    }

    @Test
    void aZFieldAcceptsADecimalCommaAndRejectsText() {
        assertEquals(-26.4, AcquisitionDialogBuilder.parseZ(" -26,4 "), 1e-9);
        assertNull(AcquisitionDialogBuilder.parseZ(""));
        assertNull(AcquisitionDialogBuilder.parseZ("top"));
    }
}
