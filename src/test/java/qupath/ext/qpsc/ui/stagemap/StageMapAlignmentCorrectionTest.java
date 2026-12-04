package qupath.ext.qpsc.ui.stagemap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class StageMapAlignmentCorrectionTest {

    @Test
    void theShiftMovesTheDrawnSpotOntoTheStagePosition() {
        assertArrayEquals(
                new double[] {30300.0, -250.0},
                StageMapAlignmentCorrection.shift(new double[] {-35961.4, 6396.0}, new double[] {-5661.4, 6146.0}),
                1e-9);
    }

    @Test
    void theConfigFolderIsTheConfigFilesFolder() {
        assertEquals(
                new java.io.File("/scope/configs").getPath(),
                StageMapAlignmentCorrection.configDir("/scope/configs/config_LCPolScope.yml"));
        assertNull(StageMapAlignmentCorrection.configDir(""));
    }
}
