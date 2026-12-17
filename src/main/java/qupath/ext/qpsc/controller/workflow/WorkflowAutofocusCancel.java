package qupath.ext.qpsc.controller.workflow;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient;
import qupath.ext.qpsc.ui.focus.AutofocusCancelWindow;
import qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow;

/**
 * The Cancel for an autofocus that a workflow starts, offered in two places: the Live Viewer's
 * Autofocus button and the Autofocus window. A cancel from either one counts once for both:
 * ABORTAF is sent once, both show "Canceling...", and {@link #isCanceled()} tells the workflow
 * not to start a further search. That last part matters because the server clears an abort
 * when a new search starts, so a cancel that arrives during a tissue search or between two
 * scans would otherwise be lost and the next scan would run to its end.
 *
 * <p>Open on any thread; {@link #close()} when the autofocus has ended, whatever its outcome.
 */
final class WorkflowAutofocusCancel implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(WorkflowAutofocusCancel.class);

    private final String purpose;
    private final Runnable abort;
    private final boolean surfaces;
    private final AtomicBoolean canceled = new AtomicBoolean(false);
    private volatile AutofocusCancelWindow window;

    private WorkflowAutofocusCancel(String purpose, Runnable abort, boolean surfaces) {
        this.purpose = purpose;
        this.abort = abort;
        this.surfaces = surfaces;
    }

    /**
     * Shows the Cancel on the Live Viewer's Autofocus button and in the Autofocus window.
     *
     * @param purpose one line saying what is being focused, shown in the window and logged
     * @param client the socket ABORTAF is sent on
     * @return the handle; close it when the autofocus ends
     */
    static WorkflowAutofocusCancel open(String purpose, MicroscopeSocketClient client) {
        Runnable abort = () -> {
            Thread t = new Thread(
                    () -> {
                        try {
                            client.abortStreamingFocus();
                        } catch (IOException e) {
                            logger.warn("Autofocus cancel: ABORTAF failed: {}", e.getMessage());
                        }
                    },
                    "Workflow-AF-Cancel");
            t.setDaemon(true);
            t.start();
        };
        WorkflowAutofocusCancel h = new WorkflowAutofocusCancel(purpose, abort, true);
        LiveViewerWindow.beginExternalAutofocus(() -> h.cancel("the Live Viewer"));
        h.window = AutofocusCancelWindow.show(purpose, () -> h.cancel("the Autofocus window"));
        return h;
    }

    /**
     * A handle with no windows, for tests.
     *
     * @param purpose what is being focused
     * @param abort run once, on the first cancel
     */
    static WorkflowAutofocusCancel withoutWindows(String purpose, Runnable abort) {
        return new WorkflowAutofocusCancel(purpose, abort, false);
    }

    /**
     * Cancels the autofocus; later calls do nothing.
     *
     * @param from where the cancel came from, for the log ("the Live Viewer")
     */
    void cancel(String from) {
        if (!canceled.compareAndSet(false, true)) {
            return;
        }
        logger.info("Autofocus canceled from {}: {}", from, purpose);
        if (surfaces) {
            LiveViewerWindow.showExternalAutofocusCanceling();
            AutofocusCancelWindow w = window;
            if (w != null) {
                w.showCanceling();
            }
        }
        abort.run();
    }

    /** Whether the operator canceled; a workflow starts no further search once this is true. */
    boolean isCanceled() {
        return canceled.get();
    }

    /** Restores the Live Viewer's Autofocus button and closes the window. */
    @Override
    public void close() {
        if (surfaces) {
            LiveViewerWindow.endExternalAutofocus();
            AutofocusCancelWindow w = window;
            if (w != null) {
                w.close();
            }
        }
    }
}
