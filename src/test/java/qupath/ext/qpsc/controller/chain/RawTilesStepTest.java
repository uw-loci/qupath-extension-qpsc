package qupath.ext.qpsc.controller.chain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A saved workflow step that asks for raw tiles is recognized, so the chain can say so in the log. */
class RawTilesStepTest {

    @Test
    void aStepSentWithMethodNoneSavesRawTiles() {
        assertTrue(WorkflowChainRunner.savesRawTiles(
                "--yaml c.yml --bg-correction true --bg-method none --processing (debayer)", "brightfield"));
        assertTrue(WorkflowChainRunner.savesRawTiles("--bg-correction true --bg-method none", null));
    }

    @Test
    void aCorrectedOrLcPolScopeStepDoesNot() {
        assertFalse(WorkflowChainRunner.savesRawTiles("--bg-correction true --bg-method divide", "brightfield"));
        assertFalse(WorkflowChainRunner.savesRawTiles("--z-projection none --bg-method divide", "brightfield"));
        assertFalse(WorkflowChainRunner.savesRawTiles("--bg-correction true --bg-method none", "lcpolscope"));
        assertFalse(WorkflowChainRunner.savesRawTiles(null, "brightfield"));
    }
}
