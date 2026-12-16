package qupath.ext.qpsc.controller;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * Re-stitched images are named after the sample the tiles were acquired for. Held tiles from a
 * failed run were re-stitched as "JOVE_PPM_Glass - 7.0": acquisition_info.txt recorded the project
 * folder, not the sample name the acquisition names its images with.
 */
class RecoverySampleNameTest {

    private static Properties info(String sample) {
        Properties p = new Properties();
        p.setProperty("sample_name", sample);
        return p;
    }

    @Test
    void theHeldRunsSampleNameWins() {
        assertEquals(
                "gLiver_L006_RL_S1",
                StitchingRecoveryWorkflow.sampleNameFor("gLiver_L006_RL_S1", info("JOVE_PPM_Glass"), "13537_39447"));
    }

    @Test
    void withoutOneTheRecordedNameIsUsed() {
        assertEquals("gLiver_L006", StitchingRecoveryWorkflow.sampleNameFor(null, info("gLiver_L006"), "13537_39447"));
        assertEquals("gLiver_L006", StitchingRecoveryWorkflow.sampleNameFor("Unknown", info("gLiver_L006"), "x"));
    }

    @Test
    void withNothingRecordedTheFolderNameIsUsed() {
        assertEquals("13537_39447", StitchingRecoveryWorkflow.sampleNameFor(" ", null, "13537_39447"));
    }
}
