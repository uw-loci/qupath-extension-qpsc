package qupath.ext.qpsc.service.microscope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class BackgroundPositionsTest {

    @Test
    void oneSpotSendsNoFlags() {
        assertEquals("", MicroscopeSocketClient.BackgroundPositions.ONE.flags());
    }

    @Test
    void severalPositionsSendCountAndSpacing() {
        assertEquals(" --positions 5 --spacing-um 0.0", new MicroscopeSocketClient.BackgroundPositions(5, 0).flags());
        assertEquals(
                " --positions 9 --spacing-um 650.0", new MicroscopeSocketClient.BackgroundPositions(9, 650).flags());
    }

    @Test
    void theReplyNamesThePositionsUsedAndDropped() {
        var meta = MicroscopeSocketClient.parseSuccessMeta(
                "lamp=none;device=none;profile=ppm_20x;positions=4/5;dropped=1500:2000");
        assertEquals("ppm_20x", meta.profileKey());
        assertEquals(
                "Combined from 4 of 5 positions; dropped (disagreed with the rest) at stage 1500, 2000 um",
                meta.positionsSummary());
        assertNull(
                MicroscopeSocketClient.parseSuccessMeta("lamp=none;profile=x").positionsSummary());
    }
}
