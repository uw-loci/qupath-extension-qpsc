package qupath.ext.qpsc.controller.chain;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Which of an acquisition dialog's two start buttons was pressed: acquire, or save the set-up
 * acquisition as a workflow step without acquiring. The dialog sets it every time it closes
 * with a start button, and the workflow reads it straight after, so a value is never left over
 * from an earlier dialog.
 */
public final class SaveWorkflowRequest {

    private static final AtomicBoolean SAVE_ONLY = new AtomicBoolean(false);

    private SaveWorkflowRequest() {}

    /** Called by the dialog when it closes with a start button. */
    public static void set(boolean saveOnly) {
        SAVE_ONLY.set(saveOnly);
    }

    /** Read by the workflow once, right after its dialog; resets to "acquire". */
    public static boolean take() {
        return SAVE_ONLY.getAndSet(false);
    }
}
