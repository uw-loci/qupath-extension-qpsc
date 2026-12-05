package qupath.ext.qpsc.service.microscope;

import java.awt.geom.AffineTransform;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.acquisition.StagePositionManager;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.geometry.TransformationFunctions;
import qupath.ext.qpsc.model.StagePositionProvider;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.AcquisitionCommandBuilder;
import qupath.ext.qpsc.state.ObjectiveState;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.lib.objects.PathObject;

/**
 * Central controller for microscope operations, providing high-level methods
 * for stage control and coordinate transformation via socket communication only.
 *
 * <p>This controller acts as a facade for the microscope hardware, managing:
 * <ul>
 *   <li>Socket-based communication with the Python microscope server</li>
 *   <li>Coordinate transformations between QuPath and stage coordinates</li>
 *   <li>Stage movement and position queries</li>
 *   <li>Error handling and user notifications</li>
 * </ul>
 *
 * <p>The controller uses a singleton pattern to ensure a single connection
 * to the microscope server throughout the application lifecycle.</p>
 *
 * @author Mike Nelson
 * @since 2.0
 */
public class MicroscopeController implements StagePositionProvider {

    /**
     * The Live Viewer's streaming, as this class needs it around camera operations. The Live
     * Viewer registers it at startup, so this class does not depend on the UI.
     */
    public interface LiveStream {
        boolean isActive();

        /** @return true if streaming was running and is now stopped */
        boolean stop();

        void restart();
    }

    private static final LiveStream NO_LIVE_STREAM = new LiveStream() {
        @Override
        public boolean isActive() {
            return false;
        }

        @Override
        public boolean stop() {
            return false;
        }

        @Override
        public void restart() {}
    };

    private static volatile LiveStream liveStream = NO_LIVE_STREAM;

    /** Registers the Live Viewer's streaming controls; called once at startup. */
    public static void registerLiveStream(LiveStream stream) {
        liveStream = stream == null ? NO_LIVE_STREAM : stream;
    }

    private static final Logger logger = LoggerFactory.getLogger(MicroscopeController.class);

    /** Singleton instance */
    private static MicroscopeController instance;

    /** Socket client for server communication */
    private final MicroscopeSocketClient socketClient;

    /** Current affine transform for coordinate conversion (thread-safe read for worker threads). */
    private final AtomicReference<AffineTransform> currentTransform = new AtomicReference<>();

    /**
     * FX-observable mirror of {@link #currentTransform}. UI components (notably
     * {@link qupath.ext.qpsc.ui.liveviewer.StageControlPanel}'s Go to Centroid
     * button) listen here to re-evaluate alignment availability when the transform
     * is set externally by a workflow (e.g. {@link MicroscopeAlignmentWorkflow}).
     * Updates always fire on the JavaFX Application Thread.
     */
    private final ReadOnlyObjectWrapper<AffineTransform> currentTransformProperty = new ReadOnlyObjectWrapper<>();

    /**
     * What the light path is actually set to, as far as this process knows.
     *
     * <p>Every path that applies a channel reports here, so a UI never has to infer the
     * hardware state from its own last click. An acquisition ends with the last acquired
     * channel applied -- not whatever the operator previewed before starting -- so it
     * reports {@link ChannelHardwareState#unknown()} rather than letting the Camera tab
     * keep claiming the preview channel.
     */
    private final ReadOnlyObjectWrapper<ChannelHardwareState> channelHardwareStateProperty =
            new ReadOnlyObjectWrapper<>(ChannelHardwareState.unknown());

    /** Flag to block user-initiated stage movements during acquisition */
    private volatile boolean acquisitionActive = false;

    /** True while the server has paused for manual focus; see setManualFocusPending. */
    private volatile boolean manualFocusPending = false;

    /** Timestamp of last blocked-movement notification (for cooldown) */
    private volatile long lastBlockedNotificationTime = 0;

    private volatile long lastMoveFailureNotificationTime = 0;

    /** Minimum interval between "movement blocked" notifications to avoid spam */
    private static final long BLOCKED_NOTIFICATION_COOLDOWN_MS = 5000;

    /**
     * Private constructor for singleton pattern.
     * Initializes the socket connection to the microscope server.
     */
    private MicroscopeController() {
        // Get connection parameters from preferences
        String host = QPPreferenceDialog.getMicroscopeServerHost();
        int port = QPPreferenceDialog.getMicroscopeServerPort();
        boolean autoConnect = QPPreferenceDialog.getAutoConnectToServer();

        // Get advanced settings from persistent preferences
        int connectTimeout = PersistentPreferences.getSocketConnectionTimeoutMs();
        int readTimeout = PersistentPreferences.getSocketReadTimeoutMs();
        int maxReconnects = PersistentPreferences.getSocketMaxReconnectAttempts();
        long reconnectDelay = PersistentPreferences.getSocketReconnectDelayMs();
        long healthCheckInterval = PersistentPreferences.getSocketHealthCheckIntervalMs();

        // Initialize socket client with configuration from preferences
        this.socketClient = new MicroscopeSocketClient(
                host, port, connectTimeout, readTimeout, maxReconnects, reconnectDelay, healthCheckInterval);

        // Attempt initial connection if auto-connect is enabled
        if (autoConnect) {
            try {
                socketClient.connect();
                logger.info("Successfully connected to microscope server at {}:{}", host, port);
                PersistentPreferences.setSocketLastConnectionStatus("Connected");
                PersistentPreferences.setSocketLastConnectionTime(
                        new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date()));
            } catch (IOException e) {
                String errorMsg = e.getMessage();

                // Provide specific guidance based on error type
                if (errorMsg != null && errorMsg.contains("config file path not set")) {
                    logger.warn("Cannot connect: Microscope config file not set in preferences");
                    logger.warn("Go to Edit > Preferences > QPSC to set the configuration file path");
                    PersistentPreferences.setSocketLastConnectionStatus("Config Not Set - See Preferences");
                } else if (errorMsg != null && errorMsg.contains("connection blocked")) {
                    logger.warn("Cannot connect: Another QuPath instance is already connected to the server");
                    logger.warn("Only one connection allowed at a time for safety");
                    PersistentPreferences.setSocketLastConnectionStatus("Blocked - Another Connection Active");
                } else if (errorMsg != null && errorMsg.contains("Failed to load config")) {
                    logger.warn("Cannot connect: Server failed to load config - {}", errorMsg);
                    logger.warn("Check that the config file path is correct and file is valid");
                    PersistentPreferences.setSocketLastConnectionStatus("Config Load Failed");
                } else {
                    logger.warn("Failed to connect to microscope server on startup: {}", errorMsg);
                    logger.info("Will attempt to connect when first command is sent");
                    PersistentPreferences.setSocketLastConnectionStatus("Failed: " + errorMsg);
                }
            }
        }

        // Register shutdown hook to cleanly disconnect
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                socketClient.close();
            } catch (Exception e) {
                logger.debug("Error closing socket client during shutdown", e);
            }
        }));
    }

    /**
     * Gets the singleton instance of the MicroscopeController.
     *
     * @return The singleton instance
     */
    public static synchronized MicroscopeController getInstance() {
        if (instance == null) {
            instance = new MicroscopeController();
            // Wire up StagePositionManager so it can poll without a controller dependency
            StagePositionManager.getInstance().setPositionProvider(instance);
        }
        return instance;
    }

    // ==================== Acquisition Lock ====================

    /**
     * Sets whether an acquisition is currently active.
     * When active, user-initiated stage movements (Stage Map, Stage Control Panel,
     * keyboard controls) are blocked to prevent interference with tile acquisition.
     *
     * <p>Workflow-internal movements (WB workflows via socketClient directly,
     * server-side tile movements) are NOT affected because they bypass
     * MicroscopeController's move methods.
     *
     * @param active true to lock stage movements, false to unlock
     */
    public void setAcquisitionActive(boolean active) {
        if (this.acquisitionActive && !active) {
            lastAcquisitionEndMs = System.currentTimeMillis();
        }
        this.acquisitionActive = active;
        logger.info(
                "Acquisition lock {}",
                active ? "ENGAGED - user stage movements blocked" : "RELEASED - user stage movements allowed");
        // An acquisition drives the light path itself and ends on its last acquired
        // channel, so whatever a UI last showed as "active" is no longer true either
        // way round the lock.
        setChannelHardwareState(ChannelHardwareState.unknown());
    }

    private volatile long lastAcquisitionEndMs;

    /** When the last acquisition released the stage lock (epoch ms), or 0 if none has. */
    public long getLastAcquisitionEndMs() {
        return lastAcquisitionEndMs;
    }

    /**
     * What the light path is set to, as last reported by whoever applied a channel.
     *
     * @param channelId the applied channel, or null for "nothing applied"
     * @param known false when something changed the light path without saying what
     */
    public record ChannelHardwareState(String channelId, boolean known) {

        /** A named channel is applied. */
        public static ChannelHardwareState active(String channelId) {
            return new ChannelHardwareState(channelId, true);
        }

        /** Illumination is off; no channel is applied. */
        public static ChannelHardwareState none() {
            return new ChannelHardwareState(null, true);
        }

        /** Something changed the light path and did not say what it left behind. */
        public static ChannelHardwareState unknown() {
            return new ChannelHardwareState(null, false);
        }

        /** True when a UI may describe a specific channel as active. */
        public boolean hasChannel() {
            return known && channelId != null;
        }
    }

    /**
     * Report what the light path is now set to. Call this from every site that applies a
     * channel (preview radios, channel tests, acquisition boundaries) so displayed state
     * and hardware cannot drift apart.
     */
    public void setChannelHardwareState(ChannelHardwareState state) {
        ChannelHardwareState value = state == null ? ChannelHardwareState.unknown() : state;
        logger.debug("Channel hardware state: {}", value);
        Runnable mirror = () -> channelHardwareStateProperty.set(value);
        if (Platform.isFxApplicationThread()) {
            mirror.run();
        } else {
            Platform.runLater(mirror);
        }
    }

    /** Observable view of {@link #setChannelHardwareState}; updated on the FX thread. */
    public javafx.beans.property.ReadOnlyObjectProperty<ChannelHardwareState> channelHardwareStateProperty() {
        return channelHardwareStateProperty.getReadOnlyProperty();
    }

    /**
     * Checks whether an acquisition is currently active.
     *
     * @return true if acquisition is active and stage movements are blocked
     */
    public boolean isAcquisitionActive() {
        return acquisitionActive;
    }

    /**
     * Marks that the server has paused an acquisition to ask the user to focus manually.
     *
     * <p>Set around the manual-focus dialog. While it is true, Z movement from the Live
     * Viewer is permitted even though {@link #isAcquisitionActive()} is also true: the
     * dialog's whole purpose is to have the user set focus by hand, and blocking Z made
     * "Use current focus" impossible to act on. XY stays locked -- moving off the tile
     * would acquire the wrong field.
     */
    public void setManualFocusPending(boolean pending) {
        this.manualFocusPending = pending;
        logger.debug("Manual focus pending: {}", pending);
    }

    /** @return true while a manual-focus dialog is waiting on the user. */
    public boolean isManualFocusPending() {
        return manualFocusPending;
    }

    /**
     * Verifies the locally-cached {@link #acquisitionActive} flag against the
     * server's authoritative STATUS. If the server reports a non-running state
     * (IDLE / COMPLETED / CANCELLED / FAILED), the local flag is treated as
     * stale, cleared, and {@code false} is returned.
     *
     * <p>Used by the Stage Map (and any other UI gated on the flag) to
     * recover from rare cancellation paths where the local cleanup hook
     * doesn't fire (e.g. a synchronous exception thrown between
     * {@code setAcquisitionActive(true)} and the whenComplete registration).
     * Without this reconciliation, the user has no way to unstick the UI
     * short of restarting QuPath.
     *
     * <p>Performs a blocking socket call -- do NOT call this from the
     * JavaFX Application Thread. Callers should hop to a background
     * thread first.
     *
     * @return true if the server confirms an active acquisition; false if
     *         the local flag was stale (and has been cleared) or was already
     *         false to begin with.
     * @throws IOException if the STATUS query fails. Callers should
     *         conservatively treat this as "still active" rather than
     *         clearing the flag, since we cannot prove otherwise.
     */
    public boolean isAcquisitionReallyActive() throws IOException {
        if (!acquisitionActive) {
            return false;
        }
        qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.AcquisitionState state =
                socketClient.getAcquisitionStatus();
        boolean serverActive = state
                        == qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.AcquisitionState.RUNNING
                || state == qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.AcquisitionState.CANCELLING;
        if (!serverActive) {
            logger.warn(
                    "Local acquisitionActive flag was stale (server state={}); clearing -- "
                            + "this indicates a cleanup path missed clearing the flag.",
                    state);
            setAcquisitionActive(false);
        }
        return serverActive;
    }

    /**
     * Waits until the server reports no acquisition RUNNING or CANCELLING, or the time is up.
     *
     * <p>The server marks a socket busy the moment it admits an ACQUIRE and clears it only when
     * that acquisition's thread finishes -- including the retract and return move after the last
     * tile. A client that sends the next ACQUIRE, or moves the stage for an alignment check,
     * before then is either refused or is driving the stage under a thread still entitled to it.
     * This asks first.
     *
     * <p>Blocking socket calls -- never from the JavaFX thread.
     *
     * @param timeoutMs how long to wait before giving up
     * @return true when the server is idle; false when it was still busy at the deadline
     * @throws IOException if STATUS cannot be read at all
     */
    public boolean awaitServerIdle(long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        boolean waited = false;
        while (true) {
            var state = socketClient.getAcquisitionStatus();
            boolean busy = state == qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.AcquisitionState.RUNNING
                    || state == qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.AcquisitionState.CANCELLING;
            if (!busy) {
                if (waited) {
                    logger.info("Server is idle again (state={})", state);
                }
                return true;
            }
            if (System.currentTimeMillis() >= deadline) {
                logger.warn("Server still reports {} after {} ms; not proceeding", state, timeoutMs);
                return false;
            }
            if (!waited) {
                logger.info("Server reports {}; waiting up to {} s for it to finish", state, timeoutMs / 1000);
                waited = true;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for the server to be idle", e);
            }
        }
    }

    /**
     * Shows a failed stage move to the user, at most once per {@link #BLOCKED_NOTIFICATION_COOLDOWN_MS}.
     * The joystick sends a move every 150 ms, and while the server is down each one fails at once;
     * the failure is already logged by the caller.
     */
    private void notifyMoveFailure(String message) {
        long now = System.currentTimeMillis();
        if (now - lastMoveFailureNotificationTime > BLOCKED_NOTIFICATION_COOLDOWN_MS) {
            lastMoveFailureNotificationTime = now;
            // One key for every move failure: their messages differ, and they must not stack.
            UIFunctions.notifyUserOfError(message, "Stage Move Error", "stage-move-failure");
        }
    }

    /**
     * Checks whether user-initiated stage movement should be blocked.
     * If blocked, logs a warning and shows a throttled user notification.
     *
     * @param caller description of the movement source (for logging)
     * @return true if the movement is blocked, false if it may proceed
     */
    private boolean isMovementBlocked(String caller) {
        if (!acquisitionActive) {
            return false;
        }
        logger.debug("Stage movement blocked during acquisition (source: {})", caller);

        long now = System.currentTimeMillis();
        if (now - lastBlockedNotificationTime > BLOCKED_NOTIFICATION_COOLDOWN_MS) {
            lastBlockedNotificationTime = now;
            UIFunctions.notifyUserOfError("Stage movement is locked during acquisition.", "Movement Locked");
        }
        return true;
    }

    /**
     * Queries the microscope for its current X,Y stage position.
     *
     * @return A two-element array [x, y] in microns
     * @throws IOException if communication fails
     */
    @Override
    public double[] getStagePositionXY() throws IOException {
        try {
            double[] position = socketClient.getStageXY();
            logger.trace("Stage XY position: ({}, {})", position[0], position[1]);
            return position;
        } catch (IOException e) {
            // Debug-level: pollers call this at 2-5 Hz and already handle
            // IOException (stage managers swallow, StageMapWindow trips its
            // own disconnect threshold). WARN here just floods the log every
            // time aux socket contention triggers the reconnect cooldown.
            logger.debug("Failed to get stage XY position: {}", e.getMessage());
            throw new IOException("Failed to get stage XY position via socket", e);
        }
    }

    /**
     * Queries the microscope for its current Z stage position.
     *
     * @return The Z coordinate in microns
     * @throws IOException if communication fails
     */
    @Override
    public double getStagePositionZ() throws IOException {
        try {
            double z = socketClient.getStageZ();
            logger.trace("Stage Z position: {}", z);
            return z;
        } catch (IOException e) {
            logger.debug("Failed to get stage Z position: {}", e.getMessage());
            throw new IOException("Failed to get stage Z position via socket", e);
        }
    }

    @Override
    public boolean hasRotationStage() {
        try {
            MicroscopeConfigManager config = MicroscopeConfigManager.getInstanceIfAvailable();
            return config != null && config.hasRotationStage();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Queries the current rotation angle (in degrees) from the stage.
     *
     * @return The rotation angle in degrees
     * @throws IOException if communication fails
     */
    @Override
    public double getStagePositionR() throws IOException {
        try {
            double angle = socketClient.getStageR();
            logger.debug("Stage rotation angle: {} degrees", angle);
            return angle;
        } catch (IOException e) {
            logger.debug("Failed to get stage rotation angle: {}", e.getMessage());
            throw new IOException("Failed to get stage rotation angle via socket", e);
        }
    }

    // Remove the isWithinBoundsXY and isWithinBoundsZ methods entirely
    // Update the moveStageXY method:

    /**
     * Moves the stage in X,Y only. Z position is not affected.
     *
     * @param x Target X coordinate in microns
     * @param y Target Y coordinate in microns
     */
    public void moveStageXY(double x, double y) {
        if (isMovementBlocked("moveStageXY")) {
            return;
        }

        // Validate bounds using ConfigManager directly
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);

        if (!mgr.isWithinStageBounds(x, y)) {
            String which = mgr.describeStageBoundsViolation(x, y);
            UIFunctions.notifyUserOfError(
                    String.format(
                                    java.util.Locale.ROOT,
                                    "Target position (%.1f, %.1f) is outside the stage's travel limits",
                                    x,
                                    y)
                            + (which != null ? ": " + which : "")
                            + ".\n\nThese limits (stage.limits in "
                            + new java.io.File(configPath).getName()
                            + ") apply to every insert, and the microscope server refuses moves outside them"
                            + " too. If the stage can reach this point, the limit is out of date: a controller"
                            + " that re-zeros at power-off shifts every position measured before. Update them"
                            + " with Stage Map > Stage Limits...",
                    "Stage Limits Exceeded");
            return;
        }

        try {
            socketClient.moveStageXY(x, y);
            logger.info("Successfully moved stage to XY: ({}, {})", x, y);
        } catch (IOException e) {
            logger.error("Failed to move stage XY: {}", e.getMessage());
            notifyMoveFailure("Failed to move stage XY: " + e.getMessage());
        }
    }

    /**
     * Moves the stage in Z only.
     *
     * @param z Target Z coordinate in microns
     */
    public void moveStageZ(double z) {
        if (isMovementBlocked("moveStageZ")) {
            return;
        }

        // Validate bounds using ConfigManager directly
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);

        if (!mgr.isWithinStageBounds(z)) {
            UIFunctions.notifyUserOfError(
                    String.format("Target Z position %.2f is outside stage limits", z), "Stage Limits Exceeded");
            return;
        }
        String insertLimit = mgr.insertZLimitProblem(z, PersistentPreferences.getStageMapInsert());
        if (insertLimit != null) {
            UIFunctions.notifyUserOfError(insertLimit, "Insert Z Limit");
            return;
        }

        try {
            socketClient.moveStageZ(z);
            logger.info("Successfully moved stage to Z: {}", z);
        } catch (IOException e) {
            logger.error("Failed to move stage Z: {}", e.getMessage());
            notifyMoveFailure("Failed to move stage Z: " + e.getMessage());
        }
    }

    /**
     * Moves the stage in Z without waiting for the device to arrive. The stage
     * begins ramping toward the target immediately and the call returns at once.
     *
     * <p>Intended for interactive use such as the Live Viewer mouse-wheel Z
     * scroll, where re-targeting a stage mid-ramp is the desired behavior: each
     * fresh target simply redirects the in-flight ramp, so the stage tracks the
     * wheel continuously instead of teleporting. The caller is responsible for
     * polling {@link #getStageZFast()} if it needs to know when the stage has
     * arrived.
     *
     * @param z Target Z coordinate in microns
     * @throws IOException if communication fails
     */
    public void moveStageZNoWait(double z) throws IOException {
        if (isMovementBlocked("moveStageZNoWait")) {
            return;
        }

        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
        if (!mgr.isWithinStageBounds(z)) {
            // Callers (e.g. the Z-scroll handler) bounds-check before dispatch;
            // this is a defensive guard. Log rather than pop a dialog, since an
            // interactive handler could otherwise spam alerts.
            logger.warn("Skipping non-blocking Z move: target {} is outside stage limits", z);
            return;
        }
        String insertLimit = mgr.insertZLimitProblem(z, PersistentPreferences.getStageMapInsert());
        if (insertLimit != null) {
            logger.warn("Skipping non-blocking Z move: {}", insertLimit);
            return;
        }

        socketClient.moveStageZNoWait(z);
        logger.debug("Non-blocking Z move dispatched to: {}", z);
    }

    /**
     * Reads the current Z position only (fast, no X/Y read).
     *
     * @return Z position in microns
     * @throws IOException if communication fails
     */
    public double getStageZFast() throws IOException {
        return socketClient.getStageZFast();
    }

    /**
     * Rotates the stage to the given angle.
     *
     * @param angle The target rotation angle in ticks
     */
    public void moveStageR(double angle) {
        if (isMovementBlocked("moveStageR")) {
            return;
        }

        try {
            socketClient.moveStageR(angle);
            logger.info("Successfully rotated stage to {} ticks", angle);
        } catch (IOException e) {
            logger.error("Failed to rotate stage: {}", e.getMessage());
            notifyMoveFailure("Failed to rotate stage: " + e.getMessage());
        }
    }

    /**
     * Gets the underlying socket client for advanced operations.
     *
     * @return The socket client instance
     */
    public MicroscopeSocketClient getSocketClient() {
        return socketClient;
    }

    /**
     * Starts an acquisition workflow on the microscope.
     * Uses the builder pattern to support any combination of parameters
     * required by different microscope types and modalities.
     *
     * @param builder Pre-configured acquisition command builder
     * @throws IOException if communication fails
     */
    public void startAcquisition(AcquisitionCommandBuilder builder) throws IOException {
        try {
            socketClient.startAcquisition(builder);
            logger.info("Started acquisition workflow");
        } catch (IOException e) {
            logger.error("Failed to start acquisition: {}", e.getMessage());
            throw new IOException("Failed to start acquisition via socket", e);
        }
    }

    /**
     * Moves the microscope stage to the center of the given tile.
     *
     * @param tile The tile to move to
     */
    public void onMoveButtonClicked(PathObject tile) {
        if (currentTransform.get() == null) {
            UIFunctions.notifyUserOfError(
                    "No transformation set. Please run alignment workflow first.", "No Transform");
            return;
        }

        // Compute stage coordinates from QuPath coordinates
        double[] qpCoords = {tile.getROI().getCentroidX(), tile.getROI().getCentroidY()};
        double[] stageCoords = TransformationFunctions.transformQuPathFullResToStage(qpCoords, currentTransform.get());

        logger.info(
                "Moving to tile center - QuPath: ({}, {}) -> Stage: ({}, {})",
                qpCoords[0],
                qpCoords[1],
                stageCoords[0],
                stageCoords[1]);

        moveStageXY(stageCoords[0], stageCoords[1]);
    }

    /**
     * Sets the current affine transform for coordinate conversion. Mirrors the
     * value into {@link #currentTransformProperty} on the FX thread so observers
     * can react.
     *
     * @param transform The transform to use
     */
    public void setCurrentTransform(AffineTransform transform) {
        this.currentTransform.set(transform);
        logger.info("Updated current transform: {}", transform);
        Runnable mirror = () -> currentTransformProperty.set(transform);
        if (Platform.isFxApplicationThread()) {
            mirror.run();
        } else {
            Platform.runLater(mirror);
        }
    }

    /**
     * Gets the current affine transform.
     *
     * @return The current transform, or null if none set
     */
    public AffineTransform getCurrentTransform() {
        return this.currentTransform.get();
    }

    /**
     * Returns the FX-observable property mirroring {@link #getCurrentTransform()}.
     * UI components that need to react to alignment changes (e.g. enabling the
     * Go to Centroid button after a microscope alignment workflow saves a new
     * transform) should add a listener here rather than polling.
     */
    public ReadOnlyObjectProperty<AffineTransform> currentTransformProperty() {
        return currentTransformProperty.getReadOnlyProperty();
    }
    /**
     * Gets the current camera field of view in microns.
     * This queries the microscope server for the actual FOV dimensions,
     * which accounts for the current objective and camera configuration.
     *
     * @return Array containing [width, height] in microns
     * @throws IOException if communication fails
     */
    public double[] getCameraFOV() throws IOException {
        double[] fov = null;
        try {
            fov = socketClient.getCameraFOV();
        } catch (IOException e) {
            logger.warn("GETFOV socket query failed ({}); falling back to config", e.getMessage());
        }
        if (fov != null && fov.length >= 2 && fov[0] > 0 && fov[1] > 0) {
            logger.info("Camera FOV: {} x {} microns", fov[0], fov[1]);
            return fov;
        }

        // The server returned a non-physical FOV (0 or negative). On OWS3 this
        // happens when Micro-Manager has no pixel-size calibration preset bound
        // to the active objective/detector: core.getPixelSizeUm() returns 0, so
        // GETFOV reports width*0 = 0 x 0. Rather than propagate a zero FOV (which
        // silently breaks FOV-relative stepping, click-to-center, and half-FOV
        // propagation offsets), fall back to the config, which is authoritative.
        if (fov != null) {
            logger.warn(
                    "Server reported a non-physical camera FOV ({} x {}); falling back to config. "
                            + "Check the Micro-Manager pixel-size calibration for the active objective.",
                    fov[0],
                    fov[1]);
        }
        String objective = ObjectiveState.getInstance().getObjective();
        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);
        String detector = mgr.getActiveDetector();
        if (objective != null && !objective.isBlank() && detector != null && !detector.isBlank()) {
            // modality is used only for logging inside getCameraFOVFromConfig.
            String modality = mgr.getString("microscope", "modality");
            return getCameraFOVFromConfig(modality != null ? modality : "", objective, detector);
        }
        throw new IOException("Camera FOV unavailable: the server returned a non-physical value and "
                + "the active objective/detector could not be resolved for a config fallback");
    }

    /**
     * Calculates camera field of view using explicit hardware configuration.
     * This method is preferred when the objective and detector are already known
     * (e.g., from sample setup), as it avoids ambiguity from multiple matching profiles.
     *
     * @param modality The imaging modality (e.g., "bf_10x", "ppm_20x")
     * @param objectiveId The objective identifier from configuration
     * @param detectorId The detector identifier from configuration
     * @return Array containing [width, height] in microns
     * @throws IOException if configuration is missing or invalid
     */
    public double[] getCameraFOVFromConfig(String modality, String objectiveId, String detectorId) throws IOException {
        logger.info("Calculating camera FOV from config with explicit hardware");
        logger.info("  Modality: {}, Objective: {}, Detector: {}", modality, objectiveId, detectorId);

        String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(configPath);

        // Handle indexed modality names (e.g., "bf_10x_1" -> "bf_10x")
        String baseModality = modality;
        if (baseModality.matches(".*_\\d+$")) {
            baseModality = baseModality.substring(0, baseModality.lastIndexOf('_'));
        }

        // Get pixel size using the explicit hardware configuration
        double pixelSize = mgr.getPixelSize(objectiveId, detectorId);
        if (pixelSize <= 0) {
            throw new IOException(String.format(
                    "Invalid pixel size (%.4f) for modality '%s' with objective '%s' and detector '%s'",
                    pixelSize, baseModality, objectiveId, detectorId));
        }

        // Get detector dimensions
        int[] dimensions = mgr.getDetectorDimensions(detectorId);
        if (dimensions == null) {
            throw new IOException(String.format("No detector dimensions found for detector '%s'", detectorId));
        }

        double fovWidth = dimensions[0] * pixelSize;
        double fovHeight = dimensions[1] * pixelSize;

        logger.info("CRITICAL FOV CALCULATION (explicit hardware):");
        logger.info("  Pixel size from config: {} um/pixel", pixelSize);
        logger.info("  Detector dimensions: {}x{} pixels", dimensions[0], dimensions[1]);
        logger.info("  Calculated FOV: {} x {} um", fovWidth, fovHeight);
        logger.info("  FOV calculation: {}px * {}um/px = {}um width", dimensions[0], pixelSize, fovWidth);

        return new double[] {fovWidth, fovHeight};
    }

    /**
     * Checks if any connection to the microscope server is active.
     *
     * <p>Returns true if either the primary socket (used for acquisition commands,
     * config, etc.) or the auxiliary socket (used for Live Viewer, stage control,
     * frame polling) is connected. This reflects whether the server is reachable --
     * if only the auxiliary is connected, the primary will auto-reconnect via
     * {@code ensureConnected()} when the next command is sent.
     *
     * @return true if either primary or auxiliary socket is connected
     */
    @Override
    public boolean isConnected() {
        return socketClient.isConnected() || socketClient.isAuxConnected();
    }

    /**
     * Checks if the primary socket is connected.
     *
     * <p>The primary socket handles acquisition commands, configuration,
     * and other long-running operations.
     *
     * @return true if primary socket is connected
     */
    public boolean isPrimaryConnected() {
        return socketClient.isConnected();
    }

    /**
     * Checks if the auxiliary socket is connected.
     *
     * <p>The auxiliary socket handles Live Viewer frames, stage control,
     * and other real-time operations that must not be blocked by
     * long-running commands on the primary socket.
     *
     * @return true if auxiliary socket is connected
     */
    public boolean isAuxConnected() {
        return socketClient.isAuxConnected();
    }

    /**
     * Manually connects the primary socket to the microscope server.
     *
     * @apiNote UI/workflow code should prefer {@link #userTriggeredConnect()},
     *     which also clears the server-unresponsive latch. This method is kept
     *     for the auto-connect path at startup and for the internal
     *     auto-retry loop (which must NOT clear the latch -- that is the
     *     reconnect-storm suppression the latch exists for).
     * @throws IOException if connection fails
     */
    public void connect() throws IOException {
        socketClient.connect();
    }

    /**
     * User-initiated connection attempt. Clears the server-unresponsive latch
     * before connecting, since by definition any explicit user action
     * ("Reconnect", "Connect", opening a new workflow) is a fresh shot.
     * Internal auto-retry paths must keep using {@link #connect()} so the
     * latch retains its reconnect-storm suppression role.
     *
     * @throws IOException if connection fails
     */
    public void userTriggeredConnect() throws IOException {
        socketClient.clearServerUnresponsiveSuspended();
        socketClient.connect();
    }

    /**
     * Manually disconnects from the microscope server.
     * Closes both primary and auxiliary sockets.
     */
    public void disconnect() {
        socketClient.disconnect();
    }

    /**
     * Disconnects only the primary socket.
     * Leaves the auxiliary socket (Live Viewer, stage control) intact.
     */
    public void disconnectPrimary() {
        socketClient.disconnectPrimary();
    }

    /**
     * Tells the Python server to re-read YAML config files from disk.
     * Call after calibration workflows that write to the YAML.
     *
     * @throws IOException if communication fails
     */
    public void sendReconfig() throws IOException {
        socketClient.sendReconfig();
    }

    // ==================== Camera Control Methods ====================

    /** Which part of the microscope is not answering; empty from a server older than HWSTAT. */
    public java.util.Optional<com.google.gson.JsonObject> getHardwareStatus() throws IOException {
        return socketClient.getHardwareStatus();
    }

    /**
     * Gets the current camera name from the microscope.
     *
     * @return Camera name (e.g., "JAICamera", "MicroPublisher")
     * @throws IOException if communication fails
     */
    public String getCameraName() throws IOException {
        try {
            return socketClient.getCameraName();
        } catch (IOException e) {
            logger.error("Failed to get camera name: {}", e.getMessage());
            throw new IOException("Failed to get camera name via socket", e);
        }
    }

    /**
     * Gets the current camera mode (individual vs unified exposure/gain).
     *
     * @return CameraModeResult with mode flags
     * @throws IOException if communication fails
     */
    public MicroscopeSocketClient.CameraModeResult getCameraMode() throws IOException {
        try {
            return socketClient.getCameraMode();
        } catch (IOException e) {
            logger.error("Failed to get camera mode: {}", e.getMessage());
            throw new IOException("Failed to get camera mode via socket", e);
        }
    }

    /**
     * Sets the camera exposure mode (individual vs unified).
     * Gain mode is always unified; R/B analog gains are adjusted separately.
     *
     * @param exposureIndividual True to enable per-channel exposure control
     * @throws IOException if communication fails or camera doesn't support individual mode
     */
    public void setCameraMode(boolean exposureIndividual) throws IOException {
        try {
            socketClient.setCameraMode(exposureIndividual);
            logger.info("Set camera mode: exposure_individual={}, gain=unified", exposureIndividual);
        } catch (IOException e) {
            logger.error("Failed to set camera mode: {}", e.getMessage());
            throw new IOException("Failed to set camera mode via socket", e);
        }
    }

    /**
     * Gets current exposure values from the camera.
     *
     * @return ExposuresResult with exposure values in ms
     * @throws IOException if communication fails
     */
    public MicroscopeSocketClient.ExposuresResult getExposures() throws IOException {
        try {
            return socketClient.getExposures();
        } catch (IOException e) {
            logger.error("Failed to get exposures: {}", e.getMessage());
            throw new IOException("Failed to get exposures via socket", e);
        }
    }

    /**
     * Sets exposure values on the camera.
     *
     * @param exposures Array of exposure values in ms. Length 1 for unified, 3 for per-channel (R, G, B)
     * @throws IOException if communication fails
     */
    public void setExposures(float[] exposures) throws IOException {
        try {
            socketClient.setExposures(exposures);
            logger.info("Set exposures: {}", java.util.Arrays.toString(exposures));
        } catch (IOException e) {
            logger.error("Failed to set exposures: {}", e.getMessage());
            throw new IOException("Failed to set exposures via socket", e);
        }
    }

    /**
     * Gets current gain values from the camera.
     *
     * @return GainsResult with gain values
     * @throws IOException if communication fails
     */
    public MicroscopeSocketClient.GainsResult getGains() throws IOException {
        try {
            return socketClient.getGains();
        } catch (IOException e) {
            logger.error("Failed to get gains: {}", e.getMessage());
            throw new IOException("Failed to get gains via socket", e);
        }
    }

    /**
     * Sets gain values on the camera.
     *
     * @param gains Array of gain values. Length 1 for unified gain only,
     *              or length 3 for [unified_gain, analog_red, analog_blue]
     * @throws IOException if communication fails
     */
    public void setGains(float[] gains) throws IOException {
        try {
            socketClient.setGains(gains);
            logger.info("Set gains: {}", java.util.Arrays.toString(gains));
        } catch (IOException e) {
            logger.error("Failed to set gains: {}", e.getMessage());
            throw new IOException("Failed to set gains via socket", e);
        }
    }

    /**
     * Applies camera settings for a specific PPM angle.
     * This sets the exposure and gain values from the calibration profile
     * AND moves the rotation stage to the specified angle.
     *
     * @param angleName The angle name (e.g., "uncrossed", "crossed", "positive", "negative")
     * @param exposures Per-channel exposures [R, G, B] in ms
     * @param gains Gain values: length 1 for unified only, or length 3 for [unified, analog_red, analog_blue]
     * @param rotationDegrees The rotation angle in degrees to move to
     * @throws IOException if communication fails
     */
    public void applyCameraSettingsForAngle(String angleName, float[] exposures, float[] gains, double rotationDeg)
            throws IOException {
        logger.info("Applying camera settings for angle '{}' at {} degrees", angleName, rotationDeg);

        boolean exposureIndividual = (exposures.length == 3);

        // Run rotation and camera settings in parallel -- they are independent
        // hardware components. Camera settings use the aux socket, rotation
        // uses the main socket, so they don't contend.
        var rotationFuture = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                socketClient.moveStageR(rotationDeg);
                logger.info("Moved rotation stage to {} degrees", rotationDeg);
            } catch (IOException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        });

        var cameraFuture = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                socketClient.setCameraSettings(exposureIndividual, exposures, gains);
                logger.info(
                        "Camera settings applied for '{}': mode={}, exp={}, gains={}",
                        angleName,
                        exposureIndividual ? "individual" : "unified",
                        java.util.Arrays.toString(exposures),
                        java.util.Arrays.toString(gains));
            } catch (IOException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        });

        // Wait for both to complete
        try {
            java.util.concurrent.CompletableFuture.allOf(rotationFuture, cameraFuture)
                    .join();
        } catch (java.util.concurrent.CompletionException e) {
            Throwable cause = e.getCause();
            throw new IOException("Failed to apply settings for " + angleName + ": " + cause.getMessage(), cause);
        }
    }

    // ==================== White Balance Mode Control ====================

    // NOTE: setWhiteBalanceMode() was removed -- JAI hardware AWB cannot be
    // reliably controlled through Pycromanager. Camera AWB must be set manually
    // in MicroManager's Device Property Browser.

    // ==================== Noise Measurement Methods ====================

    /**
     * Gets per-channel noise statistics from multi-frame temporal analysis.
     *
     * @param numFrames Number of frames to capture (1-255)
     * @return NoiseResult with per-channel mean, stddev, and SNR
     * @throws IOException if communication fails
     */
    public MicroscopeSocketClient.NoiseResult getNoise(int numFrames) throws IOException {
        try {
            return socketClient.getNoise(numFrames);
        } catch (IOException e) {
            logger.error("Failed to get noise stats: {}", e.getMessage());
            throw new IOException("Failed to get noise stats via socket", e);
        }
    }

    // ==================== Live Mode Control Methods ====================

    /**
     * Checks if live mode is currently running on the microscope.
     *
     * @return true if live mode is active, false otherwise
     * @throws IOException if communication fails
     */
    public boolean isLiveModeRunning() throws IOException {
        try {
            return socketClient.isLiveModeRunning();
        } catch (IOException e) {
            logger.error("Failed to check live mode status: {}", e.getMessage());
            throw new IOException("Failed to check live mode status via socket", e);
        }
    }

    /**
     * Sets live mode on or off.
     *
     * @param enable true to enable live mode, false to disable
     * @throws IOException if communication fails or studio is not available
     */
    public void setLiveMode(boolean enable) throws IOException {
        try {
            socketClient.setLiveMode(enable);
            logger.info("Live mode set to: {}", enable ? "ON" : "OFF");
        } catch (IOException e) {
            logger.error("Failed to set live mode: {}", e.getMessage());
            throw new IOException("Failed to set live mode via socket", e);
        }
    }

    /**
     * Gets the latest frame from MM's circular buffer for live viewing.
     * Requires continuous acquisition to be running (via startContinuousAcquisition).
     *
     * @return FrameData record, or null if no frame is available
     * @throws IOException if communication fails
     */
    public qupath.ext.qpsc.service.microscope.FrameData getFrame() throws IOException {
        return socketClient.getFrame();
    }

    /**
     * Starts continuous sequence acquisition at the MM Core level.
     * This bypasses MM's studio/live window -- the camera fills the circular
     * buffer at its native frame rate without any MM UI involvement.
     *
     * @throws IOException if communication fails
     */
    public void startContinuousAcquisition() throws IOException {
        socketClient.startContinuousAcquisition();
    }

    /**
     * Stops continuous sequence acquisition at the MM Core level.
     *
     * @throws IOException if communication fails
     */
    public void stopContinuousAcquisition() throws IOException {
        socketClient.stopContinuousAcquisition();
    }

    /**
     * Wraps a camera operation with live mode stop/restart handling.
     *
     * <p>If live mode is running, it will be stopped before the operation executes
     * and restored afterward. This is required for JAI camera property changes
     * (e.g., ExposureIsIndividual, GainIsIndividual) that cannot be modified
     * during live streaming (error 11018).
     *
     * @param operation The camera operation to execute
     * @throws IOException if the operation itself fails
     */
    public void withLiveModeHandling(IORunnable operation) throws IOException {
        boolean qpscWasStreaming = false;
        boolean mmWasLive = false;

        // --- Stop all live sources before the operation ---
        // 1. QPSC Live Viewer (core-level continuous acquisition)
        if (liveStream.isActive()) {
            qpscWasStreaming = liveStream.stop();
            logger.info("QPSC Live Viewer streaming stopped for camera operation");
        }

        // 2. MM Studio live mode
        try {
            mmWasLive = isLiveModeRunning();
            if (mmWasLive) {
                logger.info("MM live mode is running - turning off for camera operation");
                setLiveMode(false);
            }
        } catch (IOException e) {
            logger.warn("Could not check/set MM live mode: {} - proceeding", e.getMessage());
        }

        // Give camera hardware time to fully release after stopping
        if (qpscWasStreaming || mmWasLive) {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            // Verify live mode is actually off
            try {
                if (isLiveModeRunning()) {
                    logger.warn("Live mode still reported as ON after stop - waiting additional 200ms");
                    Thread.sleep(200);
                }
            } catch (IOException e) {
                logger.debug("Could not verify live mode status: {}", e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        try {
            operation.run();
        } finally {
            // --- Restore live sources after the operation ---
            if (mmWasLive) {
                try {
                    Thread.sleep(100);
                    setLiveMode(true);
                    logger.info("MM live mode restored after camera operation");
                } catch (IOException | InterruptedException e) {
                    logger.warn("Could not restore MM live mode: {}", e.getMessage());
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            if (qpscWasStreaming) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                liveStream.restart();
                logger.info("QPSC Live Viewer streaming restored after camera operation");
            }
        }
    }

    /**
     * Functional interface for IO operations that may throw IOException.
     * Used with {@link #withLiveModeHandling(IORunnable)} to wrap camera
     * operations that require live mode to be stopped.
     */
    @FunctionalInterface
    public interface IORunnable {
        void run() throws IOException;
    }

    // ==================== Unified Live Viewing Control ====================

    /**
     * Stops all live viewing modes (both MM studio live mode and QPSC Live Viewer).
     * This should be called before any operation that requires exclusive camera access,
     * such as white balance calibration, acquisition workflows, etc.
     *
     * <p>This method:
     * <ul>
     *   <li>Stops QPSC Live Viewer streaming (window stays open for user)</li>
     *   <li>Stops MM's studio live mode if running</li>
     * </ul>
     *
     * @return A LiveViewState record containing the previous state, which can be passed
     *         to {@link #restoreLiveViewState(LiveViewState)} to restore the state after
     *         the operation completes.
     */
    public LiveViewState stopAllLiveViewing() {
        boolean qpscLiveViewerWasStreaming = false;
        boolean mmLiveModeWasRunning = false;

        // Stop QPSC Live Viewer streaming (window stays open)
        if (liveStream.isActive()) {
            qpscLiveViewerWasStreaming = liveStream.stop();
            logger.info("Stopped QPSC Live Viewer streaming for exclusive camera access");
            // Give it a moment to fully stop
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // Stop MM studio live mode
        try {
            mmLiveModeWasRunning = isLiveModeRunning();
            if (mmLiveModeWasRunning) {
                logger.info("Stopping MM live mode for exclusive camera access");
                setLiveMode(false);
                Thread.sleep(100);
            }
        } catch (IOException e) {
            logger.warn("Could not check/stop MM live mode: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        logger.info(
                "All live viewing stopped - QPSC was streaming: {}, MM was running: {}",
                qpscLiveViewerWasStreaming,
                mmLiveModeWasRunning);

        return new LiveViewState(qpscLiveViewerWasStreaming, mmLiveModeWasRunning);
    }

    /**
     * Restores live viewing modes to a saved state.
     *
     * @param state The state returned by {@link #stopAllLiveViewing()}
     */
    public void restoreLiveViewState(LiveViewState state) {
        if (state == null) {
            return;
        }

        // Restore MM studio live mode first (faster to start)
        if (state.mmLiveModeWasRunning()) {
            try {
                setLiveMode(true);
                logger.info("Restored MM live mode");
            } catch (IOException e) {
                logger.warn("Could not restore MM live mode: {}", e.getMessage());
            }
        }

        // Restart QPSC Live Viewer streaming (window was kept open)
        if (state.qpscLiveViewerWasStreaming()) {
            logger.info("Restarting QPSC Live Viewer streaming");
            liveStream.restart();
        }
    }

    /**
     * Wraps a camera operation with unified live viewing stop/restart handling.
     *
     * <p>This method stops ALL live viewing (both MM studio live mode and QPSC Live Viewer)
     * before the operation, and restores the previous state afterward. This is more
     * comprehensive than {@link #withLiveModeHandling(IORunnable)} which only handles
     * MM's studio live mode.
     *
     * <p>Use this method for operations that require exclusive camera access, such as:
     * <ul>
     *   <li>White balance calibration</li>
     *   <li>Camera property changes that can't be made during streaming</li>
     *   <li>Acquisition workflows</li>
     * </ul>
     *
     * @param operation The camera operation to execute
     * @throws IOException if the operation itself fails
     */
    public void withAllLiveViewingOff(IORunnable operation) throws IOException {
        LiveViewState previousState = stopAllLiveViewing();

        try {
            operation.run();
        } finally {
            restoreLiveViewState(previousState);
        }
    }

    /**
     * Record to store the state of live viewing modes before they were stopped.
     *
     * @param qpscLiveViewerWasStreaming True if the QPSC Live Viewer was actively streaming
     * @param mmLiveModeWasRunning True if MM's studio live mode was running
     */
    public record LiveViewState(boolean qpscLiveViewerWasStreaming, boolean mmLiveModeWasRunning) {}
}
