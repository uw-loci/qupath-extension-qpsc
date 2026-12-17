package qupath.ext.qpsc.controller.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkflowAutofocusCancelTest {

    @Test
    void aCancelDuringTheTissueSearchStopsTheFocusFromStarting() {
        // LC-PolScope, 2026-12-16: Cancel in the Autofocus window while the tissue search ran;
        // the focus started next, the server cleared the abort, and the focus ran to its end.
        AtomicInteger aborts = new AtomicInteger();
        WorkflowAutofocusCancel cancel =
                WorkflowAutofocusCancel.withoutWindows("Focusing at the new stage position.", aborts::incrementAndGet);

        assertTrue(SlotJumpAutofocus.mayStartSearch(cancel), "the tissue search starts");
        cancel.cancel("the Autofocus window");

        assertFalse(SlotJumpAutofocus.mayStartSearch(cancel), "the focus must not start after a cancel");
        assertEquals(1, aborts.get());
    }

    @Test
    void aCancelFromBothPlacesAbortsOnce() {
        AtomicInteger aborts = new AtomicInteger();
        WorkflowAutofocusCancel cancel = WorkflowAutofocusCancel.withoutWindows("x", aborts::incrementAndGet);

        cancel.cancel("the Autofocus window");
        cancel.cancel("the Live Viewer");

        assertTrue(cancel.isCanceled());
        assertEquals(1, aborts.get());
    }
}
