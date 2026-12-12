package qupath.ext.qpsc.controller.workflow;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Only the quoted button name of a refinement step is colored. */
class MultiTileStepTextTest {

    @Test
    void theQuotedButtonNameIsTheColoredPart() {
        String[] parts = MultiTileRefinement.splitAtQuoted(
                "4.  With 2 or more points captured, click the green \"Solve & Save\".");
        assertArrayEquals(
                new String[] {"4.  With 2 or more points captured, click the green ", "\"Solve & Save\"", "."}, parts);
    }

    @Test
    void aLineWithoutAButtonNameIsAllPlain() {
        assertArrayEquals(
                new String[] {"1b. Autofocus then runs.", "", ""},
                MultiTileRefinement.splitAtQuoted("1b. Autofocus then runs."));
    }
}
