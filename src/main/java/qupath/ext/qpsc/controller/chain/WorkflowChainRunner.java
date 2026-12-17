package qupath.ext.qpsc.controller.chain;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.controller.workflow.AcquisitionManager;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.ManualFocusHandler;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient.AcquisitionState;
import qupath.ext.qpsc.service.microscope.MountedHardware;
import qupath.ext.qpsc.ui.components.WorkflowDialogs;
import qupath.ext.qpsc.utilities.MinorFunctions;

/**
 * Runs saved workflow steps one after another, each starting when the server reports the
 * previous one COMPLETED. Every step is checked before anything is sent; a failed or canceled
 * step stops the chain, and later steps are not run.
 *
 * <p>Each step is acquired into a new scan-type folder (the next free index for its sample),
 * holding the saved TileConfiguration.txt and acquisition_info.txt, so earlier runs of the same
 * step are left alone. The saved command is sent with only its {@code --scan-type} changed.
 *
 * <p>Each completed step is stitched and added to the open project in the background, one at a
 * time in step order, while the next step acquires, by the acquisition's own stitching
 * ({@link ChainStitcher}). After a successful stitch the step's tiles are deleted, zipped or kept as the tile
 * handling preference says. The chain reports finished once every stitch has ended.
 */
public final class WorkflowChainRunner {

    private static final Logger logger = LoggerFactory.getLogger(WorkflowChainRunner.class);

    /** How long to wait for the server to finish a previous acquisition before refusing. */
    private static final long SERVER_IDLE_WAIT_MS = 60_000;

    /** What the window shows while a chain runs. */
    public interface Listener {
        /** A step started; {@code folder} is where it acquires. */
        void stepStarted(int index, String folder);

        /** Progress of the running step. */
        void stepProgress(int index, int current, int total);

        /** A step ended; {@code ok} false means the chain stops. */
        void stepFinished(int index, boolean ok, String message);

        /** A completed step's stitching started. */
        default void stitchStarted(int index) {}

        /** A step's stitching ended; {@code error} is null when it stitched and was imported. */
        default void stitchFinished(int index, String error) {}

        /** The chain ended: the last step, or the first that did not complete, and every stitch. */
        void chainFinished(boolean allOk, String message);
    }

    private final AtomicBoolean stopRequested = new AtomicBoolean(false);

    /** Asks the running step to stop (sends CANCEL) and the chain not to start another. */
    public void requestStop() {
        if (stopRequested.compareAndSet(false, true)) {
            logger.info("Workflow chain: stop requested");
            AcquisitionManager.sendCancelOnWorker();
        }
    }

    /**
     * Checks every step against the microscope as it is now. Nothing is sent by this.
     *
     * @return one line per problem; empty when every step can run
     */
    public static List<String> check(List<WorkflowStep> steps) {
        List<String> problems = new ArrayList<>();
        String currentConfig = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        Optional<MicroscopeConfigManager.HardwareSelection> mounted = MountedHardware.detect();
        MicroscopeController mc = MicroscopeController.getInstance();
        if (mc == null || !mc.isConnected()) {
            problems.add("The microscope server is not connected.");
        }
        for (int i = 0; i < steps.size(); i++) {
            WorkflowStep s = steps.get(i);
            String p = "Step " + (i + 1) + " (" + s.name() + "): ";
            if (s.command() == null || s.command().isBlank()) {
                problems.add(p + "the saved command is empty.");
            }
            if (s.tileConfiguration() == null || s.tileConfiguration().isBlank()) {
                problems.add(p + "no tile positions were saved.");
            }
            if (!samePath(s.microscopeConfig(), currentConfig)) {
                problems.add(p + "saved with microscope config " + s.microscopeConfig() + ", but QPSC is using "
                        + currentConfig + ".");
            }
            if (mounted.isEmpty()) {
                problems.add(p + "the microscope cannot say which objective and camera are mounted, "
                        + "so the step cannot be checked against them.");
            } else {
                if (!mounted.get().objectiveId().equals(s.objective())) {
                    problems.add(p + "set up for objective " + s.objective() + ", but "
                            + mounted.get().objectiveId() + " is mounted.");
                }
                if (s.detector() != null && !mounted.get().detectorId().equals(s.detector())) {
                    problems.add(p + "set up for camera " + s.detector() + ", but "
                            + mounted.get().detectorId() + " is in use.");
                }
            }
            if (s.backgroundFolder() != null && !Files.isDirectory(Path.of(s.backgroundFolder()))) {
                problems.add(p + "its background folder no longer exists: " + s.backgroundFolder());
            }
            if (s.projectsFolder() == null || !Files.isDirectory(Path.of(s.projectsFolder(), s.sample()))) {
                problems.add(p + "its sample folder does not exist: "
                        + Path.of(String.valueOf(s.projectsFolder()), String.valueOf(s.sample())));
            }
        }
        return problems;
    }

    /**
     * Runs the steps in order on the calling thread (not the FX thread). Checks them all first
     * and runs none if any check fails.
     */
    public void run(List<WorkflowStep> steps, Listener listener) {
        List<String> problems = check(steps);
        if (!problems.isEmpty()) {
            String msg = "Nothing was sent:\n" + String.join("\n", problems);
            logger.warn("Workflow chain refused. {}", msg);
            listener.chainFinished(false, msg);
            return;
        }
        java.util.concurrent.ExecutorService stitcher = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "WorkflowChain-Stitch");
            t.setDaemon(true);
            return t;
        });
        List<java.util.concurrent.Future<String>> stitches = new ArrayList<>();
        String acquireOutcome = null;
        int completed = 0;
        MicroscopeController mc = MicroscopeController.getInstance();
        mc.setAcquisitionActive(true);
        MicroscopeController.LiveViewState liveState = mc.stopAllLiveViewing();
        try {
            for (int i = 0; i < steps.size(); i++) {
                if (stopRequested.get()) {
                    acquireOutcome = "Stopped before step " + (i + 1) + ".";
                    break;
                }
                String[] folder = new String[1];
                String outcome = runStep(i, steps.get(i), listener, folder);
                if (outcome != null) {
                    listener.stepFinished(i, false, outcome);
                    acquireOutcome = "Step " + (i + 1) + " did not complete: " + outcome
                            + "\nLater steps were not run. The stage and hardware are left where that step stopped.";
                    break;
                }
                listener.stepFinished(i, true, "Completed");
                completed++;
                int index = i;
                String scanTypeDir = folder[0];
                WorkflowStep step = steps.get(i);
                String scanType = Path.of(scanTypeDir).getFileName().toString();
                stitches.add(stitcher.submit(() -> {
                    listener.stitchStarted(index);
                    String error = stitchThenCleanUp(
                            () -> ChainStitcher.stitch(step, scanType),
                            () -> qupath.ext.qpsc.controller.workflow.TileCleanupHelper.performCleanup(scanTypeDir),
                            index + 1);
                    listener.stitchFinished(index, error);
                    return error;
                }));
            }
        } finally {
            mc.restoreLiveViewState(liveState);
            mc.setAcquisitionActive(false);
            stitcher.shutdown();
        }
        int stitchFailures = 0;
        for (java.util.concurrent.Future<String> f : stitches) {
            try {
                if (f.get() != null) {
                    stitchFailures++;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stitchFailures++;
            } catch (java.util.concurrent.ExecutionException e) {
                stitchFailures++;
            }
        }
        String stitchText = stitches.isEmpty()
                ? ""
                : stitchFailures == 0
                        ? " All " + stitches.size() + " stitched and added to the project."
                        : " " + stitchFailures + " of " + stitches.size()
                                + " did not stitch; use Re-stitch on their folders.";
        if (acquireOutcome != null) {
            listener.chainFinished(false, acquireOutcome + "\n" + completed + " step(s) completed." + stitchText);
        } else {
            listener.chainFinished(stitchFailures == 0, "All " + steps.size() + " steps completed." + stitchText);
        }
    }

    /**
     * Whether a saved acquisition command asks for raw tiles.
     *
     * @param command the step's socket message
     * @param modality the step's base modality; may be null
     */
    static boolean savesRawTiles(String command, String modality) {
        boolean none = command != null
                && java.util.regex.Pattern.compile("(^|\\s)--bg-method\\s+"
                                + qupath.ext.qpsc.service.AcquisitionCommandBuilder.BACKGROUND_METHOD_NONE
                                + "(\\s|$)")
                        .matcher(command)
                        .find();
        return none
                && (modality == null
                        || !qupath.ext.qpsc.modality.ModalityRegistry.getHandler(modality)
                                .reconstructsFromBackground());
    }

    /**
     * Runs one step; returns null when it completed, otherwise why not.
     *
     * @param folderOut receives the step's new scan-type folder in element 0
     */
    private String runStep(int index, WorkflowStep step, Listener listener, String[] folderOut) {
        String scanType;
        try {
            scanType = prepareFolder(step);
        } catch (IOException | RuntimeException e) {
            logger.error("Workflow step {}: could not prepare its folder", index + 1, e);
            return "could not prepare its folder: " + e.getMessage();
        }
        String folder = Path.of(step.projectsFolder(), step.sample(), scanType).toString();
        folderOut[0] = folder;
        listener.stepStarted(index, folder);
        String command = step.commandForScanType(scanType);
        MinorFunctions.saveAcquisitionCommand(command, step.projectsFolder(), step.sample(), scanType, step.region());
        logger.info("Workflow step {} ({}): acquiring into {}", index + 1, step.name(), folder);
        if (savesRawTiles(command, step.modality())) {
            logger.warn(
                    "Workflow step {} ({}): background correction method is 'none'; its tiles are saved RAW,"
                            + " with no flat-field correction",
                    index + 1,
                    step.name());
        }
        try {
            MicroscopeController mc = MicroscopeController.getInstance();
            if (!mc.awaitServerIdle(SERVER_IDLE_WAIT_MS)) {
                return "the microscope server was still busy with a previous acquisition after "
                        + SERVER_IDLE_WAIT_MS / 1000 + " s";
            }
            if (stopRequested.get()) {
                return "stopped before it was sent";
            }
            MicroscopeSocketClient client = mc.getSocketClient();
            client.startAcquisition(command);
            String tileDir = Path.of(folder, step.region()).toString();
            int[] lastShown = {0};
            AcquisitionState end = client.monitorAcquisition(
                    progress -> {
                        listener.stepProgress(index, progress.current, progress.total);
                        // The newest tile in the Live Viewer when its Show Tiles box is ticked,
                        // as a normal acquisition does.
                        if (qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow.isShowTilesEnabled()
                                && progress.current > lastShown[0]) {
                            lastShown[0] = progress.current;
                            qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow.scanAndShowLatestTile(tileDir);
                        }
                    },
                    retries -> ManualFocusHandler.handle(
                            client, retries, null, null, WorkflowDialogs::showManualFocusDialog),
                    error -> answerOnFxThread(
                            () -> AcquisitionManager.showHardwareErrorDialog(error, null),
                            client::acknowledgeHardwareError),
                    warning -> logger.warn("Workflow step {}: {}", index + 1, warning),
                    saturation -> answerOnFxThread(
                            () -> AcquisitionManager.showSaturationDecisionDialog(saturation, null),
                            client::acknowledgeSaturation),
                    notice -> logger.info("Workflow step {}: {}", index + 1, notice),
                    500,
                    300_000);
            logger.info("Workflow step {} ended: {}", index + 1, end);
            if (end == AcquisitionState.COMPLETED) {
                return null;
            }
            if (end == AcquisitionState.CANCELLED || stopRequested.get()) {
                return "canceled";
            }
            String why = client.getLastFailureMessage();
            return "the server reported " + end + (why != null ? ": " + why : "");
        } catch (IOException e) {
            logger.error("Workflow step {} failed", index + 1, e);
            return e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    /**
     * Creates the step's new scan-type folder and region folder, and writes the saved
     * TileConfiguration.txt and acquisition_info.txt into it.
     *
     * @return the new scan-type folder name
     */
    static String prepareFolder(WorkflowStep step) throws IOException {
        String scanType = step.nextScanType();
        Path scanTypeDir = Path.of(step.projectsFolder(), step.sample(), scanType);
        Path regionDir = scanTypeDir.resolve(step.region());
        Files.createDirectories(regionDir);
        Files.writeString(regionDir.resolve("TileConfiguration.txt"), step.tileConfiguration(), StandardCharsets.UTF_8);
        if (step.acquisitionInfo() != null) {
            Files.writeString(
                    scanTypeDir.resolve(WorkflowStep.ACQUISITION_INFO_FILE),
                    step.acquisitionInfo(),
                    StandardCharsets.UTF_8);
        }
        return scanType;
    }

    /**
     * Stitches a finished step and, only when it stitched, applies the tile handling setting
     * (delete, zip or keep) to its tiles; a step that did not stitch keeps them for Re-stitch.
     *
     * @param stitch returns null when the step stitched, else why it did not
     * @param cleanUp applies the tile handling setting to the step's tiles
     * @param stepNumber the step, counted from 1, for the log
     * @return null when the step stitched, else why it did not
     */
    static String stitchThenCleanUp(java.util.function.Supplier<String> stitch, Runnable cleanUp, int stepNumber) {
        String error;
        try {
            error = stitch.get();
        } catch (RuntimeException e) {
            logger.error("Workflow step {}: stitching failed", stepNumber, e);
            error = ChainStitcher.failureText(e);
        }
        if (error == null) {
            cleanUp.run();
        }
        return error;
    }

    /** A dialog answer the server is waiting for: asked on the FX thread, sent from this one. */
    private interface Answer {
        void send(String choice) throws IOException;
    }

    private static void answerOnFxThread(java.util.function.Supplier<String> ask, Answer answer) {
        String[] choice = {"cancel"};
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                choice[0] = ask.get();
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            answer.send(choice[0]);
        } catch (IOException e) {
            logger.error("Could not send the answer '{}' to the server", choice[0], e);
        }
    }

    private static boolean samePath(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        try {
            return Path.of(a)
                    .toAbsolutePath()
                    .normalize()
                    .equals(Path.of(b).toAbsolutePath().normalize());
        } catch (RuntimeException e) {
            return a.equals(b);
        }
    }

    /** A listener that writes one line per event to {@code sink} (for scripts and tests). */
    static Listener logging(Consumer<String> sink) {
        return new Listener() {
            @Override
            public void stepStarted(int index, String folder) {
                sink.accept("start " + index + " " + folder);
            }

            @Override
            public void stepProgress(int index, int current, int total) {}

            @Override
            public void stepFinished(int index, boolean ok, String message) {
                sink.accept("end " + index + " " + ok + " " + message);
            }

            @Override
            public void chainFinished(boolean allOk, String message) {
                sink.accept("chain " + allOk + " " + message);
            }
        };
    }
}
