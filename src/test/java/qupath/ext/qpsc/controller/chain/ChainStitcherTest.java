package qupath.ext.qpsc.controller.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.model.AngleExposure;

class ChainStitcherTest {

    @Test
    void anglesAndExposuresComeFromTheSavedCommand() {
        String cmd = "--yaml c.yml --scan-type ppm_20x_3 --angles \"(7.0,-7.0,0.0,90.0)\" --exposures "
                + "\"(500.0,500.0,800.0,10.0)\" --bg-correction true";
        assertEquals(
                List.of(
                        new AngleExposure(7.0, 500.0),
                        new AngleExposure(-7.0, 500.0),
                        new AngleExposure(0.0, 800.0),
                        new AngleExposure(90.0, 10.0)),
                ChainStitcher.angleExposures(cmd));
        assertEquals(
                List.of(new AngleExposure(7.0, 500.0)),
                ChainStitcher.angleExposures("--angles (7.0) --exposures (500.0)"));
    }

    @Test
    void aSingleImageOrChannelCommandHasNoAngles() {
        assertTrue(ChainStitcher.angleExposures("--exposures \"(12.5)\" --scan-type bf_1")
                .isEmpty());
        assertTrue(ChainStitcher.angleExposures("--channels \"(State0,State1)\" --scan-type lc_1")
                .isEmpty());
        assertTrue(ChainStitcher.angleExposures(null).isEmpty());
    }
}
