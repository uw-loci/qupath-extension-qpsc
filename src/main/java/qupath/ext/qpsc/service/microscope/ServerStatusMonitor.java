package qupath.ext.qpsc.service.microscope;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the microscope server for its status (HWSTAT) every few seconds while connected, and
 * tells listeners about the reply, about every server ERROR log record it has not reported
 * before, and about a status request that has gone unanswered.
 *
 * <p>Server errors are logged here at ERROR, so they reach the QuPath log and bug reports, and
 * passed to {@link Listener#serverErrors}; the UI shows them to the operator. One instance
 * ({@link #getInstance()}) polls for the whole extension.
 */
public final class ServerStatusMonitor {

    private static final Logger logger = LoggerFactory.getLogger(ServerStatusMonitor.class);

    /** How often the status is requested, ms. */
    static final long POLL_INTERVAL_MS = 3_000;

    /** A status request running longer than this is reported as unanswered, ms. */
    static final long UNANSWERED_MS = 15_000;

    /** Errors older than this (server clock) when the monitor first hears from a server are only logged, s. */
    static final double OLD_ERROR_S = 120;

    /** One server ERROR record. */
    public record ServerError(long seq, double timeEpochS, String logger, String message, int repeats) {}

    /** What the monitor reports. Called on the monitor's threads, never the FX thread. */
    public interface Listener {
        /** Every status reply (or empty when the server did not answer in time). */
        default void status(Optional<JsonObject> report) {}

        /** Server errors not reported before, oldest first. */
        default void serverErrors(List<ServerError> errors) {}

        /**
         * A status request has been waiting {@code waitingMs}; called once when it passes
         * {@link #UNANSWERED_MS}, then {@code waitingMs} is 0 when an answer arrives again.
         */
        default void unanswered(long waitingMs) {}
    }

    private static final ServerStatusMonitor INSTANCE = new ServerStatusMonitor();

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ErrorTracker tracker = new ErrorTracker();
    private ScheduledExecutorService poller;
    private ScheduledExecutorService watchdog;
    private volatile long pollStartedAt;
    private volatile boolean reportedUnanswered;
    private volatile boolean supported = true;
    private int misses;

    private ServerStatusMonitor() {}

    /** The one monitor. */
    public static ServerStatusMonitor getInstance() {
        return INSTANCE;
    }

    /** Adds a listener. */
    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    /** Removes a listener. */
    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Starts polling; calling it again does nothing. */
    public synchronized void start() {
        if (poller != null) {
            return;
        }
        poller = Executors.newSingleThreadScheduledExecutor(daemon("qpsc-server-status"));
        watchdog = Executors.newSingleThreadScheduledExecutor(daemon("qpsc-server-status-watchdog"));
        poller.scheduleWithFixedDelay(this::poll, 2_000, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
        watchdog.scheduleWithFixedDelay(this::checkUnanswered, 5, 1, TimeUnit.SECONDS);
        logger.info("Server status monitor started (every {} ms)", POLL_INTERVAL_MS);
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    private void poll() {
        MicroscopeController c = MicroscopeController.getInstance();
        if (c == null || !c.isConnected()) {
            tracker.disconnected();
            return;
        }
        if (!supported) {
            return;
        }
        Optional<JsonObject> report;
        pollStartedAt = System.currentTimeMillis();
        try {
            report = c.getHardwareStatus();
        } catch (Exception e) {
            logger.debug("Server status not read: {}", e.getMessage());
            return;
        } finally {
            pollStartedAt = 0;
        }
        if (reportedUnanswered) {
            reportedUnanswered = false;
            logger.info("The microscope server answers status requests again");
            listeners.forEach(l -> l.unanswered(0));
        }
        if (report.isEmpty()) {
            if (++misses >= 3) {
                supported = false;
                logger.info("The server left status requests (HWSTAT) unanswered three times; not asking again");
            }
        } else {
            misses = 0;
            List<ServerError> fresh = tracker.newErrors(report.get());
            if (!fresh.isEmpty()) {
                for (ServerError e : fresh) {
                    if (e.repeats() > 1) {
                        // Already logged at ERROR when it first came; a failing poll repeats it.
                        logger.debug("Microscope server error (x{}): {} [{}]", e.repeats(), e.message(), e.logger());
                    } else {
                        logger.error("Microscope server error: {} [{}]", e.message(), e.logger());
                    }
                }
                listeners.forEach(l -> l.serverErrors(fresh));
            }
        }
        listeners.forEach(l -> l.status(report));
    }

    private void checkUnanswered() {
        long started = pollStartedAt;
        if (started == 0 || reportedUnanswered) {
            return;
        }
        long waiting = System.currentTimeMillis() - started;
        if (waiting >= UNANSWERED_MS) {
            reportedUnanswered = true;
            logger.error(
                    "The microscope server has not answered a status request for {} s; the Live view and"
                            + " stage readouts may be out of date",
                    waiting / 1000);
            listeners.forEach(l -> l.unanswered(waiting));
        }
    }

    /**
     * Which server errors are new. Pure; package-private for tests.
     *
     * <p>A server restart (a lower {@code error_seq} than seen before) starts over. On the first
     * reply from a server, errors older than {@link #OLD_ERROR_S} by the server's clock are
     * treated as seen.
     */
    static final class ErrorTracker {
        private long lastSeq = -1;

        synchronized void disconnected() {
            lastSeq = -1;
        }

        synchronized List<ServerError> newErrors(JsonObject report) {
            List<ServerError> out = new ArrayList<>();
            if (!report.has("error_seq") || !report.has("errors")) {
                return out;
            }
            long seq = report.get("error_seq").getAsLong();
            double serverNow =
                    report.has("server_time") ? report.get("server_time").getAsDouble() : 0;
            boolean first = lastSeq < 0;
            if (seq < lastSeq) {
                lastSeq = 0; // the server restarted
            }
            JsonArray errors = report.getAsJsonArray("errors");
            for (JsonElement el : errors) {
                JsonObject o = el.getAsJsonObject();
                long s = o.get("seq").getAsLong();
                if (s <= lastSeq) {
                    continue;
                }
                double t = o.has("last_time")
                        ? o.get("last_time").getAsDouble()
                        : o.get("time").getAsDouble();
                if (first && serverNow > 0 && serverNow - t > OLD_ERROR_S) {
                    continue;
                }
                out.add(new ServerError(
                        s,
                        t,
                        o.has("logger") ? o.get("logger").getAsString() : "",
                        o.get("message").getAsString(),
                        o.has("repeats") ? o.get("repeats").getAsInt() : 1));
            }
            lastSeq = Math.max(lastSeq, seq);
            return out;
        }
    }
}
