package qupath.ext.qpsc.ui.connection;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import qupath.ext.qpsc.service.microscope.ServerStatusMonitor;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.lib.gui.QuPathGUI;

/**
 * Shows the operator every error the microscope server logs, and a status request it leaves
 * unanswered, in one window that comes to the front when something new arrives. Non-modal:
 * nothing waits on it.
 */
public final class ServerErrorWindow implements ServerStatusMonitor.Listener {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static ServerErrorWindow instance;

    private Stage stage;
    private TextArea text;
    private final RaisePolicy policy = new RaisePolicy();

    /**
     * Which errors are shown and when the window comes forward: each distinct error (logger and
     * message) is listed once, and the window is brought to the front at most once per
     * {@link #RAISE_INTERVAL_MS}, so a failing poll (Micro-Manager closed, the stage off) cannot
     * keep pushing it in front of the operator. Every error is in the QuPath log regardless.
     * Pure; tested.
     */
    static final class RaisePolicy {
        static final long RAISE_INTERVAL_MS = 120_000;
        private final java.util.Set<String> seen = new java.util.HashSet<>();
        private long lastRaised = Long.MIN_VALUE / 2;

        /** True the first time an error is seen since the last {@link #clear}. */
        synchronized boolean isNew(String logger, String message) {
            return seen.add(logger + "|" + message);
        }

        /** True when the window may come forward now, and records that it did. */
        synchronized boolean mayRaise(long nowMs) {
            if (nowMs - lastRaised < RAISE_INTERVAL_MS) {
                return false;
            }
            lastRaised = nowMs;
            return true;
        }

        synchronized void clear() {
            seen.clear();
            lastRaised = Long.MIN_VALUE / 2;
        }
    }

    private ServerErrorWindow() {}

    /** Registers the window with the monitor and starts the monitor. Call once at startup. */
    public static synchronized void install() {
        if (instance != null) {
            return;
        }
        instance = new ServerErrorWindow();
        ServerStatusMonitor monitor = ServerStatusMonitor.getInstance();
        monitor.addListener(instance);
        monitor.start();
    }

    @Override
    public void serverErrors(List<ServerStatusMonitor.ServerError> errors) {
        StringBuilder sb = new StringBuilder();
        for (ServerStatusMonitor.ServerError e : errors) {
            if (!policy.isNew(e.logger(), e.message())) {
                continue; // already listed; repeats are counted in the QuPath log
            }
            sb.append(time(e.timeEpochS())).append("  ").append(e.message()).append('\n');
        }
        if (sb.length() > 0) {
            append(sb.toString());
        }
    }

    @Override
    public void unanswered(long waitingMs) {
        String now = TIME.format(Instant.now().atZone(ZoneId.systemDefault()));
        if (waitingMs > 0) {
            append(now + "  The microscope server has not answered for " + waitingMs / 1000
                    + " s. The Live view, stage position and focus readouts may be out of date"
                    + " until it answers again. If it stays silent, a command to Micro-Manager or the"
                    + " hardware has probably not returned: restart Micro-Manager or the hardware,"
                    + " then the server.\n");
        } else {
            append(now + "  The microscope server answers again.\n");
        }
    }

    private static String time(double epochS) {
        return TIME.format(Instant.ofEpochMilli((long) (epochS * 1000)).atZone(ZoneId.systemDefault()));
    }

    /** After an acquisition ends, its own failure dialog speaks for it this long, ms. */
    static final long AFTER_ACQUISITION_MS = 60_000;

    private void append(String line) {
        // During an acquisition, and just after one, the workflow reports its own failure;
        // the error is listed here but the window does not come forward over that dialog.
        var mc = qupath.ext.qpsc.service.microscope.MicroscopeController.getInstance();
        long now = System.currentTimeMillis();
        boolean acquisitionSpeaks =
                mc != null && (mc.isAcquisitionActive() || now - mc.getLastAcquisitionEndMs() < AFTER_ACQUISITION_MS);
        boolean raise = !acquisitionSpeaks && policy.mayRaise(now);
        Platform.runLater(() -> {
            if (stage == null) {
                build();
            }
            text.appendText(line);
            if (raise) {
                stage.show();
                stage.toFront();
            }
        });
    }

    private void build() {
        stage = new Stage();
        QpscWindows.track(stage);
        stage.setTitle("Microscope Server Errors");
        stage.initModality(Modality.NONE);
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && gui.getStage() != null) {
            stage.initOwner(gui.getStage());
        }
        stage.setAlwaysOnTop(true);

        Label header = new Label("The microscope server reported these problems. Check the microscope before"
                + " relying on the Live view or moving the stage. Each one is also in the QuPath log.");
        header.setWrapText(true);
        text = new TextArea();
        text.setEditable(false);
        text.setWrapText(true);
        text.setPrefRowCount(10);
        VBox.setVgrow(text, Priority.ALWAYS);
        Button clear = new Button("Clear");
        clear.setOnAction(e -> {
            text.clear();
            policy.clear();
        });
        Button close = new Button("Close");
        close.setOnAction(e -> stage.hide());
        HBox buttons = new HBox(8, clear, close);
        VBox root = new VBox(8, header, text, buttons);
        root.setPadding(new Insets(10));
        stage.setScene(new Scene(root, 620, 300));
    }
}
