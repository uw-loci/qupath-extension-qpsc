package qupath.ext.qpsc.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class StageBoundsViolationTest {

    @Test
    void theBrokenLimitIsNamed() {
        // The PPM, 2026-12-04: a 35 mm dish's well past a July Y limit.
        assertEquals(
                "Y 26239.5 is above the Y high limit 25826.0",
                MicroscopeConfigManager.stageBoundsViolation(-6652.0, 26239.5, -59723.0, 51571.0, -50072.0, 25826.0));
        assertEquals(
                "X -70000.0 is below the X low limit -59723.0; Y -60000.0 is below the Y low limit -50072.0",
                MicroscopeConfigManager.stageBoundsViolation(-70000.0, -60000.0, -59723.0, 51571.0, -50072.0, 25826.0));
    }

    @Test
    void insideOrUnconfiguredIsNull() {
        assertNull(MicroscopeConfigManager.stageBoundsViolation(0, 0, -10.0, 10.0, -10.0, 10.0));
        assertNull(MicroscopeConfigManager.stageBoundsViolation(0, 0, null, 10.0, -10.0, 10.0));
        // low/high listed the other way round still work
        assertNull(MicroscopeConfigManager.stageBoundsViolation(5, 5, 10.0, -10.0, 10.0, -10.0));
    }
}
