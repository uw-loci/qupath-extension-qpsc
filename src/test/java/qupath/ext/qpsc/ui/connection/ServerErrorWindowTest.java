package qupath.ext.qpsc.ui.connection;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ServerErrorWindowTest {

    @Test
    void eachErrorIsListedOnceUntilCleared() {
        var p = new ServerErrorWindow.RaisePolicy();
        assertTrue(p.isNew("live", "GETFRAME failed: bridge timeout"));
        assertFalse(p.isNew("live", "GETFRAME failed: bridge timeout"));
        assertTrue(p.isNew("stage", "Stage read failed"));
        p.clear();
        assertTrue(p.isNew("live", "GETFRAME failed: bridge timeout"));
    }

    @Test
    void theWindowComesForwardAtMostOnceEveryTwoMinutes() {
        var p = new ServerErrorWindow.RaisePolicy();
        assertTrue(p.mayRaise(1_000));
        assertFalse(p.mayRaise(5_000));
        assertFalse(p.mayRaise(1_000 + 119_000));
        assertTrue(p.mayRaise(1_000 + 120_000));
    }
}
