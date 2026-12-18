package qupath.ext.qpsc.controller.workflow;

import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.acquisition.AcquisitionConfigurationBuilder;
import qupath.ext.qpsc.acquisition.AcquisitionSpaceCheck;
import qupath.ext.qpsc.acquisition.CancelGate;
import qupath.ext.qpsc.acquisition.StageFrameWatchdog;
import qupath.ext.qpsc.acquisition.StageLimitCheck;
import qupath.ext.qpsc.acquisition.TileConfigurationFile;
import qupath.ext.qpsc.acquisition.TilingUtilities;
import qupath.ext.qpsc.background.BackgroundSettingsReader;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.config.MmStageDevices;
import qupath.ext.qpsc.controller.ExistingImageWorkflowV2.WorkflowState;
import qupath.ext.qpsc.focus.ZFocusPredictionModel;
import qupath.ext.qpsc.geometry.FlipResolver;
import qupath.ext.qpsc.geometry.TransformationFunctions;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.model.AcquisitionPlan;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.Channel;
import qupath.ext.qpsc.model.ChannelExposure;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.AngleResolutionService;
import qupath.ext.qpsc.service.AnnotationOrderingService;
import qupath.ext.qpsc.service.ChannelResolutionService;
import qupath.ext.qpsc.service.ManualFocusHandler;
import qupath.ext.qpsc.service.mda.MdaRequestBuilder;
import qupath.ext.qpsc.service.mda.MdaSettingsWriter;
import qupath.ext.qpsc.service.mda.MdaWriteResult;
import qupath.ext.qpsc.service.mda.TileStagePos;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient;
import qupath.ext.qpsc.service.microscope.ServerErrorText;
import qupath.ext.qpsc.service.notification.NotificationEvent;
import qupath.ext.qpsc.service.notification.NotificationPriority;
import qupath.ext.qpsc.service.notification.NotificationService;
import qupath.ext.qpsc.stitching.StitchingConfiguration;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.acquisition.AnnotationAcquisitionDialog;
import qupath.ext.qpsc.ui.acquisition.DualProgressDialog;
import qupath.ext.qpsc.ui.acquisition.SaturationSummaryDialog;
import qupath.ext.qpsc.ui.background.BackgroundIlluminationCheck;
import qupath.ext.qpsc.ui.components.WorkflowDialogs;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.ext.qpsc.utilities.MinorFunctions;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.classes.PathClass;
import qupath.lib.objects.hierarchy.PathObjectHierarchy;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.roi.interfaces.ROI;
import qupath.lib.scripting.QP;

/**
 * Manages the acquisition phase of the microscope workflow.
 *
 * <p>This class orchestrates the complete acquisition process including:
 * <ul>
 *   <li>Annotation validation with user confirmation</li>
 *   <li>Rotation angle configuration for multi-modal imaging</li>
 *   <li>Tile generation and transformation to stage coordinates</li>
 *   <li>Acquisition monitoring with progress tracking</li>
 *   <li>Automatic stitching queue management</li>
 *   <li>Error handling and user cancellation support</li>
 * </ul>
 *
 * <p>The acquisition process is performed sequentially for each annotation to ensure
 * proper resource management and allow for user intervention if needed.
 *
 * @author Mike Nelson
 * @since 1.0
 */
public class AcquisitionManager {
    private static final Logger logger = LoggerFactory.getLogger(AcquisitionManager.class);

    /** Maximum time to wait for acquisition completion (5 minutes) */
    private static final int ACQUISITION_TIMEOUT_MS = 300000;

    /** Filename for acquisition metadata written to the scan type directory */
    private static final String ACQUISITION_INFO_FILENAME = "acquisition_info.txt";

    /** Single-threaded executor for stitching operations to prevent overwhelming system resources */
    private static final ExecutorService STITCH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "stitching-queue");
        t.setDaemon(true);
        return t;
    });

    /** Shared scheduled executor for live NDJSON tile-measurement polling. */
    private static final ScheduledExecutorService LIVE_POLL_EXECUTOR = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "tile-measurement-live-poller");
        t.setDaemon(true);
        return t;
    });

    private final QuPathGUI gui;
    private final WorkflowState state;
    private DualProgressDialog dualProgressDialog;

    /** Z-focus prediction model for tilt correction across the slide */
    private final ZFocusPredictionModel zFocusModel = new ZFocusPredictionModel();

    /** Last known good Z from a completed acquisition -- persists across annotation resets
     *  so the next annotation's AF search is centered near reality, not the user's initial Z. */
    /**
     * Focus surface measured on this slide at refinement time, or null.
     *
     * <p>Used only to pick a starting Z for a region's autofocus. It is never allowed to
     * stand in for a measurement: it can be hours old, it can have been measured through
     * a different objective, and when it came from exactly three refinement points its
     * residual is zero by construction and says nothing about whether it is right.
     */
    private AffineTransformManager.SlideFocusSurface slideFocusSurface = null;

    private Double lastAcquisitionZ = null;

    /** The last final Z the runaway guard rejected, kept until an annotation is accepted. */
    private Double lastRejectedZ = null;

    /** How long to wait for the server to finish its previous acquisition before sending ours. */
    public static final long SERVER_IDLE_WAIT_MS = 30_000;

    /**
     * The exception that made the most recent annotation fail, or null when none did. Lets the
     * end of the chain tell a failure from a cancellation: both arrive as {@code false}, and
     * reporting a refused or broken acquisition as "cancelled by user" is a false statement
     * about a run nobody touched.
     */
    private volatile Throwable lastAnnotationFailure = null;

    /**
     * Why the stage frame watchdog canceled the current acquisition, or null. The cancel it sends
     * comes back from the server as CANCELLED, the same as the operator's Cancel; this is what
     * keeps it from being reported as one.
     */
    private volatile String stageFrameStopReason = null;

    /** Maximum plausible focal-plane step (um) between consecutive acquisitions.
     *  A finalZ that jumps more than this from {@link #lastAcquisitionZ} is treated
     *  as a runaway autofocus result (e.g. a contrast-inverted metric chasing the
     *  stage off focus) rather than real tilt: it is NOT carried forward as the
     *  next AF hint and NOT fed into the Z-focus plane fit, so one bad AF cannot
     *  poison the hint chain or the tilt model. Real slide tilt across the FOVs
     *  used here is far smaller than this even at low magnification. The runaway
     *  it guards against is documented in
     *  claude-reports/2026-06-02_autofocus-focus-runaway.md (PPM 40x walked
     *  Z=7 -> 34 -> 104 um, never recovering). Defense-in-depth behind the
     *  Python-side drift-check and standard-AF edge-retry guards. */
    static final double MAX_FOCUS_STEP_UM = 25.0;

    /** What the runaway guard does with one annotation's final Z. */
    enum FinalZVerdict {
        /** Within the step cap of the last good Z: carry it forward. */
        ACCEPT,
        /** Too far from the last good Z: hold the last good Z. */
        REJECT,
        /**
         * Too far from the last good Z, but the previous annotation was rejected on the same
         * side and agrees with this one to within the cap. Two independent measurements that
         * agree with each other and not with the anchor say the anchor is wrong: adopt this
         * one. A runaway walks further away each time (e.g. Z=7 -> 34 -> 104), so it
         * never agrees with its predecessor; a stale seed does (e.g. -330.2 then -313.0,
         * both deep of a stale -285.8 seed).
         */
        ADOPT_AGREED
    }

    /**
     * Decides whether a final Z is carried forward. Pure, for tests.
     *
     * @param lastGoodZ    the Z currently carried forward, or null when there is none
     * @param lastRejected the previous annotation's rejected final Z, or null
     * @param finalZ       this annotation's final Z
     */
    static FinalZVerdict judgeFinalZ(Double lastGoodZ, Double lastRejected, double finalZ) {
        if (lastGoodZ == null || Math.abs(finalZ - lastGoodZ) <= MAX_FOCUS_STEP_UM) {
            return FinalZVerdict.ACCEPT;
        }
        if (lastRejected != null
                && Math.signum(lastRejected - lastGoodZ) == Math.signum(finalZ - lastGoodZ)
                && Math.abs(finalZ - lastRejected) <= MAX_FOCUS_STEP_UM) {
            return FinalZVerdict.ADOPT_AGREED;
        }
        return FinalZVerdict.REJECT;
    }

    /**
     * Macro-image reads to spend choosing focus-survey tiles.
     *
     * <p>A 1,300-tile annotation would otherwise cost 1,300 reads to choose a dozen
     * points. A stride samples the region evenly, which is what the spread pass wants
     * anyway, so the cap costs nothing but time saved.
     */
    private static final int MAX_SURVEY_TILES_SCORED = 150;

    /**
     * Largest region the autofocus allow-list is built for. Every tile is scored (a strided
     * list would leave glass tiles searchable), at one macro read each; beyond this the region
     * is left unscored and the server plans by distance as before.
     */
    private static final int MAX_ALLOW_LIST_TILES_SCORED = 4000;

    /** Parent image entry captured at session start -- stable reference for metadata inheritance.
     *  Do NOT look this up from gui.getImageData() later, as the viewer state can change
     *  when stitching dialogs close or other images are opened. */
    private ProjectImageEntry<BufferedImage> parentEntry = null;

    /**
     * The manager whose acquisition currently holds the stage, or null. Set in
     * {@link #processAnnotations} once the acquisition lock is engaged and cleared when the
     * chain settles, so {@link #stopActiveAcquisition()} can reach the run from outside its
     * progress dialog (QP Scope > Stop acquisition, the Live Viewer).
     */
    private static final java.util.concurrent.atomic.AtomicReference<AcquisitionManager> ACTIVE =
            new java.util.concurrent.atomic.AtomicReference<>();

    /** How long the progress dialog waits for the run to acknowledge a cancel before closing on its own. */
    public static final long CANCEL_ACK_TIMEOUT_MS = 60_000L;

    /** ImageData captured at session start -- provides stable access to the WSI server
     *  for tile reading (e.g., WSI tissue scoring) even after the viewer loses its image. */
    private ImageData<BufferedImage> capturedImageData = null;

    /**
     * Returns the hierarchy for the acquisition session image.
     * Uses capturedImageData (stable, viewer-independent) when available,
     * falling back to the live viewer only if no session was captured
     * (e.g., bounded acquisition with no parent image).
     */
    private PathObjectHierarchy getSessionHierarchy() {
        if (capturedImageData != null) {
            return capturedImageData.getHierarchy();
        }
        if (gui.getImageData() != null) {
            return gui.getImageData().getHierarchy();
        }
        return QP.getCurrentHierarchy();
    }

    /**
     * Saves the session image's data to its project entry (the pinned source, or the entry
     * captured at prep). Reads nothing from the viewer: by the time a region finishes, the
     * operator may be looking at another image.
     */
    private void saveSessionEntry(String what) {
        try {
            if (capturedImageData != null && parentEntry != null) {
                parentEntry.saveImageData(capturedImageData);
                logger.info("Saved {} to project entry '{}'", what, parentEntry.getImageName());
            } else {
                logger.warn("Could not save {}: no session entry captured", what);
            }
        } catch (Exception e) {
            logger.error("Failed to save {} to the project entry", what, e);
        }
    }

    /**
     * Checks whether the viewer is currently showing the acquisition session image.
     * Used to decide whether to fire UI refresh events (which are pointless if
     * the user is looking at a different image).
     */
    private boolean isSessionImageActive() {
        return capturedImageData != null && gui.getImageData() == capturedImageData;
    }

    /**
     * Creates a new acquisition manager.
     *
     * @param gui The QuPath GUI instance
     * @param state The current workflow state containing all necessary information
     */
    /**
     * Stops the acquisition that currently holds the stage, from anywhere.
     *
     * <p>Flips the run's stop flag (read by its {@link CancelGate} before every stage-driving
     * step) and presses the progress dialog's Cancel when one exists, which sends CANCEL to the
     * server. When the controller says an acquisition is active but no manager registered
     * (a cleanup path that missed, or a run started by another client), CANCEL is sent
     * directly on a worker thread.
     *
     * @return true when something was told to stop; false when nothing was running
     */
    public static boolean stopActiveAcquisition() {
        AcquisitionManager active = ACTIVE.get();
        if (active != null) {
            logger.warn("Stop acquisition requested from outside the progress dialog");
            active.state.cancelRequested.set(true);
            DualProgressDialog dialog = active.dualProgressDialog;
            if (dialog != null && !dialog.isCancelled()) {
                dialog.requestCancel();
            } else {
                // No dialog, or its Cancel was already pressed: the dialog ignores a second
                // cancel, so a later Stop would reach nothing. Send CANCEL again directly.
                sendCancelOnWorker();
            }
            return true;
        }
        if (MicroscopeController.getInstance().isAcquisitionActive()) {
            logger.warn("Stop acquisition requested: the acquisition lock is engaged but no run is registered; "
                    + "sending CANCEL directly");
            sendCancelOnWorker();
            return true;
        }
        logger.info("Stop acquisition requested, but no acquisition is running");
        return false;
    }

    /**
     * Sends CANC from a background thread. CANC waits for the server's per-client lock and can
     * sit behind a tile capture for tens of seconds, so it never runs on the FX thread. The thread
     * is a daemon, so a cancel still waiting when the user quits does not keep QuPath running.
     */
    public static void sendCancelOnWorker() {
        Thread t = new Thread(
                () -> {
                    try {
                        MicroscopeController.getInstance().getSocketClient().cancelAcquisition();
                    } catch (IOException e) {
                        logger.error("Failed to send cancel command", e);
                    }
                },
                "AcquisitionCancelSender");
        t.setDaemon(true);
        t.start();
    }

    /** Reads every cancel signal this run can receive; see {@link CancelGate}. */
    private CancelGate cancelGate(DualProgressDialog progressDialog) {
        return new CancelGate(
                () -> progressDialog != null && progressDialog.isCancelled(),
                state.cancelRequested::get,
                () -> state.cancellationToken != null && state.cancellationToken.isCancelled());
    }

    public AcquisitionManager(QuPathGUI gui, WorkflowState state) {
        this.gui = gui;
        this.state = state;
    }

    /**
     * Executes the complete acquisition phase.
     *
     * <p>This method orchestrates the entire acquisition workflow:
     * <ol>
     *   <li>Validates annotations with user confirmation</li>
     *   <li>Retrieves rotation angles for the imaging modality</li>
     *   <li>Prepares tiles for acquisition</li>
     *   <li>Processes each annotation sequentially</li>
     * </ol>
     *
     * @return CompletableFuture containing the updated workflow state, or null if canceled/failed
     */
    public CompletableFuture<WorkflowState> execute() {
        logger.info("Starting acquisition phase");

        // Validate stitching settings -- loop to let user fix preferences if needed
        return StitchingConfiguration.validateWithRetryAsync()
                .thenCompose(valid -> {
                    if (!valid) {
                        throw new CancellationException("Canceled due to invalid stitching settings");
                    }
                    return validateAnnotations();
                })
                .thenCompose(valid -> {
                    if (!valid) {
                        logger.info("Annotation validation failed or canceled");
                        return CompletableFuture.completedFuture(null);
                    }
                    return getRotationAngles();
                })
                .thenCompose(this::prepareForAcquisition)
                .thenCompose(this::checkDiskSpace)
                .thenCompose(this::checkStageLimits)
                .thenCompose(this::checkProfileWhiteBalance)
                .thenCompose(this::checkBackgroundIllumination)
                .thenCompose(this::processAnnotations)
                .thenApply(success -> {
                    if (success) {
                        logger.info("Acquisition phase completed successfully");
                        // Save timing data to persistent preferences for future estimates
                        saveTimingDataToPreferences();
                        return state;
                    }
                    Throwable failure = lastAnnotationFailure;
                    if (failure != null) {
                        // Something broke or the server refused; say that, not "cancelled".
                        // Already shown by showAcquisitionError: the workflow logs it, no second dialog.
                        throw new ReportedAcquisitionFailure("Acquisition failed: " + failure.getMessage(), failure);
                    }
                    // User canceled (e.g. dismissed annotation dialog) - not an error
                    throw new CancellationException("Acquisition canceled by user");
                });
    }

    /**
     * Saves the mean per-file time from the current acquisition to persistent
     * preferences so future runs get a more accurate initial estimate. The
     * mean naturally includes autofocus overhead at its actual occurrence
     * frequency, so a single scalar is sufficient -- no AF decomposition.
     */
    private void saveTimingDataToPreferences() {
        if (dualProgressDialog == null) {
            logger.debug("No progress dialog - skipping timing data save");
            return;
        }

        long meanTileTimeMs = dualProgressDialog.getFinalTimingData();
        if (meanTileTimeMs <= 0) {
            logger.debug("Insufficient timing data to save");
            return;
        }

        String modality = state.sample.modality();
        String objective = state.sample.objective();

        PersistentPreferences.updateTimingData(meanTileTimeMs, modality, objective);

        logger.info(
                "Saved timing data for {}/{}: {} ms per tile CYCLE (move + AF + expose + write, not write alone)",
                modality,
                objective,
                meanTileTimeMs);
    }

    /**
     * Validates annotations with user confirmation dialog.
     *
     * <p>Shows a dialog listing all valid annotations and allows the user to confirm
     * before proceeding with acquisition. If annotation classes were already selected
     * earlier in the workflow (e.g., by ExistingImageWorkflowV2), this method skips
     * the dialog and uses the pre-selected classes.
     *
     * @return CompletableFuture with true if user confirms, false if canceled
     */
    private CompletableFuture<Boolean> validateAnnotations() {
        // If classes were already selected earlier in the workflow, skip the dialog
        if (state.selectedAnnotationClasses != null && !state.selectedAnnotationClasses.isEmpty()) {
            logger.info(
                    "Using {} pre-selected annotation classes: {}",
                    state.selectedAnnotationClasses.size(),
                    state.selectedAnnotationClasses);
            return CompletableFuture.completedFuture(true);
        }

        // Get all unique annotation classes in current image
        Set<PathClass> existingClasses = MinorFunctions.getExistingClassifications(QP.getCurrentImageData());
        Set<String> existingClassNames =
                existingClasses.stream().map(PathClass::toString).collect(Collectors.toSet());

        logger.info("Found {} unique annotation classes: {}", existingClassNames.size(), existingClassNames);

        // Get preferences
        List<String> preselected = PersistentPreferences.getSelectedAnnotationClasses();

        // Show annotation selection dialog
        // Note: Modality-specific options (like PPM angles) come from the main
        // acquisition dialog's Advanced Options, not this annotation selection dialog
        return AnnotationAcquisitionDialog.showDialog(existingClassNames, preselected)
                .thenApply(result -> {
                    if (!result.proceed || result.selectedClasses.isEmpty()) {
                        logger.info("Acquisition canceled or no classes selected");
                        return false;
                    }

                    // Store selected classes in state
                    state.selectedAnnotationClasses = result.selectedClasses;
                    logger.info(
                            "User selected {} classes for acquisition: {}",
                            result.selectedClasses.size(),
                            result.selectedClasses);

                    return true;
                });
    }
    /**
     * Retrieves rotation angles configured for the imaging modality.
     *
     * <p>For polarized light imaging or other multi-angle acquisitions, this method
     * retrieves the configured rotation angles and decimal exposure times.
     * If the user provided angle overrides in the annotation dialog, those will be
     * applied following the BoundedAcquisitionWorkflow pattern.
     *
     * @return CompletableFuture containing list of rotation angles with exposure settings
     */
    private CompletableFuture<List<AngleExposure>> getRotationAngles() {
        // Resolution keys off the enhanced profile name (e.g. "Fluorescence_10x")
        // so acquisition_profiles[] lookups and per-profile channel-library reads
        // land on the right entry. state.sample.modality() is the base name
        // ("Fluorescence") and won't match.
        String profileKey = qupath.ext.qpsc.config.ObjectiveUtils.createEnhancedFolderName(
                state.sample.modality(), state.sample.objective());
        return AngleResolutionService.resolve(
                profileKey, state.sample.objective(), state.sample.detector(), state.angleOverrides, state.wbMode);
    }

    /**
     * Prepares annotations for acquisition by regenerating tiles.
     *
     * <p>This method:
     * <ul>
     *   <li>Retrieves current valid annotations</li>
     *   <li>Cleans up old tiles and directories</li>
     *   <li>Creates fresh tiles based on camera FOV</li>
     *   <li>Transforms tile coordinates to stage space</li>
     * </ul>
     *
     * @param angleExposures List of rotation angles, or null for single acquisition
     * @return CompletableFuture with angle exposures for next phase
     */
    private CompletableFuture<List<AngleExposure>> prepareForAcquisition(List<AngleExposure> angleExposures) {

        return CompletableFuture.supplyAsync(() -> {
            // Check for cancellation (null angleExposures indicates canceled/failed)
            if (angleExposures == null) {
                logger.info("Skipping acquisition preparation - workflow was canceled");
                return null;
            }

            logger.info("Preparing for acquisition with {} angles", angleExposures.size());

            // Anchor the session to the workflow's pinned source entry (routing pinned it and
            // assertSourceImageOpen re-opened it just before this). Only a run with no pin
            // (bounded acquisition) reads the viewer, and then only once, here, so a viewer
            // switch during the run cannot misdirect data.
            if (capturedImageData == null) {
                if (state.sourceEntry != null && state.sourceImageData != null) {
                    capturedImageData = state.sourceImageData;
                    parentEntry = state.sourceEntry;
                    logger.info("Session anchored to the pinned source entry: {}", parentEntry.getImageName());
                } else {
                    @SuppressWarnings("unchecked")
                    Project<BufferedImage> captureProject =
                            (Project<BufferedImage>) state.projectInfo.getCurrentProject();
                    if (gui.getViewer().hasServer() && gui.getImageData() != null && captureProject != null) {
                        capturedImageData = gui.getImageData();
                        parentEntry = captureProject.getEntry(capturedImageData);
                        logger.info(
                                "No pinned source; captured the open entry for the session: {}",
                                parentEntry != null ? parentEntry.getImageName() : "null");
                    } else {
                        logger.warn("No parent entry available at prep start -- "
                                + "tile display will use fallback hierarchy");
                    }
                }
            }

            // Save the session entry's state before acquisition starts
            saveSessionEntry("before acquisition");

            // Annotations come from the session image's hierarchy, never the viewer's
            List<PathObject> currentAnnotations =
                    AnnotationHelper.getCurrentValidAnnotations(getSessionHierarchy(), state.selectedAnnotationClasses);
            if (currentAnnotations.isEmpty()) {
                throw new RuntimeException("No valid annotations for acquisition");
            }

            logger.info("Found {} annotations to acquire", currentAnnotations.size());

            // Clean up old tiles
            TileHelper.deleteAllTiles(getSessionHierarchy(), state.sample.modality());
            TileHelper.cleanupStaleFolders(state.projectInfo.getTempTileDirectory(), currentAnnotations);

            // Create fresh tiles
            TileHelper.createTilesForAnnotations(
                    currentAnnotations,
                    state.sample,
                    state.projectInfo.getTempTileDirectory(),
                    state.projectInfo.getAcquisitionFolder(),
                    state.pixelSize);

            // Transform tile configurations to stage coordinates
            try {
                List<String> modifiedDirs = TransformationFunctions.transformTileConfiguration(
                        state.projectInfo.getTempTileDirectory(), state.transform);
                logger.info("Transformed tile configurations for: {}", modifiedDirs);
            } catch (IOException e) {
                logger.error("Failed to transform tile configurations", e);
                throw new RuntimeException("Failed to transform tile configurations", e);
            }

            state.annotations = currentAnnotations;
            return angleExposures;
        });
    }

    /**
     * Pre-flight disk space check. Sums tile counts across all annotations,
     * estimates bytes using detector dimensions, and warns the user if the
     * estimate exceeds free space at the save location. Honors the
     * "Warn On Low Disk Space" preference and the in-dialog opt-out checkbox.
     *
     * <p>Cancellation short-circuits the rest of the chain by returning a null
     * angle list, matching the existing null-propagation pattern used by
     * {@link #processAnnotations(List)}.
     */
    private CompletableFuture<List<AngleExposure>> checkDiskSpace(List<AngleExposure> angleExposures) {
        if (angleExposures == null || state.annotations == null || state.annotations.isEmpty()) {
            return CompletableFuture.completedFuture(angleExposures);
        }

        return CompletableFuture.supplyAsync(() -> {
            String tempTileDir = state.projectInfo.getTempTileDirectory();
            long totalTiles = 0;
            for (PathObject ann : state.annotations) {
                String tileDirPath = Paths.get(tempTileDir, ann.getName()).toString();
                totalTiles += MinorFunctions.countTifEntriesInTileConfig(List.of(tileDirPath));
            }

            if (totalTiles <= 0) {
                logger.warn(
                        "Skipping disk space check -- tile count is 0 across {} annotations", state.annotations.size());
                return angleExposures;
            }

            MicroscopeConfigManager configManager =
                    MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
            long bytesPerTile =
                    AcquisitionSpaceCheck.estimateBytesPerTilePerAngle(configManager, state.sample.detector());

            // Z planes and timepoints multiply the files written; on 2026-11-13 a time-lapse left
            // on over a whole slide wrote 4x what this check counted.
            AcquisitionSpaceCheck.Result result = AcquisitionSpaceCheck.checkAndWarn(
                    Paths.get(tempTileDir),
                    totalTiles,
                    AcquisitionSpaceCheck.filesPerTileFromPreferences(angleExposures.size()),
                    bytesPerTile);

            if (!result.proceed()) {
                logger.warn("Acquisition canceled by user after low-disk-space warning");
                return null;
            }
            return angleExposures;
        });
    }

    /**
     * Checks every tile of every region against the stage limits before anything moves. With an
     * operator present, asks whether to continue; in a multi-slide acquire pass, where nobody
     * is watching and the operator was asked during setup, logs and notifies and continues.
     * Returns {@code null} to cancel, like {@link #checkDiskSpace}.
     */
    /**
     * When the active background profile has no white balance of its own for this run, asks
     * whether to use the scope-wide one (a multi-slide acquire pass uses it and notifies).
     * Returns {@code null} to cancel, like {@link #checkDiskSpace}.
     */
    private CompletableFuture<List<AngleExposure>> checkProfileWhiteBalance(List<AngleExposure> angleExposures) {
        if (angleExposures == null || state.sample == null) {
            return CompletableFuture.completedFuture(angleExposures);
        }
        return CompletableFuture.supplyAsync(() -> qupath.ext.qpsc.ui.background.ProfileWhiteBalanceGate.confirm(
                        state.sample.modality(),
                        state.sample.objective(),
                        state.sample.detector(),
                        state.wbMode,
                        "This acquisition",
                        state.batchAcquire)
                ? angleExposures
                : null);
    }

    private CompletableFuture<List<AngleExposure>> checkStageLimits(List<AngleExposure> angleExposures) {
        if (angleExposures == null || state.annotations == null || state.annotations.isEmpty()) {
            return CompletableFuture.completedFuture(angleExposures);
        }
        return CompletableFuture.supplyAsync(() -> {
            double[] limits = qupath.ext.qpsc.ui.acquisition.StageLimitPrompt.configuredLimits();
            if (limits == null) {
                return angleExposures;
            }
            List<String> regions = new ArrayList<>();
            for (PathObject ann : state.annotations) {
                regions.add(ann.getName());
            }
            var overruns = StageLimitCheck.checkRegionDirs(
                    Paths.get(state.projectInfo.getTempTileDirectory()), regions, null, limits);
            if (overruns.isEmpty()) {
                return angleExposures;
            }
            if (state.batchAcquire) {
                qupath.ext.qpsc.ui.acquisition.StageLimitPrompt.warnUnattended(overruns);
                return angleExposures;
            }
            if (!qupath.ext.qpsc.ui.acquisition.StageLimitPrompt.askToContinue(overruns, "before acquiring")) {
                logger.warn("Acquisition canceled by the operator: tiles past the stage limit");
                return null;
            }
            return angleExposures;
        });
    }

    /**
     * Warns (non-blocking) when the stored flat-field background was collected at a
     * different profile / lamp level than the acquisition about to run will use.
     *
     * <p>This mirrors the check {@link BoundedAcquisitionWorkflow} already runs, but
     * for the Existing-Image and multi-slide-batch paths, which apply the same
     * background correction. Only fires when correction will actually run. Returns {@code null}
     * to cancel (user declined), matching the {@link #checkDiskSpace} contract so
     * {@link #processAnnotations} short-circuits.
     */
    private CompletableFuture<List<AngleExposure>> checkBackgroundIllumination(List<AngleExposure> angleExposures) {
        if (angleExposures == null) {
            // Upstream step already canceled -- pass the signal through.
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.supplyAsync(() -> {
            MicroscopeConfigManager cfg =
                    MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
            String modality = state.sample.modality();
            String objective = state.sample.objective();
            String detector = state.sample.detector();
            if (!ModalityRegistry.getUi(modality).confirmBeforeAcquiring(modality, state.saveWorkflowOnly)) {
                return null;
            }
            // The chosen white-balance mode's own calibration, now that it is known. The
            // wizard does not warn about modes this acquisition does not use.
            if (!BackgroundIlluminationCheck.checkChosenWbModeAndWarn(modality, objective, detector, state.wbMode)) {
                logger.warn("Acquisition canceled by user after the white balance calibration warning");
                return null;
            }
            // Method "none": the tiles are saved raw; the operator confirms first.
            if (!qupath.ext.qpsc.ui.background.RawTilesWarning.confirm(cfg, modality, detector, state.saveRawTiles)) {
                return null;
            }
            // Only relevant when flat-field correction will actually run for this
            // modality/detector; otherwise there is no reference to be stale against.
            if (AcquisitionConfigurationBuilder.savesRawTiles(cfg, modality, detector, state.saveRawTiles)
                    || !AcquisitionConfigurationBuilder.isBackgroundCorrectionEffectivelyEnabled(
                            cfg, modality, detector)) {
                return angleExposures;
            }
            String bgBaseFolder = cfg.getBackgroundProfileFolder();
            boolean proceed = BackgroundIlluminationCheck.checkAndWarn(
                    cfg, modality, objective, detector, state.wbMode, bgBaseFolder, angleExposures);
            if (!proceed) {
                logger.warn("Acquisition canceled by user after background/profile illumination mismatch warning");
                return null;
            }
            return angleExposures;
        });
    }

    /**
     * Processes all annotations for acquisition.
     *
     * <p>Annotations are processed sequentially to:
     * <ul>
     *   <li>Provide clear progress feedback</li>
     *   <li>Allow cancellation between annotations</li>
     *   <li>Prevent resource exhaustion</li>
     *   <li>Enable immediate stitching after each acquisition</li>
     * </ul>
     *
     * @param angleExposures Rotation angles for multi-modal acquisition
     * @return CompletableFuture with true if all successful, false if any failed/cancelled
     */
    private CompletableFuture<Boolean> processAnnotations(List<AngleExposure> angleExposures) {

        // Check for cancellation (null angleExposures indicates canceled/failed)
        if (angleExposures == null) {
            logger.info("Skipping annotation processing - workflow was canceled");
            return CompletableFuture.completedFuture(false);
        }

        if (state.annotations.isEmpty()) {
            logger.warn("No annotations to process");
            return CompletableFuture.completedFuture(false);
        }

        // Lock stage movements before stopping live viewing to prevent user interference
        MicroscopeController.getInstance().setAcquisitionActive(true);
        ACTIVE.set(this);

        // Stop live viewing before acquisition starts to prevent hardware conflicts
        MicroscopeController.LiveViewState liveState =
                MicroscopeController.getInstance().stopAllLiveViewing();

        // Reorder annotations to prioritize the one containing the refinement tile (if any)
        prioritizeRefinementAnnotation();

        // Sort remaining annotations by proximity to the first (for efficient travel and tilt model building)
        if (state.transform != null && state.annotations.size() > 1) {
            state.annotations = AnnotationOrderingService.sortByProximity(state.annotations, state.transform);
            logger.info("Annotations ordered by proximity for tilt model optimization");
        }

        // Reset Z tracking for this acquisition session.
        // The prediction model accumulates data across annotations (one point per
        // annotation) and fits a tilt plane.  After 4 annotations it can predict Z
        // for any position on the slide, handling long jumps correctly.
        // Before enough points accumulate, lastAcquisitionZ is the fallback.
        //
        // Two-pass batch seed (G4): if the setup pass captured a focused Z for this
        // slide, use it as the initial lastAcquisitionZ so the FIRST annotation's AF
        // starts near focus instead of at the arbitrary current stage Z. The
        // MAX_FOCUS_STEP_UM runaway clamp and the +/-20 um prediction-deviation guard
        // downstream still bound how far a bad seed can push the search, so a stale
        // seed degrades gracefully to normal AF rather than driving a runaway.
        lastAcquisitionZ = state.seedZ;
        lastRejectedZ = null;
        lastAnnotationFailure = null;
        stageFrameStopReason = null;
        if (state.seedZ != null) {
            logger.info(
                    "Seeding first-annotation AF hint with setup-pass focus Z={} um",
                    String.format("%.2f", state.seedZ));
        }
        zFocusModel.reset();
        loadSlideFocusSurface();

        // Defensive re-check: if capturedImageData was not set during prepareForAcquisition
        // (e.g. bounded acquisition with no parent image), try once more here.
        if (capturedImageData == null && gui.getViewer().hasServer() && gui.getImageData() != null) {
            @SuppressWarnings("unchecked")
            Project<BufferedImage> captureProject = (Project<BufferedImage>) state.projectInfo.getCurrentProject();
            if (captureProject != null) {
                capturedImageData = gui.getImageData();
                parentEntry = captureProject.getEntry(capturedImageData);
                logger.info(
                        "Late-captured parent entry for metadata: {}",
                        parentEntry != null ? parentEntry.getImageName() : "null");
            }
        }

        // Show initial progress notification
        showAcquisitionStartNotification(angleExposures);

        // Create and show dual progress dialog on JavaFX Application Thread
        CompletableFuture<DualProgressDialog> dialogSetup = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                DualProgressDialog dialog = new DualProgressDialog(state.annotations.size(), true);
                dialog.setCancelCallback(v -> {
                    logger.info("User requested workflow cancellation via dual progress dialog");
                    sendCancelOnWorker();
                });
                dialog.show();
                dualProgressDialog = dialog; // Set field for other method access
                // Multi-slide "Abort All": register this dialog with the batch cancel token
                // so a batch-level abort cancels THIS in-flight acquisition. requestCancel()
                // both sends CANCEL and flips the dialog's canceled flag, so the acquire
                // loop's !result && !isCancelled() branch scores a clean cancel, not an
                // error. Null token in the single-slide menu path -- no registration.
                if (state.cancellationToken != null) {
                    state.cancellationToken.registerCancelAction(dialog::requestCancel);
                }
                dialogSetup.complete(dialog);
            } catch (Exception e) {
                dialogSetup.completeExceptionally(e);
            }
        });

        // Wait for dialog setup to complete and get final reference
        final DualProgressDialog progressDialog = getDialogSafely(dialogSetup);

        // If dialog creation failed, restore live state and return early
        if (progressDialog == null) {
            MicroscopeController.getInstance().restoreLiveViewState(liveState);
            MicroscopeController.getInstance().setAcquisitionActive(false);
            ACTIVE.compareAndSet(this, null);
            return CompletableFuture.completedFuture(false);
        }
        final CancelGate cancelGate = cancelGate(progressDialog);

        // Set initial steps-per-position for the progress dialog based on
        // the angle count we already have. For channel-based acquisitions
        // (widefield IF) the correct value depends on channelExposures,
        // which isn't resolved until performSingleAnnotationAcquisition
        // runs; that method corrects this value once channels are known.
        int initialStepsPerPosition = (angleExposures != null && !angleExposures.isEmpty()) ? angleExposures.size() : 1;
        final int finalInitialSteps = initialStepsPerPosition;
        Platform.runLater(() -> progressDialog.setStepsPerPosition(finalInitialSteps));

        // Pre-compute each annotation's XY positions so the dialog can estimate time for the
        // later annotations too (instead of assuming all are the size of the current one). In
        // positions, not files: the files per position (channels, Z planes) are only resolved
        // inside performSingleAnnotationAcquisition, and the dialog applies the corrected count.
        List<Integer> perAnnotationPositionCounts = new ArrayList<>();
        for (PathObject ann : state.annotations) {
            String tileDirPath = Paths.get(state.projectInfo.getTempTileDirectory(), ann.getName())
                    .toString();
            int positions = MinorFunctions.countExpectedTilesWithRetry(List.of(tileDirPath), 3, 200);
            if (positions == 0) {
                positions = estimateTileCount(ann);
            }
            perAnnotationPositionCounts.add(positions);
        }
        logger.info("Per-annotation position counts: {}", perAnnotationPositionCounts);

        // Process each annotation sequentially
        CompletableFuture<Boolean> acquisitionChain = CompletableFuture.completedFuture(true);

        for (int i = 0; i < state.annotations.size(); i++) {
            final PathObject annotation = state.annotations.get(i);
            final int index = i + 1;
            final int total = state.annotations.size();
            // Positions of the annotations after this one
            final List<Integer> futureCountsForThisStep = perAnnotationPositionCounts.subList(
                    Math.min(i + 1, perAnnotationPositionCounts.size()), perAnnotationPositionCounts.size());
            // Copy to avoid subList reference issues across async boundaries
            final List<Integer> futureCounts = new ArrayList<>(futureCountsForThisStep);

            acquisitionChain = acquisitionChain.thenCompose(previousSuccess -> {
                if (!previousSuccess) {
                    logger.debug("Skipping annotation {} -- previous acquisition failed", annotation.getName());
                    return CompletableFuture.completedFuture(false);
                }
                if (cancelGate.isCancelled()) {
                    logger.info(
                            "Canceled ({}) before annotation {} of {}: {} -- nothing more is sent",
                            cancelGate.source(),
                            index,
                            total,
                            annotation.getName());
                    return CompletableFuture.completedFuture(false);
                }

                logger.info("Processing annotation {} of {}: {}", index, total, annotation.getName());

                // Tell the dialog about remaining annotations' sizes for accurate time estimates
                if (progressDialog != null) {
                    Platform.runLater(() -> progressDialog.setFuturePositionCounts(futureCounts));
                }

                showProgressNotification(index, total, annotation.getName());

                return performSingleAnnotationAcquisition(annotation, angleExposures, progressDialog, cancelGate)
                        .thenApply(success -> {
                            if (success && state.saveWorkflowOnly) {
                                // Saved, not acquired: no focus to record and nothing to stitch.
                                if (progressDialog != null) {
                                    Platform.runLater(() -> progressDialog.completeCurrentAnnotation());
                                }
                                return true;
                            }
                            if (success) {
                                // Capture final Z for tilt correction model
                                try {
                                    MicroscopeSocketClient socketClient =
                                            MicroscopeController.getInstance().getSocketClient();
                                    Double finalZ = socketClient.getLastAcquisitionFinalZ();
                                    // Focal plane to stamp into the MDA position list (.pos), which
                                    // was written up-front with placeholder Z=0. The accepted AF Z is
                                    // the real plane; on a rejected runaway we fall back to the last
                                    // good plane (same value the next AF hint uses). Null -> leave 0.
                                    Double zForMda = null;
                                    FinalZVerdict verdict = finalZ == null
                                            ? null
                                            : judgeFinalZ(lastAcquisitionZ, lastRejectedZ, finalZ);
                                    if (verdict == FinalZVerdict.ADOPT_AGREED) {
                                        logger.warn(
                                                "Final Z={} um for {} is {} um from the last good Z={} um, but the "
                                                        + "previous annotation's rejected Z={} um agrees with it -- the "
                                                        + "last good Z is the stale value; adopting {} um",
                                                String.format("%.2f", finalZ),
                                                annotation.getName(),
                                                String.format("%.1f", Math.abs(finalZ - lastAcquisitionZ)),
                                                String.format("%.2f", lastAcquisitionZ),
                                                String.format("%.2f", lastRejectedZ),
                                                String.format("%.2f", finalZ));
                                    }
                                    if (verdict == FinalZVerdict.REJECT) {
                                        // Runaway-autofocus containment: a single-step focal-plane
                                        // jump this large is not physical tilt -- it is a corrupted
                                        // AF result (contrast-inverted metric walking the stage off
                                        // focus). Do NOT carry it forward as the next AF hint and do
                                        // NOT feed it into the Z-focus plane fit; hold the last good
                                        // plane so the next annotation's AF starts from reality and a
                                        // full standard AF / manual focus can recover if focus was
                                        // genuinely lost. See
                                        // claude-reports/2026-06-02_autofocus-focus-runaway.md.
                                        logger.warn(
                                                "Rejecting runaway final Z={} um for {}: jumps {} um from "
                                                        + "last good Z={} um (> {} um cap) -- not carrying forward "
                                                        + "and not adding to Z-focus model",
                                                String.format("%.2f", finalZ),
                                                annotation.getName(),
                                                String.format("%.1f", Math.abs(finalZ - lastAcquisitionZ)),
                                                String.format("%.2f", lastAcquisitionZ),
                                                String.format("%.1f", MAX_FOCUS_STEP_UM));
                                        // AF result untrusted; the last good plane is the best
                                        // focal-plane estimate we have for the exported positions.
                                        zForMda = lastAcquisitionZ;
                                        // Remembered so a second, agreeing rejection can overrule
                                        // a stale anchor (judgeFinalZ).
                                        lastRejectedZ = finalZ;
                                    } else if (finalZ != null) {
                                        // Persist across annotation resets for Z-hint fallback
                                        lastAcquisitionZ = finalZ;
                                        lastRejectedZ = null;
                                        zForMda = finalZ;

                                        if (state.transform != null) {
                                            // The final Z is the stage height at the region's LAST
                                            // tile, so it is recorded there. Paired with the centroid
                                            // it was off by the slide's tilt times the distance (on
                                            // 2026-11-06, -48.8 um booked at a centroid whose focus
                                            // was near -34 um).
                                            double[] lastTilePx = lastTilePixel(annotation);
                                            double[] stageCoords =
                                                    TransformationFunctions.transformQuPathFullResToStage(
                                                            lastTilePx, state.transform);
                                            zFocusModel.addDataPoint(stageCoords[0], stageCoords[1], finalZ);
                                            logger.info(
                                                    "Updated Z-focus model: {} points, residual error: {} um",
                                                    zFocusModel.getPointCount(),
                                                    String.format("%.2f", zFocusModel.calculateResidualError()));
                                        }
                                    }
                                    // Clear for next acquisition
                                    socketClient.clearLastAcquisitionFinalZ();

                                    // Keep the surface the server fitted through this region's
                                    // autofocus results as the slide's focus surface.
                                    adoptRegionFocusSurface(annotation);

                                    // Backfill the achieved focal plane into the MDA position list,
                                    // which was written up-front with Z=0 before AF ran.
                                    if (zForMda != null) {
                                        updateMdaPositionsWithZ(annotation, zForMda);
                                    }
                                } catch (Exception e) {
                                    logger.warn("Could not update Z-focus model: {}", e.getMessage());
                                }

                                // Mark annotation complete in dual progress dialog
                                if (progressDialog != null) {
                                    Platform.runLater(() -> progressDialog.completeCurrentAnnotation());
                                }
                                // Launch stitching asynchronously after successful acquisition
                                launchStitching(annotation, angleExposures);
                            } else {
                                // Show error in dual progress dialog
                                if (progressDialog != null) {
                                    Platform.runLater(() ->
                                            progressDialog.showError("Failed to acquire " + annotation.getName()));
                                }
                            }
                            return success;
                        });
            });
        }

        return acquisitionChain.whenComplete((result, error) -> {
            // Release acquisition lock and restore live viewing now that all acquisitions are done
            // (stitching continues in background but does not use the stage)
            MicroscopeController.getInstance().restoreLiveViewState(liveState);
            MicroscopeController.getInstance().setAcquisitionActive(false);
            ACTIVE.compareAndSet(this, null);

            // Deregister this dialog from the batch cancel token: this slot's acquisition has
            // settled, so a later Abort All must not trip this (now closing) dialog.
            if (state.cancellationToken != null) {
                state.cancellationToken.clearCancelAction();
            }

            // Close dual progress dialog when workflow completes or fails
            if (progressDialog != null) {
                if (cancelGate.isCancelled()) {
                    // The stage is released: this is the acknowledgement the dialog has been
                    // waiting for since Cancel was pressed (it does not close on its own).
                    progressDialog.acknowledgeCancelled("Canceled - the microscope has stopped");
                } else if (error != null) {
                    Platform.runLater(() -> progressDialog.showError("Workflow failed: " + error.getMessage()));
                } else if (!result) {
                    Throwable failure = lastAnnotationFailure;
                    String why = failure != null && failure.getMessage() != null
                            ? failure.getMessage()
                            : "Workflow stopped unexpectedly";
                    Platform.runLater(() -> progressDialog.showError(why));
                }
                // Dialog will auto-close after completion or error display
            }
        });
    }

    /**
     * Performs acquisition for a single annotation.
     *
     * <p>This method:
     * <ul>
     *   <li>Builds the acquisition command with all parameters</li>
     *   <li>Starts the acquisition on the microscope</li>
     *   <li>Monitors progress with cancellation support</li>
     * </ul>
     *
     * @param annotation The annotation to acquire
     * @param angleExposures Rotation angles for this acquisition
     * @return CompletableFuture with true if successful, false if failed/cancelled
     */
    private CompletableFuture<Boolean> performSingleAnnotationAcquisition(
            PathObject annotation,
            List<AngleExposure> angleExposures,
            DualProgressDialog progressDialog,
            CancelGate cancelGate) {

        return CompletableFuture.supplyAsync(() -> {
            try {
                logger.info("Starting acquisition for annotation: {}", annotation.getName());
                final long preparedFrom = System.nanoTime();

                // Get configuration file path
                String configFileLocation = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configFileLocation);

                // Extract modality base name
                String acquisitionFolder = state.projectInfo.getAcquisitionFolder();
                String baseModality = state.sample.modality();

                // Get WSI pixel size using explicit hardware configuration
                double WSI_pixelSize_um;
                try {
                    WSI_pixelSize_um = configManager.getPixelSize(state.sample.objective(), state.sample.detector());
                    logger.debug(
                            "Using explicit hardware config: obj={}, det={}, px={}",
                            state.sample.objective(),
                            state.sample.detector(),
                            WSI_pixelSize_um);
                } catch (IllegalArgumentException e) {
                    throw new RuntimeException("Failed to get pixel size for selected hardware configuration: "
                            + baseModality + "/" + state.sample.objective() + "/" + state.sample.detector() + " - "
                            + e.getMessage());
                }

                // Use the actual sample name from projectInfo (derived from project folder)
                // This ensures the path matches where tiles were written
                String actualSampleName = state.projectInfo.getSampleName();

                // Resolution keys off the enhanced profile name (e.g. "Fluorescence_10x"),
                // NOT the base modality name ("Fluorescence"). Profiles are indexed by the
                // enhanced key and so is the per-profile channel library lookup.
                String profileKey = qupath.ext.qpsc.config.ObjectiveUtils.createEnhancedFolderName(
                        state.sample.modality(), state.sample.objective());

                // Refuse to start if the user actively deselected every channel on a
                // channel-based modality -- surfacing this as a clear error beats silently
                // falling back to library defaults (which is what the same empty map means
                // when it comes from a non-channel UI).
                if (ChannelResolutionService.isEmptySelectionForChannelBasedModality(
                        profileKey, state.sample.objective(), state.sample.detector(), state.angleOverrides)) {
                    throw new RuntimeException("No fluorescence channels selected. Enable at least one channel "
                            + "in the acquisition dialog, or uncheck 'Customize channel selection' "
                            + "to use the library defaults.");
                }

                // Resolve per-channel sequence for channel-based modalities (widefield IF).
                // Returns empty list for angle-based modalities, in which case
                // the builder falls through to the standard angle path. The focus
                // channel (if any) is moved to position 0 so it's collected first
                // per tile and AF runs against the same hardware state.
                List<ChannelExposure> channelExposures = ChannelResolutionService.resolve(
                        profileKey,
                        state.sample.objective(),
                        state.sample.detector(),
                        state.angleOverrides,
                        state.focusChannelId);

                // Build acquisition configuration using shared builder
                AcquisitionConfigurationBuilder.AcquisitionConfiguration config =
                        AcquisitionConfigurationBuilder.buildConfiguration(
                                state.sample,
                                configFileLocation,
                                acquisitionFolder,
                                annotation.getName(),
                                angleExposures,
                                channelExposures,
                                state.sample.projectsFolder().getAbsolutePath(),
                                actualSampleName, // Use actual sample name from project folder
                                WSI_pixelSize_um,
                                state.wbMode,
                                state.saveRawTiles);

                // Apply user's explicit white balance mode choice (required)
                if (state.wbMode != null) {
                    config.commandBuilder().wbMode(state.wbMode);
                } else {
                    throw new IllegalStateException("White balance mode must be explicitly selected. "
                            + "The acquisition dialog should always provide a wbMode value.");
                }

                // Per-channel intensity overrides (widefield IF / BF+IF). Empty map
                // means "use YAML defaults" and produces no CLI flag.
                if (state.channelIntensityOverrides != null) {
                    config.commandBuilder().channelIntensityOverrides(state.channelIntensityOverrides);
                }

                // Focus channel for AF / first-collection ordering. Null means
                // "no preference" and produces no CLI flag.
                config.commandBuilder().focusChannel(state.focusChannelId);
                // Dedicated focus channel at its own exposure (opt-in). A slow camera at the
                // acquisition exposure makes every focus step that long; focus needs contrast only.
                if (state.dedicatedFocusChannel != null) {
                    config.commandBuilder()
                            .dedicatedFocusChannel(
                                    state.dedicatedFocusChannel.channelId(),
                                    state.dedicatedFocusChannel.exposureMs(),
                                    state.dedicatedFocusChannel.intensity());
                }

                // Autofocus strategy override (from Advanced panel dropdown).
                // Null means "use YAML default" and produces no CLI flag.
                config.commandBuilder().afStrategy(state.afStrategy);

                // Per-tile snap-loop inner axis (loop-order toggle).
                // Null means "use per-modality default" and produces no CLI flag.
                config.commandBuilder().innerAxis(state.innerAxis);

                logger.info("Acquisition parameters for {}:", annotation.getName());
                logger.info("  Config: {}", configFileLocation);
                logger.info("  Sample: {}", actualSampleName);
                logger.info(
                        "  Hardware: {} / {} @ {} um/px",
                        config.objective(),
                        config.detector(),
                        config.WSI_pixelSize_um());
                logger.info(
                        "  Autofocus: {} tiles, {} steps, {} um range",
                        config.afTiles(),
                        config.afSteps(),
                        config.afRange());
                logger.info("  Processing: {}", config.processingSteps());
                logger.info("  White balance: wbMode={}", state.wbMode);
                if (config.bgEnabled()) {
                    logger.info("  Background correction: {} method from {}", config.bgMethod(), config.bgFolder());
                }
                if (angleExposures != null && !angleExposures.isEmpty()) {
                    logger.info("  Angles: {}", angleExposures);
                }
                // Let the modality handler configure builder flags (e.g., no debayer for LSM)
                ModalityRegistry.getHandler(baseModality).configureCommandBuilder(config.commandBuilder());
                // Multi-slide batches park the stage on the region they just acquired
                // rather than on an inherited "starting position" from another slide.
                config.commandBuilder().batchAcquire(state.batchAcquire);

                String commandString = config.commandBuilder().buildSocketMessage();
                MinorFunctions.saveAcquisitionCommand(
                        commandString,
                        state.sample.projectsFolder().getAbsolutePath(),
                        actualSampleName, // Use actual sample name from project folder
                        acquisitionFolder,
                        annotation.getName());

                // Write acquisition metadata for recovery workflow (idempotent per scan type)
                // The name images are given (as the stitch names them), not the project folder.
                String imageSampleName = state.sample.sampleName() != null
                                && !state.sample.sampleName().isBlank()
                        ? state.sample.sampleName()
                        : actualSampleName;
                writeAcquisitionInfo(
                        state.projectInfo.getTempTileDirectory(),
                        imageSampleName,
                        getParentImageName(),
                        baseModality,
                        state.sample.objective(),
                        getParentFlipX(),
                        getParentFlipY(),
                        state.sample.detector());

                // MDA export: write MM-compatible sibling files next to TileConfiguration.txt
                // and build the per-annotation AcquisitionPlan for the live dimension panel.
                // Failures here must NOT abort acquisition -- log a WARN and continue with a
                // null plan so the monitor loop still drives the aggregate progress bar.
                AcquisitionPlan acquisitionPlan = null;
                Path mdaSettingsPath = null;
                try {
                    Path regionDir = Paths.get(state.projectInfo.getTempTileDirectory(), annotation.getName());
                    List<TileStagePos> tiles = readTilesFromConfig(regionDir);
                    Map<String, Channel> channelLibrary = resolveChannelLibrary(profileKey);
                    MdaRequestBuilder.Built built = MdaRequestBuilder.build(
                            regionDir,
                            annotation.getName(),
                            state.sample,
                            config.commandBuilder(),
                            tiles,
                            configManager,
                            channelLibrary);
                    MdaWriteResult mdaResult = MdaSettingsWriter.write(built.request());
                    acquisitionPlan = built.plan();
                    mdaSettingsPath = mdaResult.settingsFile();
                    logger.info(
                            "Wrote MDA export for {}: {} ({} positions, {} channels, {} z, {} angles, {} timepoints)",
                            annotation.getName(),
                            mdaSettingsPath,
                            acquisitionPlan.nPositions(),
                            acquisitionPlan.chCount(),
                            acquisitionPlan.zCount(),
                            acquisitionPlan.angleCount(),
                            acquisitionPlan.timepoints());
                } catch (IOException | RuntimeException mdaEx) {
                    logger.warn(
                            "MDA export failed for {}: {} -- acquisition will continue without MDA files.",
                            annotation.getName(),
                            mdaEx.getMessage(),
                            mdaEx);
                    acquisitionPlan = null;
                    mdaSettingsPath = null;
                }

                // Tissue scoring thresholds, the macro-image scan and the preferred first
                // autofocus tile. Computed before the Z hint because the hint is applied at
                // that tile.
                double wsiTissueThreshold = 0.15;
                int wsiWhiteThreshold = 230;
                int wsiDarkThreshold = 20;
                WsiTileScan afScan = null;
                int afPreferredTile = -1;
                if (!qupath.ext.qpsc.preferences.AutofocusPolicy.offForAcquisition()) {
                    try {
                        Map<String, Object> afParams = configManager.getAutofocusParams(state.sample.objective());
                        if (afParams != null) {
                            if (afParams.get("wsi_tissue_threshold") instanceof Number)
                                wsiTissueThreshold = ((Number) afParams.get("wsi_tissue_threshold")).doubleValue();
                            if (afParams.get("wsi_tissue_white_threshold") instanceof Number)
                                wsiWhiteThreshold = ((Number) afParams.get("wsi_tissue_white_threshold")).intValue();
                            if (afParams.get("wsi_tissue_dark_threshold") instanceof Number)
                                wsiDarkThreshold = ((Number) afParams.get("wsi_tissue_dark_threshold")).intValue();
                        }
                        // One macro-image scan serves the preferred tile, the allow-list and
                        // the survey.
                        afScan = prepareWsiTileScan(annotation);
                        afPreferredTile =
                                findBestAfTileFromWSI(afScan, wsiTissueThreshold, wsiWhiteThreshold, wsiDarkThreshold);
                    } catch (Exception e) {
                        logger.debug("WSI tissue scoring skipped: {}", e.getMessage());
                    }
                }

                // Apply Z-focus prediction if model is ready (tilt correction). The server
                // applies the hint at its first autofocus tile, so predict there; the
                // annotation's centroid can be many millimetres away on a large region.
                if (state.transform != null) {
                    double[] hintPx = firstAutofocusPixel(afScan, afPreferredTile, annotation);
                    double[] stageCoords =
                            TransformationFunctions.transformQuPathFullResToStage(hintPx, state.transform);
                    double distFromLast = zFocusModel.distanceFromLastPoint(stageCoords[0], stageCoords[1]);

                    if (zFocusModel.canPredict(distFromLast)) {
                        zFocusModel.predictZ(stageCoords[0], stageCoords[1]).ifPresent(predictedZ -> {
                            // Sanity check: if prediction deviates too far from the last
                            // known good Z, the model may be extrapolating badly.
                            // Fall back to lastAcquisitionZ which is always a safe hint.
                            double referenceZ = lastAcquisitionZ != null ? lastAcquisitionZ : predictedZ;
                            double deviation = Math.abs(predictedZ - referenceZ);
                            if (deviation > 20.0) {
                                config.commandBuilder().hintZ(referenceZ);
                                logger.warn(
                                        "Z prediction {} um deviates {} um from last known Z {} um -- "
                                                + "using last known Z as hint",
                                        String.format("%.2f", predictedZ),
                                        String.format("%.1f", deviation),
                                        String.format("%.2f", referenceZ));
                            } else {
                                config.commandBuilder().hintZ(predictedZ);
                                logger.info(
                                        "Z-focus prediction for {}: {} um (from {} points, residual={} um, dist={} um)",
                                        annotation.getName(),
                                        String.format("%.2f", predictedZ),
                                        zFocusModel.getPointCount(),
                                        String.format("%.1f", zFocusModel.calculateResidualError()),
                                        String.format("%.0f", distFromLast));
                            }
                        });
                    } else if (slideFocusHint(stageCoords) != null) {
                        // No in-run prediction yet, but this slide has a focus surface measured
                        // at refinement time. That surface knows the slide's tilt, so it gives a
                        // starting Z that varies with WHERE the region is -- which the carried-
                        // forward scalar below cannot. This is the first annotation of a region
                        // and the first tile of it, which is exactly where the wide search runs
                        // and where a quarter of its results land more than 5 um out.
                        //
                        // A hint only. The server still autofocuses from here, and the
                        // MAX_FOCUS_STEP clamp still bounds a stale surface, so a wrong hint
                        // costs a slower search rather than an out-of-focus region.
                        Double surfaceHint = slideFocusHint(stageCoords);
                        config.commandBuilder().hintZ(surfaceHint);
                        logger.info(
                                "Using this slide's focus surface as the Z hint for {}: {} um "
                                        + "(tilt {} um/mm from {} points measured at refinement)",
                                annotation.getName(),
                                String.format("%.2f", surfaceHint),
                                String.format("%.2f", slideFocusSurface.tiltUmPerMm()),
                                slideFocusSurface.pointCount());
                    } else {
                        // No prediction available (first annotation or too far from known points).
                        // Prefer the last acquisition's final Z (which is near the actual focal
                        // plane) over the microscope's current Z (which may have drifted or been
                        // reset between acquisitions).
                        if (lastAcquisitionZ != null) {
                            config.commandBuilder().hintZ(lastAcquisitionZ);
                            logger.info(
                                    "Using last acquisition Z={} um as hint for {} (no prediction, carried forward)",
                                    String.format("%.2f", lastAcquisitionZ),
                                    annotation.getName());
                        } else {
                            try {
                                double currentZ = MicroscopeController.getInstance()
                                        .getSocketClient()
                                        .getStageXYZ()[2];
                                config.commandBuilder().hintZ(currentZ);
                                logger.info(
                                        "Using current Z={} um as hint for {} (first annotation)",
                                        String.format("%.2f", currentZ),
                                        annotation.getName());
                            } catch (Exception zEx) {
                                logger.debug("Could not get current Z for hint: {}", zEx.getMessage());
                            }
                        }
                    }
                }

                // The slide's setup focus points and the insert's sample-side limit: the server
                // keeps every tile's autofocus in a band around the Z the points predict.
                sendZReference(config.commandBuilder());

                // Score tiles from WSI to find best first AF position.
                // The WSI already shows tissue content at each tile location --
                // use this to avoid focusing on blank/white regions.
                if (!qupath.ext.qpsc.preferences.AutofocusPolicy.offForAcquisition()) {
                    try {
                        WsiTileScan scan = afScan;
                        int preferredTile = afPreferredTile;
                        if (preferredTile >= 0) {
                            config.commandBuilder().preferredAfTile(preferredTile);
                            logger.info(
                                    "WSI tissue scoring: preferred AF tile = {} for {}",
                                    preferredTile,
                                    annotation.getName());
                        }

                        // The allow-list: every tile holding tissue. The server never starts a
                        // focus search outside it. Sent whenever scoring ran, including when
                        // nothing qualified ("none"), so the server can tell "unscored" from
                        // "scored, glass everywhere".
                        List<Integer> tissueTiles =
                                findTissueTilesFromWSI(scan, wsiTissueThreshold, wsiWhiteThreshold, wsiDarkThreshold);
                        if (tissueTiles != null) {
                            if (preferredTile >= 0 && !tissueTiles.isEmpty() && !tissueTiles.contains(preferredTile)) {
                                // The preferred tile is the best-scoring one when none reached
                                // the threshold, so this cannot happen while the list is
                                // non-empty; guarantee the wire contract regardless.
                                tissueTiles = new ArrayList<>(tissueTiles);
                                tissueTiles.add(preferredTile);
                                tissueTiles.sort(null);
                            }
                            config.commandBuilder().afTissueTiles(tissueTiles);
                            if (tissueTiles.isEmpty()) {
                                logger.info(
                                        "WSI tissue scoring: 0/{} tiles hold >= {}% tissue for {}; no tile holds"
                                                + " tissue; the server will search only tile {}",
                                        scan == null ? 0 : scan.sites().size(),
                                        (int) (wsiTissueThreshold * 100),
                                        annotation.getName(),
                                        preferredTile);
                            } else {
                                logger.info(
                                        "WSI tissue scoring: {}/{} tiles hold >= {}% tissue for {}",
                                        tissueTiles.size(),
                                        scan.sites().size(),
                                        (int) (wsiTissueThreshold * 100),
                                        annotation.getName());
                            }
                        }

                        // Focus survey: measure the focus surface before the tile loop
                        // rather than discovering it tile by tile. Opt-in, 0 = off. Only
                        // with the focus surface on (it is what the points are fitted to;
                        // the server skips a survey without one) and autofocus on.
                        int surveyPoints = focusSurveyPointsToRequest(
                                QPPreferenceDialog.getFocusSurveyPoints(),
                                QPPreferenceDialog.getFocusSurfaceMode(),
                                qupath.ext.qpsc.preferences.AutofocusPolicy.offForAcquisition());
                        if (surveyPoints == 0 && QPPreferenceDialog.getFocusSurveyPoints() > 0) {
                            logger.debug(
                                    "Focus survey not requested for {}: the focus surface or autofocus is off",
                                    annotation.getName());
                        }
                        if (surveyPoints > 0) {
                            List<Integer> surveyTiles = findSpreadAfTilesFromWSI(
                                    scan,
                                    annotation.getName(),
                                    surveyPoints,
                                    wsiTissueThreshold,
                                    wsiWhiteThreshold,
                                    wsiDarkThreshold);
                            config.commandBuilder().focusSurvey(surveyPoints);
                            if (!surveyTiles.isEmpty()) {
                                config.commandBuilder().focusSurveyTiles(surveyTiles);
                                logger.info(
                                        "Focus survey: {} tiles for {} -> {}",
                                        surveyTiles.size(),
                                        annotation.getName(),
                                        surveyTiles);
                            } else {
                                // No usable list: the server spreads its own points over
                                // the tile grid and relies on its per-point tissue check.
                                logger.info(
                                        "Focus survey: no tiles could be scored for {}; "
                                                + "letting the server choose by spread",
                                        annotation.getName());
                            }
                        }
                    } catch (Exception e) {
                        logger.debug("WSI tissue scoring skipped: {}", e.getMessage());
                    }
                }

                // The command is final here (hint, autofocus tiles and survey applied): save it
                // as a runnable workflow step, and with "Save Workflow" stop at that.
                logger.info(
                        "Command for {} prepared in {} ms ({} tile region(s) read from the slide image for tissue"
                                + " scoring)",
                        annotation.getName(),
                        (System.nanoTime() - preparedFrom) / 1_000_000,
                        afScan != null ? afScan.scores().size() : 0);
                Path stepFile = recordWorkflowStep(
                        config, configFileLocation, actualSampleName, acquisitionFolder, annotation.getName());
                if (state.saveWorkflowOnly) {
                    if (stepFile == null) {
                        throw new IOException("Could not save the workflow step for " + annotation.getName()
                                + " (see the log); nothing was acquired");
                    }
                    logger.info("Saved workflow step for {} without acquiring: {}", annotation.getName(), stepFile);
                    qupath.ext.qpsc.ui.chain.WorkflowChainWindow.stepSaved(stepFile);
                    return true;
                }

                // Watch the stage position stream against this region's own stage bounds
                // for the length of the acquisition. StagePositionManager was already
                // polling twice a second for the Live Viewer and discarding every reading;
                // those readings are the only thing on this side that can notice the
                // controller's 0,0 moving, which no commanded-vs-reported check can see.
                armStageFrameWatchdog(annotation, config.bgFolder());
                try {
                    // A Cancel pressed while the command was being prepared must not be
                    // followed by the command. Checked here and again after the idle wait,
                    // which can take tens of seconds.
                    if (cancelGate.isCancelled()) {
                        logger.info(
                                "Canceled ({}) before the idle wait for {}; ACQUIRE not sent",
                                cancelGate.source(),
                                annotation.getName());
                        return false;
                    }

                    // The server owns one stage and marks a socket busy until the previous
                    // acquisition's thread has fully finished, retract and return move included.
                    // Sending before then gets BUSY:ACQUIRING; ask first, with a bound.
                    if (!MicroscopeController.getInstance().awaitServerIdle(SERVER_IDLE_WAIT_MS)) {
                        throw new IOException("The microscope server is still running a previous acquisition after "
                                + (SERVER_IDLE_WAIT_MS / 1000)
                                + " s. Cancel it from the server side, or restart the command server, "
                                + "before acquiring " + annotation.getName());
                    }

                    if (cancelGate.isCancelled()) {
                        logger.info(
                                "Canceled ({}) after the idle wait for {}; ACQUIRE not sent",
                                cancelGate.source(),
                                annotation.getName());
                        return false;
                    }

                    // Start acquisition
                    MicroscopeController.getInstance().startAcquisition(config.commandBuilder());

                    // Monitor progress
                    return monitorAcquisition(
                            annotation,
                            angleExposures,
                            channelExposures,
                            acquisitionPlan,
                            mdaSettingsPath,
                            progressDialog);
                } finally {
                    StageFrameWatchdog.getInstance().disarm();
                }

            } catch (Exception e) {
                logger.error("Acquisition failed for {}", annotation.getName(), e);
                lastAnnotationFailure = e;
                showAcquisitionError(annotation.getName(), e.getMessage());
                return false;
            }
        });
    }
    /**
     * Arms {@link StageFrameWatchdog} for one region, and cancels the acquisition if it trips.
     *
     * <p>The envelope is the region's own stage bounding box rather than the slide's, because a
     * slide box can straddle the stage origin -- slot 2 of the PPM quad holder does -- and a
     * re-zeroed controller reporting 0,0 would then look like it was sitting legally on the
     * slide. A region box never contains the origin in practice and is tight enough that a frame
     * shift of even a couple of millimetres shows.
     *
     * <p>Does nothing without a transform or a region ROI: an envelope that cannot be computed
     * is left unarmed rather than guessed at, since a wrong envelope would either cancel good
     * runs or watch nothing.
     *
     * <p>The spot where the run's background was collected is accepted too: the LC-PolScope drift
     * correction goes back there during the run, and it is usually outside the region.
     *
     * @param annotation the region about to be acquired
     * @param bgFolder   the run's background folder, or null
     */
    /**
     * Writes this region's acquisition as a runnable workflow step beside its command file.
     *
     * @return the step file, or null if it could not be written (logged; an acquisition goes on)
     */
    private Path recordWorkflowStep(
            AcquisitionConfigurationBuilder.AcquisitionConfiguration config,
            String configFileLocation,
            String sampleName,
            String scanType,
            String region) {
        try {
            Path file = qupath.ext.qpsc.controller.chain.WorkflowStep.record(
                    "existing_image",
                    config.commandBuilder().buildSocketMessage(),
                    state.sample.projectsFolder().getAbsolutePath(),
                    sampleName,
                    scanType,
                    region,
                    configFileLocation,
                    state.sample.modality(),
                    config.objective(),
                    config.detector(),
                    config.WSI_pixelSize_um(),
                    config.bgEnabled() ? config.bgFolder() : null);
            logger.info("Workflow step written: {}", file);
            return file;
        } catch (IOException | RuntimeException e) {
            logger.warn("Could not write the workflow step for {}: {}", region, e.getMessage());
            return null;
        }
    }

    private void armStageFrameWatchdog(PathObject annotation, String bgFolder) {
        if (state.transform == null || annotation == null || annotation.getROI() == null) {
            logger.debug("Stage frame watchdog not armed: no transform or no region ROI");
            return;
        }
        try {
            ROI roi = annotation.getROI();
            double[] topLeft = TransformationFunctions.transformQuPathFullResToStage(
                    new double[] {roi.getBoundsX(), roi.getBoundsY()}, state.transform);
            double[] botRight = TransformationFunctions.transformQuPathFullResToStage(
                    new double[] {roi.getBoundsX() + roi.getBoundsWidth(), roi.getBoundsY() + roi.getBoundsHeight()},
                    state.transform);
            StageFrameWatchdog.getInstance()
                    .arm(topLeft[0], topLeft[1], botRight[0], botRight[1], annotation.getName(), () -> {
                        Thread t = new Thread(
                                () -> {
                                    // Off the FX thread: CANC waits on the server's per-client
                                    // lock and can sit behind a tile capture for tens of seconds.
                                    try {
                                        stageFrameStopReason =
                                                StageFrameWatchdog.getInstance().suspectReason();
                                        logger.error(
                                                "Canceling the acquisition because the stage frame is no longer trustworthy");
                                        MicroscopeController.getInstance()
                                                .getSocketClient()
                                                .cancelAcquisition();
                                    } catch (Exception e) {
                                        logger.error("Could not cancel after a stage frame fault", e);
                                    }
                                },
                                "StageFrameCancelSender");
                        t.setDaemon(true);
                        t.start();
                    });
            // A single-slide run ends by returning the stage to where it started, and the server
            // now does that before its disk-only finishing work, while this check is still armed.
            try {
                double[] start = MicroscopeController.getInstance().getStagePositionXY();
                if (start != null && start.length == 2) {
                    StageFrameWatchdog.getInstance()
                            .allowSpot(
                                    start[0], start[1], "where the stage was at the start (the server returns there)");
                }
            } catch (Exception e) {
                logger.debug("Start position not added to the stage check: {}", e.toString());
            }
            double[] backgroundSpot = BackgroundSettingsReader.readStagePosition(bgFolder);
            if (backgroundSpot != null) {
                StageFrameWatchdog.getInstance()
                        .allowSpot(
                                backgroundSpot[0],
                                backgroundSpot[1],
                                "where the background in use was collected (drift correction visits)");
            }
        } catch (Exception e) {
            logger.warn("Could not arm the stage frame watchdog for {}: {}", annotation.getName(), e.getMessage());
        }
    }

    /**
     * Monitors acquisition progress with cancellation support.
     *
     * <p>This method:
     * <ul>
     *   <li>Calculates expected file count based on tiles and angles/channels</li>
     *   <li>Shows a progress bar with cancel button</li>
     *   <li>Polls the microscope server for status updates</li>
     *   <li>Handles user cancellation requests</li>
     * </ul>
     *
     * @param annotation The annotation being acquired
     * @param angleExposures Rotation angles for calculating expected files
     * @param channelExposures Channel list (for widefield IF); may be null or empty
     * @param acquisitionPlan Pre-built per-annotation plan for the live dimension panel; may be null when MDA export failed
     * @param mdaSettingsPath Path to the MDA settings file just written, or null when MDA export failed
     * @return true if completed successfully, false if canceled/failed
     * @throws IOException if communication with microscope fails
     */
    private boolean monitorAcquisition(
            PathObject annotation,
            List<AngleExposure> angleExposures,
            List<qupath.ext.qpsc.model.ChannelExposure> channelExposures,
            AcquisitionPlan acquisitionPlan,
            Path mdaSettingsPath,
            DualProgressDialog progressDialog)
            throws IOException {

        MicroscopeSocketClient socketClient = MicroscopeController.getInstance().getSocketClient();

        // Calculate expected files with retry logic to handle timing issues
        // Use tempTileDirectory from projectInfo which has the correct path (including actual sample name)
        String tileDirPath = Paths.get(state.projectInfo.getTempTileDirectory(), annotation.getName())
                .toString();

        // Try to count tiles with retry logic (3 attempts, 200ms delay)
        int tilesPerAngle = MinorFunctions.countExpectedTilesWithRetry(List.of(tileDirPath), 3, 200);

        // If count is still 0 after retries, estimate from annotation bounds
        if (tilesPerAngle == 0) {
            logger.warn("Could not count tiles from TileConfiguration file, estimating from annotation bounds");
            tilesPerAngle = estimateTileCount(annotation);
            logger.info("Estimated {} tiles for annotation {}", tilesPerAngle, annotation.getName());
        }

        // Steps per physical XY position: angle count (PPM) or channel
        // count (widefield IF), times the Z-plane count when Z-stack is
        // enabled. Python's acquisition workflow reports one progress
        // increment per snap, so total snaps per tile = channels *
        // n_z_planes (or angles * n_z_planes). Angles and channels are
        // mutually exclusive upstream so we take the max; if both are
        // zero/empty we fall back to 1 for a plain single-shot acquisition.
        int numChannelsForProgress = (channelExposures != null) ? channelExposures.size() : 0;
        int numAnglesForProgress = (angleExposures != null) ? angleExposures.size() : 0;
        int stepsPerPositionTmp = Math.max(1, Math.max(numChannelsForProgress, numAnglesForProgress));
        int nZPlanesForProgress = 1;
        if (PersistentPreferences.isZStackEnabled()) {
            double zRange = qupath.ext.qpsc.preferences.ZStackSelection.rangeUm();
            double zStep = PersistentPreferences.getZStackStep();
            if (zStep > 0) {
                nZPlanesForProgress = (int) Math.ceil(zRange / zStep) + 1;
                stepsPerPositionTmp *= nZPlanesForProgress;
            }
        }
        final int stepsPerPositionForProgress = stepsPerPositionTmp;
        final int zPlanesForProgress = nZPlanesForProgress;
        // A time-lapse repeats every position at each timepoint, and the server counts
        // every one of those files. Read from the same preferences as the command's
        // --timepoints/--interval (AcquisitionConfigurationBuilder).
        final int timepointsForProgress = PersistentPreferences.isTimeLapseEnabled()
                ? Math.max(1, PersistentPreferences.getTimeLapseTimepoints())
                : 1;
        final double intervalSecForProgress =
                timepointsForProgress > 1 ? PersistentPreferences.getTimeLapseIntervalSec() : 0.0;
        final int expectedFiles = tilesPerAngle * stepsPerPositionForProgress * timepointsForProgress;

        logger.info(
                "Expected files: {} ({} tiles x {} steps/position x {} timepoints; angles={}, channels={},"
                        + " z_planes={})",
                expectedFiles,
                tilesPerAngle,
                stepsPerPositionForProgress,
                timepointsForProgress,
                numAnglesForProgress,
                numChannelsForProgress,
                nZPlanesForProgress);

        // Create progress counter
        AtomicInteger progressCounter = new AtomicInteger(0);

        // Start tracking this annotation in the dual progress dialog.
        // Correct the steps-per-position now that channels are
        // resolved -- the initial call in processAnnotations could
        // only see angles. Idempotent when the value is unchanged.
        // Install the AcquisitionPlan + MDA path AFTER startAnnotation so the
        // panel renders from the first updateDimensions tick; startAnnotation
        // wipes mdaPathLabel, so re-applying both here keeps them visible.
        if (progressDialog != null && !progressDialog.isCancelled()) {
            final AcquisitionPlan planForUi = acquisitionPlan;
            final Path mdaPathForUi = mdaSettingsPath;
            Platform.runLater(() -> {
                progressDialog.setStepsPerPosition(stepsPerPositionForProgress);
                progressDialog.setTimeLapse(
                        timepointsForProgress,
                        intervalSecForProgress,
                        PersistentPreferences.getTimeLapseOrder(),
                        zPlanesForProgress);
                progressDialog.startAnnotation(annotation.getName(), expectedFiles);
                progressDialog.setAcquisitionPlan(planForUi);
                progressDialog.setLastMdaPath(mdaPathForUi);
            });
        }

        // Flag to track if we've read the acquisition metadata file
        AtomicBoolean metadataRead = new AtomicBoolean(false);
        // Flag to track if we're currently handling a manual focus request (to avoid showing multiple dialogs)
        AtomicBoolean handlingManualFocus = new AtomicBoolean(false);
        // One-shot latch for the time-lapse falling-behind warning. The server
        // re-sends the same warning on every poll until acquisition ends, so we
        // must show the modal + notification exactly once. Scoped to this
        // monitorAcquisition call, so it naturally resets for the next
        // annotation / acquisition.
        AtomicBoolean timeLapseWarningShown = new AtomicBoolean(false);

        // For tile viewer: track previous progress to detect new tiles
        final AtomicInteger lastTileProgress = new AtomicInteger(0);

        // Start live NDJSON poller so per-tile autofocus/saturation measurements appear
        // on the open slide's detections as acquisition progresses. The batch attachment
        // at the end still runs and catches anything the poller missed.
        java.nio.file.Path ndjsonPath = Paths.get(tileDirPath, "tile_measurements.ndjson");
        LiveTileMeasurementPoller livePoller = LiveTileMeasurementPoller.start(
                ndjsonPath, annotation.getName(), LIVE_POLL_EXECUTOR, getSessionHierarchy(), capturedImageData);

        try {
            // Monitor acquisition with regular status updates
            MicroscopeSocketClient.AcquisitionState finalState = socketClient.monitorAcquisition(
                    progress -> {
                        progressCounter.set(progress.current);
                        // Update dual progress dialog
                        if (progressDialog != null && !progressDialog.isCancelled()) {
                            Platform.runLater(() -> {
                                progressDialog.updateCurrentAnnotationProgress(progress.current);
                                progressDialog.updateDimensions((long) progress.current);
                            });
                        }

                        // Show acquired tile in Live Viewer (if enabled)
                        if (qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow.isShowTilesEnabled()
                                && progress.current > lastTileProgress.get()) {
                            lastTileProgress.set(progress.current);
                            findAndDisplayLatestTile(tileDirPath);
                        }

                        // Check for acquisition metadata file (only once)
                        if (!metadataRead.get() && progressDialog != null) {
                            java.nio.file.Path metadataPath =
                                    java.nio.file.Paths.get(tileDirPath, "acquisition_metadata.txt");
                            if (java.nio.file.Files.exists(metadataPath)) {
                                metadataRead.set(true);
                                try {
                                    java.util.List<String> lines = java.nio.file.Files.readAllLines(metadataPath);
                                    int timingWindowSize = 10;
                                    int afNTiles = 5; // Total AF positions (count, not interval)
                                    int totalTiles = 0;

                                    for (String line : lines) {
                                        if (line.startsWith("timing_window_size=")) {
                                            timingWindowSize =
                                                    Integer.parseInt(line.substring("timing_window_size=".length()));
                                        } else if (line.startsWith("af_n_tiles=")) {
                                            afNTiles = Integer.parseInt(line.substring("af_n_tiles=".length()));
                                        } else if (line.startsWith("total_tiles=")) {
                                            totalTiles = Integer.parseInt(line.substring("total_tiles=".length()));
                                        }
                                    }

                                    logger.info(
                                            "Read acquisition metadata: window={}, af_positions={}, total_tiles={}",
                                            timingWindowSize,
                                            afNTiles,
                                            totalTiles);

                                    // Update dialog with all timing parameters
                                    final int finalTimingWindow = timingWindowSize;
                                    final int finalAfNTiles = afNTiles;
                                    final int finalTotalTiles = totalTiles;
                                    Platform.runLater(() -> {
                                        progressDialog.setTimingWindowSize(finalTimingWindow);
                                        progressDialog.setAfNTiles(finalAfNTiles);
                                        if (finalTotalTiles > 0) {
                                            progressDialog.setTotalTilesForAnnotation(finalTotalTiles);
                                        }
                                    });
                                } catch (Exception e) {
                                    logger.warn("Failed to read acquisition metadata: {}", e.getMessage());
                                }
                            }
                        }
                    },
                    // Manual focus callback - delegates to shared ManualFocusHandler
                    retriesRemaining -> {
                        ManualFocusHandler.TimingCallback timing = progressDialog != null
                                ? new ManualFocusHandler.TimingCallback() {
                                    public void pauseTiming() {
                                        progressDialog.pauseTimingForManualFocus();
                                    }

                                    public void resumeTiming() {
                                        progressDialog.resumeTimingAfterManualFocus();
                                    }
                                }
                                : null;
                        ManualFocusHandler.handle(
                                socketClient,
                                retriesRemaining,
                                handlingManualFocus,
                                timing,
                                WorkflowDialogs::showManualFocusDialog);
                    },
                    // Hardware error callback - shows dialog with error details
                    errorMessage -> {
                        logger.warn("Hardware error during acquisition: {}", errorMessage);
                        if (progressDialog != null) {
                            progressDialog.pauseTimingForManualFocus();
                        }
                        try {
                            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                            final String[] userChoice = {"cancel"};
                            Platform.runLater(() -> {
                                try {
                                    userChoice[0] = showHardwareErrorDialog(
                                            errorMessage, progressDialog != null ? progressDialog.getStage() : null);
                                } finally {
                                    latch.countDown();
                                }
                            });
                            latch.await();
                            socketClient.acknowledgeHardwareError(userChoice[0]);
                            logger.info("User chose '{}' for hardware error recovery", userChoice[0]);
                        } catch (Exception e) {
                            logger.error("Error handling hardware error dialog", e);
                            try {
                                socketClient.acknowledgeHardwareError("cancel");
                            } catch (IOException ex) {
                                logger.error("Failed to send cancel for hardware error", ex);
                            }
                        }
                        if (progressDialog != null) {
                            progressDialog.resumeTimingAfterManualFocus();
                        }
                    },
                    // Time-lapse falling-behind warning callback. Fired at most
                    // once via the one-shot latch even though the server keeps
                    // re-sending the warning every poll.
                    warningMessage -> {
                        if (!timeLapseWarningShown.compareAndSet(false, true)) {
                            return;
                        }
                        logger.warn("Time-lapse falling behind: {}", warningMessage);
                        // Fire-and-forget on the FX thread: never await the modal
                        // on the monitor thread or acquisition polling stalls.
                        Platform.runLater(() -> {
                            Alert alert = new Alert(Alert.AlertType.WARNING);
                            alert.setTitle("Time-lapse falling behind");
                            alert.setHeaderText("Acquisition cannot keep pace with the requested interval");
                            alert.setContentText(warningMessage);
                            UIFunctions.showAlertOverParent(
                                    alert, progressDialog != null ? progressDialog.getStage() : null);
                        });
                        NotificationService.getInstance()
                                .notify(
                                        "Time-lapse falling behind",
                                        warningMessage,
                                        NotificationPriority.HIGH,
                                        NotificationEvent.ACQUISITION_WARNING);
                    },
                    // Saturation continue/cancel callback. The server has
                    // paused its acquisition thread on a saturation abort;
                    // this MUST block until the user decides and the choice
                    // has been sent back via acknowledgeSaturation().
                    saturationMessage -> {
                        logger.warn("Saturation limit hit during acquisition: {}", saturationMessage);
                        NotificationService.getInstance()
                                .notify(
                                        "Saturation limit exceeded",
                                        "Initial tiles are saturated -- acquisition paused, waiting for your decision.",
                                        NotificationPriority.HIGH,
                                        NotificationEvent.ACQUISITION_WARNING);
                        if (progressDialog != null) {
                            progressDialog.pauseTimingForManualFocus();
                        }
                        try {
                            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                            final String[] userChoice = {"cancel"};
                            Platform.runLater(() -> {
                                try {
                                    userChoice[0] = showSaturationDecisionDialog(
                                            saturationMessage,
                                            progressDialog != null ? progressDialog.getStage() : null);
                                } finally {
                                    latch.countDown();
                                }
                            });
                            latch.await();
                            socketClient.acknowledgeSaturation(userChoice[0]);
                            logger.info("User chose '{}' for saturation prompt", userChoice[0]);
                        } catch (Exception e) {
                            logger.error("Error handling saturation dialog", e);
                            try {
                                socketClient.acknowledgeSaturation("cancel");
                            } catch (IOException ex) {
                                logger.error("Failed to send cancel for saturation prompt", ex);
                            }
                        }
                        if (progressDialog != null) {
                            progressDialog.resumeTimingAfterManualFocus();
                        }
                    },
                    finishingNotice -> {
                        // The server has parked the stage and is only writing files. The stage
                        // is the operator's now (taking the slide out, switching the microscope
                        // off), so stop judging its position for this region: on 2026-11-21 a
                        // slide removed during the drift-corrected copies was taken for a stage
                        // re-zero and the finished run was canceled.
                        StageFrameWatchdog.getInstance().disarm();
                        logger.info(
                                "{}: microscope no longer needed; stage check off while the server finishes",
                                annotation.getName());
                        if (progressDialog != null) {
                            progressDialog.showFinishing(finishingNotice);
                        }
                        NotificationService.getInstance()
                                .notify(
                                        "Microscope no longer needed: " + annotation.getName(),
                                        finishingNotice,
                                        NotificationPriority.DEFAULT,
                                        NotificationEvent.ACQUISITION_COMPLETE);
                    },
                    500, // Poll every 500ms for responsive UI
                    ACQUISITION_TIMEOUT_MS);

            // Check final state
            switch (finalState) {
                case COMPLETED:
                    logger.info("Acquisition completed successfully for {}", annotation.getName());
                    // Finished data from here on: a cancel later in the run must not delete it.
                    state.regionsAcquired.add(annotation.getName());

                    // Count EVERY completed acquisition, not just the saturating ones -- this is
                    // the denominator the batch summary reports against.
                    SaturationSummaryDialog.noteAcquisitionComplete();

                    // Show saturation summary if any angles had saturation
                    String satSummary = socketClient.getFormattedSaturationSummary();
                    if (satSummary != null) {
                        logger.warn("Saturation detected during acquisition:\n{}", satSummary);
                        // Check for detailed saturation report file
                        String tileDir = java.nio.file.Paths.get(
                                        state.projectInfo.getTempTileDirectory(), annotation.getName())
                                .toString();
                        String reportPath = tileDir + java.io.File.separator + "saturation_report.json";
                        java.io.File reportFile = new java.io.File(reportPath);
                        // Multi-run batch: collect into one combined dialog shown at batch end instead
                        // of popping a per-acquisition dialog (a 4-slide run otherwise pops 4+).
                        if (SaturationSummaryDialog.isBatchActive()) {
                            String sampleLabel = state.sample.sampleName() + " (" + annotation.getName() + ")";
                            SaturationSummaryDialog.collect(
                                    sampleLabel, reportPath, satSummary, state.sample.modality());
                        } else if (reportFile.exists()) {
                            // Show detailed scrollable dialog with per-tile data
                            SaturationSummaryDialog.show(reportPath, satSummary, state.sample.modality());
                        } else {
                            // Fallback: use a proper dialog instead of a toast notification
                            // (toast notifications truncate long text)
                            Platform.runLater(() -> {
                                javafx.scene.control.Alert satAlert =
                                        new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
                                satAlert.setTitle("Saturation Detected");
                                satAlert.setHeaderText("Some tiles had saturated pixels");
                                javafx.scene.control.TextArea satText = new javafx.scene.control.TextArea(satSummary);
                                satText.setEditable(false);
                                satText.setWrapText(true);
                                satText.setPrefHeight(200);
                                satAlert.getDialogPane().setContent(satText);
                                satAlert.getDialogPane().setMinWidth(500);
                                // Scope modality to the acquire progress dialog so this
                                // fires DURING acquisition without grabbing app-wide input
                                // and blocking the multi-slide panel's Abort All.
                                if (progressDialog != null && progressDialog.getStage() != null) {
                                    satAlert.initModality(javafx.stage.Modality.WINDOW_MODAL);
                                    satAlert.initOwner(progressDialog.getStage());
                                }
                                DialogOwner.own(satAlert);
                                satAlert.showAndWait();
                            });
                        }
                    }

                    // Read per-tile measurements and attach to detection objects
                    try {
                        String tileDir2 = java.nio.file.Paths.get(
                                        state.projectInfo.getTempTileDirectory(), annotation.getName())
                                .toString();
                        String measurementsPath = tileDir2 + java.io.File.separator + "tile_measurements.json";
                        java.io.File measurementsFile = new java.io.File(measurementsPath);
                        if (measurementsFile.exists()) {
                            String measurementsJson = new String(
                                    java.nio.file.Files.readAllBytes(measurementsFile.toPath()),
                                    java.nio.charset.StandardCharsets.UTF_8);
                            attachTileMeasurements(annotation, measurementsJson);
                        }
                    } catch (Exception e) {
                        logger.warn("Could not load tile measurements: {}", e.getMessage());
                    }

                    // Persist the populated tile measurements to the project so they
                    // survive close/reopen. Tile detections are otherwise ephemeral
                    // (regenerated from annotation bounds on next open) and the
                    // measurements just attached would be lost on the next session.
                    saveSessionEntry("tile measurements for " + annotation.getName());

                    return true;

                case CANCELLED:
                    String frameReason = stageFrameStopReason;
                    if (frameReason != null) {
                        // QPSC canceled it, not the operator: report it as the failure it is.
                        throw new RuntimeException("Stopped by the stage position check: " + frameReason);
                    }
                    logger.info("Acquisition was canceled for {}", annotation.getName());
                    // User clicked cancel - no error notification needed, dialog already shows state
                    if (progressDialog != null && progressDialog.isCancelled()) {
                        logger.info("Cancellation was initiated via dual progress dialog");
                    }
                    return false;

                case FAILED:
                    // Get detailed failure message from server
                    String failureMessage = socketClient.getLastFailureMessage();
                    String errorDetails = failureMessage != null ? failureMessage : "Unknown server error";
                    logger.error("Server acquisition failed: {}", errorDetails);
                    throw new RuntimeException(
                            "Acquisition failed on server: " + ServerErrorText.summary(errorDetails));

                default:
                    logger.warn("Unexpected acquisition state: {}", finalState);
                    return false;
            }

        } catch (InterruptedException e) {
            logger.error("Acquisition monitoring interrupted", e);
            throw new RuntimeException(e);
        } finally {
            // Stop the live NDJSON poller -- runs one final synchronous tick
            // to catch any tail entries before the batch attachment runs.
            LiveTileMeasurementPoller.stop(livePoller);
        }
    }

    /**
     * Launches stitching for a completed acquisition.
     *
     * <p>Stitching is performed asynchronously on a dedicated thread to:
     * <ul>
     *   <li>Allow the next acquisition to start immediately</li>
     *   <li>Prevent UI blocking during intensive stitching operations</li>
     *   <li>Process stitching jobs sequentially to manage resources</li>
     * </ul>
     *
     * @param annotation The annotation that was acquired
     * @param angleExposures Rotation angles used in acquisition
     */
    private void launchStitching(PathObject annotation, List<AngleExposure> angleExposures) {

        if (qupath.ext.qpsc.acquisition.TilingUtilities.isPositionList(annotation)) {
            // A Points annotation is a list of positions to revisit, not an area: its tiles are
            // far apart and a stitched image would be mostly empty. The tiles stay on disk.
            java.nio.file.Path tiles =
                    java.nio.file.Paths.get(state.projectInfo.getTempTileDirectory(), annotation.getName());
            logger.info("Points annotation {}: not stitched; tiles kept in {}", annotation.getName(), tiles);
            Platform.runLater(() -> Dialogs.showInfoNotification(
                    "Acquisition", "Positions of " + annotation.getName() + " acquired (not stitched): " + tiles));
            return;
        }

        // Get required parameters for stitching
        String configFileLocation = QPPreferenceDialog.getMicroscopeConfigFileProperty();
        MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configFileLocation);

        // Use the same hardware-specific pixel size calculation as was used for acquisition
        String baseModality = state.sample.modality().replaceAll("(_\\d+)$", "");
        String objective = state.sample.objective();
        String detector = state.sample.detector();

        double WSI_pixelSize_um;
        try {
            WSI_pixelSize_um = configManager.getPixelSize(objective, detector);
            logger.info(
                    "Using stitching WSI pixel size for {}/{}/{}: {} um",
                    baseModality,
                    objective,
                    detector,
                    WSI_pixelSize_um);
        } catch (IllegalArgumentException e) {
            logger.error("Failed to determine pixel size for stitching: {}", e.getMessage());
            Platform.runLater(() -> UIFunctions.notifyUserOfError(
                    "Cannot determine pixel size for hardware: " + baseModality + "/" + objective + "/" + detector
                            + "\n\nPlease check configuration. This should match the acquisition hardware settings.",
                    "Configuration Error"));
            return;
        }
        @SuppressWarnings("unchecked")
        Project<BufferedImage> project = (Project<BufferedImage>) state.projectInfo.getCurrentProject();

        ModalityHandler handler = ModalityRegistry.getHandler(state.sample.modality());

        // Calculate offset for this annotation (for metadata)
        double[] offset = TransformationFunctions.calculateAnnotationOffsetFromSlideCorner(annotation, state.transform);
        logger.info("Annotation {} offset from slide corner: ({}, {}) um", annotation.getName(), offset[0], offset[1]);

        // Derive projectsFolder from tempTileDirectory
        // tempTileDirectory structure: projectsFolder/sampleName/modeWithIndex
        String tempTileDir = state.projectInfo.getTempTileDirectory();
        java.nio.file.Path projectsFolder =
                java.nio.file.Paths.get(tempTileDir).getParent().getParent();
        logger.debug("Derived projectsFolder for stitching: {}", projectsFolder);

        // Show the job as QUEUED in the stitching queue window now: the single stitching thread
        // may be busy with an earlier region (or an earlier slide) for minutes before it gets here.
        String stitchJobId = state.projectInfo.getSampleName() + " - " + annotation.getName();
        qupath.ext.qpsc.ui.acquisition.StitchingQueueWindow.enqueue(stitchJobId, stitchJobId);
        // Predict the job from its tile folders (a header per folder) off this thread, so the
        // queue window can say when everything queued will be done before the job starts.
        java.nio.file.Path predictDir = java.nio.file.Paths.get(tempTileDir, annotation.getName());
        CompletableFuture.runAsync(() -> qupath.ext.qpsc.ui.acquisition.StitchingQueueWindow.setPrediction(
                stitchJobId,
                StitchTimePrediction.jobSeconds(
                        predictDir,
                        qupath.ext.qpsc.stitching.StitchingConfiguration.getStandardConfiguration()
                                .compressionType(),
                        QPPreferenceDialog.getStitchingConcurrency(),
                        QPPreferenceDialog.getTileRegistrationEnabled())));

        // Create stitching future - use projectInfo.getSampleName() for correct folder path
        // Pass the dualProgressDialog so stitching status is shown in the unified progress window
        CompletableFuture<Void> stitchFuture = StitchingHelper.performAnnotationStitching(
                annotation,
                state.sample,
                state.projectInfo.getAcquisitionFolder(),
                angleExposures,
                WSI_pixelSize_um,
                gui,
                project,
                STITCH_EXECUTOR,
                handler,
                // Use the transform CAPTURED in the workflow state, not the live
                // MicroscopeController transform. Stitching runs asynchronously and the
                // workflow's cleanup nulls the live transform (setCurrentTransform(null)),
                // so re-fetching it here races with cleanup and NPEs on long acquisitions.
                // state.transform is immutable for the run and is what every other site
                // in this class uses (e.g. the offset calc just above at line ~1524).
                state.transform,
                state.projectInfo.getSampleName(),
                projectsFolder.toString(),
                dualProgressDialog,
                parentEntry,
                new StitchingHelper.StitchingOptions(
                        state.stitchingOrganization,
                        state.splitChannelIds,
                        state.alignmentChannelIds,
                        state.focusChannelId),
                new StitchingHelper.ImportContext(state.pipelinedBatchAcquire, state.importedEntries));

        state.stitchingFutures.add(stitchFuture);
        logger.info("Launched stitching for annotation: {}", annotation.getName());
    }

    /**
     * Estimates tile count based on annotation bounds and camera FOV.
     * This is used as a fallback when TileConfiguration files are not available.
     *
     * @param annotation The annotation to estimate tiles for
     * @return Estimated number of tiles (minimum 1)
     */
    /**
     * Shows a hardware error dialog with the error message in a scrollable text area.
     * Called on the FX Application Thread.
     *
     * @param errorMessage The hardware error details
     * @return User's choice: "retry", "skip", or "cancel"
     */
    public static String showHardwareErrorDialog(String errorMessage, javafx.stage.Window owner) {
        // System beep
        try {
            java.awt.Toolkit.getDefaultToolkit().beep();
        } catch (Exception e) {
            // Ignore
        }

        // Push notification
        qupath.ext.qpsc.service.notification.NotificationService.getInstance()
                .notify(
                        "Hardware Error - Acquisition Paused",
                        "A hardware communication error occurred. Acquisition is paused and waiting for user intervention.",
                        qupath.ext.qpsc.service.notification.NotificationPriority.URGENT,
                        qupath.ext.qpsc.service.notification.NotificationEvent.ACQUISITION_ERROR);

        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
        alert.setTitle("Hardware Error During Acquisition");
        alert.setHeaderText("A hardware communication error occurred.\n"
                + "The acquisition is paused. You can fix the issue in Micro-Manager\n"
                + "and retry, skip this tile, or cancel the acquisition.");

        // Scrollable error details
        javafx.scene.control.TextArea textArea = new javafx.scene.control.TextArea(errorMessage);
        textArea.setEditable(false);
        textArea.setWrapText(true);
        textArea.setMaxWidth(Double.MAX_VALUE);
        textArea.setMaxHeight(200);
        textArea.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");

        javafx.scene.layout.VBox content = new javafx.scene.layout.VBox(8);
        content.getChildren()
                .addAll(
                        new javafx.scene.control.Label("Error details:"),
                        textArea,
                        new javafx.scene.control.Label(
                                "Check the device connection in Micro-Manager before retrying."));
        alert.getDialogPane().setContent(content);
        alert.getDialogPane().setMinWidth(550);

        // Custom buttons
        javafx.scene.control.ButtonType retryButton =
                new javafx.scene.control.ButtonType("Retry", javafx.scene.control.ButtonBar.ButtonData.YES);
        javafx.scene.control.ButtonType skipButton =
                new javafx.scene.control.ButtonType("Skip Tile", javafx.scene.control.ButtonBar.ButtonData.NO);
        javafx.scene.control.ButtonType cancelButton = new javafx.scene.control.ButtonType(
                "Cancel Acquisition", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(retryButton, skipButton, cancelButton);

        // Scope modality to the acquire progress dialog so this pause-and-decide
        // prompt blocks only that window, not the whole app -- the multi-slide
        // panel's Abort All stays reachable while acquisition is paused.
        if (owner != null) {
            alert.initModality(javafx.stage.Modality.WINDOW_MODAL);
            alert.initOwner(owner);
        }
        DialogOwner.own(alert);
        java.util.Optional<javafx.scene.control.ButtonType> result = alert.showAndWait();
        if (result.isPresent()) {
            if (result.get() == retryButton) return "retry";
            if (result.get() == skipButton) return "skip";
        }
        return "cancel";
    }

    /**
     * Shows the saturation continue/cancel decision dialog. Called on the FX
     * Application Thread. The server has paused its acquisition thread and
     * stays paused until this returns and the choice is acknowledged.
     *
     * @param saturationMessage The saturation-abort reason from the server
     * @return User's choice: "continue" (acquire anyway) or "cancel"
     */
    public static String showSaturationDecisionDialog(String saturationMessage, javafx.stage.Window owner) {
        try {
            java.awt.Toolkit.getDefaultToolkit().beep();
        } catch (Exception e) {
            // Ignore
        }

        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
        alert.setTitle("Saturation Limit Exceeded");
        alert.setHeaderText("The initial tiles are saturated.\n"
                + "Acquisition is paused. Continuing will produce data that cannot\n"
                + "be background-corrected on the saturated angles.");

        // Scrollable saturation details
        javafx.scene.control.TextArea textArea = new javafx.scene.control.TextArea(saturationMessage);
        textArea.setEditable(false);
        textArea.setWrapText(true);
        textArea.setMaxWidth(Double.MAX_VALUE);
        textArea.setMaxHeight(200);
        textArea.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");

        javafx.scene.layout.VBox content = new javafx.scene.layout.VBox(8);
        content.getChildren()
                .addAll(
                        new javafx.scene.control.Label("Saturation details:"),
                        textArea,
                        new javafx.scene.control.Label("Recommended: cancel, lower the White Balance Target Intensity, "
                                + "recalibrate, then re-acquire."));
        alert.getDialogPane().setContent(content);
        alert.getDialogPane().setMinWidth(550);

        // Custom buttons
        javafx.scene.control.ButtonType continueButton =
                new javafx.scene.control.ButtonType("Continue anyway", javafx.scene.control.ButtonBar.ButtonData.YES);
        javafx.scene.control.ButtonType cancelButton = new javafx.scene.control.ButtonType(
                "Cancel acquisition", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(continueButton, cancelButton);

        // The override is the risky choice: paint it red, and make Cancel the
        // default so an accidental Enter does not push past the saturation guard.
        javafx.scene.control.Button continueNode =
                (javafx.scene.control.Button) alert.getDialogPane().lookupButton(continueButton);
        if (continueNode != null) {
            qupath.ext.qpsc.ui.style.Fill.DANGER.apply(continueNode);
            continueNode.setDefaultButton(false);
        }
        javafx.scene.control.Button cancelNode =
                (javafx.scene.control.Button) alert.getDialogPane().lookupButton(cancelButton);
        if (cancelNode != null) {
            cancelNode.setDefaultButton(true);
        }

        // Scope modality to the acquire progress dialog so this pause-and-decide
        // prompt blocks only that window, not the whole app -- the multi-slide
        // panel's Abort All stays reachable while acquisition is paused.
        if (owner != null) {
            alert.initModality(javafx.stage.Modality.WINDOW_MODAL);
            alert.initOwner(owner);
        }
        DialogOwner.own(alert);
        java.util.Optional<javafx.scene.control.ButtonType> result = alert.showAndWait();
        if (result.isPresent() && result.get() == continueButton) {
            return "continue";
        }
        return "cancel";
    }

    /**
     * Delegates to {@link qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow#scanAndShowLatestTile(String)}
     * which handles both rotation (angle subdirectory) and non-rotation
     * (tiles directly in the annotation folder) layouts.
     */
    private void findAndDisplayLatestTile(String tileDirPath) {
        qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow.scanAndShowLatestTile(tileDirPath);
    }

    private int estimateTileCount(PathObject annotation) {
        try {
            // Get annotation bounds in image pixels
            double annWidth = annotation.getROI().getBoundsWidth();
            double annHeight = annotation.getROI().getBoundsHeight();

            // Get image pixel size from cached session data (viewer-independent)
            ImageData<?> imgData = capturedImageData != null ? capturedImageData : gui.getImageData();
            if (imgData == null) {
                logger.debug("No image data available for tile count estimate");
                return 1;
            }
            double imagePixelSize = imgData.getServer().getPixelCalibration().getAveragedPixelSizeMicrons();

            // Convert to microns
            double annWidthUm = annWidth * imagePixelSize;
            double annHeightUm = annHeight * imagePixelSize;

            // Get camera FOV from configuration
            double[] fovUm = MicroscopeController.getInstance()
                    .getCameraFOVFromConfig(state.sample.modality(), state.sample.objective(), state.sample.detector());

            double fovXUm = fovUm[0];
            double fovYUm = fovUm[1];

            // The tiles the tiler makes for this shape (its own grid and keep-test), in image pixels
            double overlapPercent = QPPreferenceDialog.getTileOverlapPercentProperty();
            int totalTiles = Math.max(
                    1,
                    TilingUtilities.countAnnotationTiles(
                            annotation.getROI(), fovXUm / imagePixelSize, fovYUm / imagePixelSize, overlapPercent));

            logger.info(
                    "Tile estimate: annotation {}x{} um, FOV {}x{} um, overlap {}% = {} tiles",
                    Math.round(annWidthUm),
                    Math.round(annHeightUm),
                    Math.round(fovXUm),
                    Math.round(fovYUm),
                    Math.round(overlapPercent),
                    totalTiles);

            return totalTiles;

        } catch (Exception e) {
            logger.error("Failed to estimate tile count, defaulting to 1", e);
            return 1; // Safe default to prevent division by zero
        }
    }

    /**
     * Reorders annotations to prioritize the one containing the refinement tile.
     *
     * <p>If a refinement tile was selected during alignment, this method finds the
     * annotation that contains that tile and moves it to the front of the acquisition
     * list. This ensures the sample is already in focus from the alignment when
     * the first annotation is acquired.
     */
    private void prioritizeRefinementAnnotation() {
        if (state.refinementTile == null) {
            logger.debug("No refinement tile to prioritize");
            return;
        }

        // Find the annotation that contains the refinement tile
        PathObject parentAnnotation = state.refinementTile.getParent();

        if (parentAnnotation == null) {
            logger.warn("Refinement tile has no parent annotation");
            return;
        }

        // Check if this annotation is in our list
        int annotationIndex = state.annotations.indexOf(parentAnnotation);

        if (annotationIndex == -1) {
            logger.warn(
                    "Refinement tile's parent annotation '{}' not found in acquisition list",
                    parentAnnotation.getName());
            return;
        }

        if (annotationIndex == 0) {
            logger.info("Refinement annotation '{}' is already first in acquisition order", parentAnnotation.getName());
            return;
        }

        // Move the annotation to the front
        state.annotations.remove(annotationIndex);
        state.annotations.add(0, parentAnnotation);

        logger.info(
                "Prioritized annotation '{}' to be acquired first (contains refinement tile '{}')",
                parentAnnotation.getName(),
                state.refinementTile.getName());
    }

    // UI notification methods

    /**
     * Shows initial notification about acquisition start.
     */
    private void showAcquisitionStartNotification(List<AngleExposure> angleExposures) {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("Acquisition Progress");
            alert.setHeaderText("Starting acquisition workflow");
            alert.setContentText(String.format(
                    "Processing %d annotations with %d rotation angles each.\n"
                            + "This may take several minutes per annotation.",
                    state.annotations.size(),
                    angleExposures == null || angleExposures.isEmpty() ? 1 : angleExposures.size()));
            DialogOwner.own(alert);
            alert.show();

            // Auto-close after 3 seconds
            javafx.animation.PauseTransition pause =
                    new javafx.animation.PauseTransition(javafx.util.Duration.seconds(3));
            pause.setOnFinished(e -> alert.close());
            pause.play();
        });
    }

    /**
     * Shows progress notification for current annotation.
     */
    private void showProgressNotification(int current, int total, String annotationName) {
        Platform.runLater(() -> {
            if (state.saveWorkflowOnly) {
                Dialogs.showInfoNotification(
                        "Saving Workflow",
                        String.format("Saving workflow step %d of %d: %s", current, total, annotationName));
                return;
            }
            String message = String.format("Acquiring annotation %d of %d: %s", current, total, annotationName);
            Dialogs.showInfoNotification("Acquisition Progress", message);
        });
    }

    /**
     * Safely retrieves the dialog from the CompletableFuture with timeout handling.
     *
     * <p>Timeout is generous (60s) because if the workflow just auto-created or
     * auto-opened a flipped duplicate via ImageFlipHelper, the JavaFX thread is
     * busy loading the new SVS image data via TransformedServerBuilder. Opening
     * a freshly-created flipped duplicate can pin the JavaFX thread for ~9 seconds,
     * so a short budget would trip a spurious TimeoutException and abort the
     * entire acquisition right after tile generation completed.
     */
    private DualProgressDialog getDialogSafely(CompletableFuture<DualProgressDialog> dialogSetup) {
        try {
            return dialogSetup.get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            logger.error("Failed to setup dual progress dialog", e);
            return null;
        }
    }

    /**
     * Reports a failed acquisition: a push notification first, then the modal dialog.
     *
     * <p>The push is the load-bearing half. This is the end of a run that may have been
     * unattended for hours, and {@link UIFunctions#notifyUserOfError} only logs and opens a
     * modal -- which nobody sees until they next sit down at the workstation. Without the push, a
     * long run that dies on a hardware error is found out only at next login; the same alert
     * channel that reports "slide acquired" must also report "slide failed".
     *
     * <p>Sent at URGENT rather than HIGH because, unlike the saturation and time-lapse
     * warnings, nothing continues after this: the region is over and the stage is idle.
     */
    private void showAcquisitionError(String annotationName, String errorMessage) {
        String advice = ServerErrorText.advice(errorMessage);
        String detail =
                (errorMessage == null ? "no error message" : errorMessage) + (advice != null ? "\n\n" + advice : "");
        try {
            qupath.ext.qpsc.service.notification.NotificationService.getInstance()
                    .notify(
                            "Acquisition Failed",
                            "Region \"" + annotationName + "\" failed and is not being retried.\n" + detail,
                            qupath.ext.qpsc.service.notification.NotificationPriority.URGENT,
                            qupath.ext.qpsc.service.notification.NotificationEvent.ACQUISITION_ERROR);
        } catch (Exception e) {
            // Never let the alert channel swallow the error it is reporting.
            logger.warn("Could not send acquisition-failure notification: {}", e.getMessage());
        }
        WorkflowDialogs.playWorkflowCompletionBeep();
        Platform.runLater(() -> UIFunctions.notifyUserOfError(
                "Acquisition failed for " + annotationName + ":\n\n" + detail, "Acquisition"));
    }

    /**
     * Shows notification that acquisition was canceled.
     * Not called for user-initiated cancellations, since the dialog already shows
     * cancellation state.
     */
    private void showCancellationNotification() {
        // User initiated cancellation - no error notification needed
        // Dual progress dialog already displays cancellation state
        logger.info("Acquisition canceled by user request");
    }

    /**
     * Returns the dual progress dialog for this acquisition manager.
     * This allows other components (like StitchingHelper) to update the dialog
     * with stitching status information.
     *
     * @return The DualProgressDialog, or null if not yet created
     */
    public DualProgressDialog getDualProgressDialog() {
        return dualProgressDialog;
    }

    // --- Acquisition metadata persistence for recovery workflow ---

    /**
     * Writes acquisition metadata to the scan type directory for use by the
     * Re-stitch Tiles recovery workflow.
     *
     * <p>Idempotent -- does nothing if the file already exists, since all
     * annotations within one scan type share the same metadata.
     *
     * @param scanTypeDir Path to the scan type directory (tempTileDirectory)
     * @param sampleName  The sample name used for output filenames
     * @param parentImageName Name of the parent (macro) image in the project
     * @param modality    Imaging modality (e.g., "ppm")
     * @param objective   Objective used (e.g., "20x")
     * @param flipX       Whether the parent image is optically flipped on X
     * @param flipY       Whether the parent image is optically flipped on Y
     * @param detectorId  The detector used for this acquisition (null if unknown)
     */
    private void writeAcquisitionInfo(
            String scanTypeDir,
            String sampleName,
            String parentImageName,
            String modality,
            String objective,
            boolean flipX,
            boolean flipY,
            String detectorId) {
        Path infoFile = Paths.get(scanTypeDir, ACQUISITION_INFO_FILENAME);
        if (Files.exists(infoFile)) {
            return;
        }
        // Resolve the true pixel size (um/px) for this objective+detector so
        // Re-stitch Tiles can calibrate the recovered image without guessing.
        String pixelSize = "";
        try {
            MicroscopeConfigManager mgr =
                    MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
            Double ps = mgr.getHardwarePixelSize(objective, detectorId);
            if (ps != null && ps > 0) {
                pixelSize = String.valueOf(ps);
            }
        } catch (Exception e) {
            logger.debug("Could not resolve pixel size for acquisition_info.txt: {}", e.getMessage());
        }
        try {
            Files.createDirectories(infoFile.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(infoFile, StandardCharsets.UTF_8)) {
                w.write("# Acquisition info -- written by QuPath QPSC Extension");
                w.newLine();
                w.write("# Used by Re-stitch Tiles to recover naming and metadata");
                w.newLine();
                w.write("sample_name=" + sampleName);
                w.newLine();
                w.write("parent_image=" + (parentImageName != null ? parentImageName : ""));
                w.newLine();
                w.write("modality=" + (modality != null ? modality : ""));
                w.newLine();
                w.write("objective=" + (objective != null ? objective : ""));
                w.newLine();
                w.write("flip_x=" + flipX);
                w.newLine();
                w.write("flip_y=" + flipY);
                w.newLine();
                w.write("detector_id=" + (detectorId != null ? detectorId : ""));
                w.newLine();
                w.write("pixel_size=" + pixelSize);
                w.newLine();
            }
            logger.info("Wrote acquisition info to: {}", infoFile);
        } catch (IOException e) {
            logger.warn("Could not write acquisition info: {}", e.getMessage());
        }
    }

    // Pattern matches a transformed TileConfiguration.txt line: "123.tif; ; (x.xxx, y.yyy)"
    // where x/y are signed decimals in stage micrometers (post-transformTileConfiguration).
    private static final java.util.regex.Pattern TILE_CONFIG_LINE =
            java.util.regex.Pattern.compile("(\\S+\\.tif);\\s*;\\s*\\(([^,]+),\\s*([^)]+)\\)");

    /**
     * Parses {@code TileConfiguration.txt} from the given region directory into per-tile stage centroids.
     * Used by the MDA writer integration -- mirrors the data that just got written there by
     * {@code TransformationFunctions.transformTileConfiguration}. Returns an empty list (with a WARN)
     * if the file is missing or unparseable so the caller can decide whether to abort.
     */
    private static List<TileStagePos> readTilesFromConfig(Path regionDir) {
        Path configFile = regionDir.resolve("TileConfiguration.txt");
        if (!Files.exists(configFile)) {
            logger.warn("TileConfiguration.txt not found in {}; MDA position list will be empty", regionDir);
            return List.of();
        }
        try {
            List<String> lines = Files.readAllLines(configFile, StandardCharsets.UTF_8);
            List<TileStagePos> tiles = new ArrayList<>(lines.size());
            for (String raw : lines) {
                String line = raw == null ? "" : raw.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("dim")) {
                    continue;
                }
                java.util.regex.Matcher m = TILE_CONFIG_LINE.matcher(line);
                if (!m.find()) {
                    continue;
                }
                String label = m.group(1);
                try {
                    double x = Double.parseDouble(m.group(2).trim());
                    double y = Double.parseDouble(m.group(3).trim());
                    tiles.add(new TileStagePos(label, x, y, null));
                } catch (NumberFormatException nfe) {
                    logger.debug("Skipping unparseable TileConfiguration line: {}", line);
                }
            }
            return tiles;
        } catch (IOException ioe) {
            logger.warn("Could not read TileConfiguration.txt at {}: {}", configFile, ioe.getMessage());
            return List.of();
        }
    }

    /**
     * Rewrites the MDA position list ({@code MDA_<region>.pos}) for a completed region with the
     * achieved focus Z, replacing the placeholder Z=0 written before acquisition. The MDA files are
     * written up-front (when tile centroids are known) but the focal plane is only known after
     * autofocus runs, so this backfills it once the acquisition succeeds. Best available granularity
     * is one Z per region: the server reports a single {@code final_z} per acquisition, not per tile,
     * so every position gets the same plane. Failures are non-fatal -- the region already stitched.
     *
     * @param annotation the region whose {@code .pos} to update (its name is the region label)
     * @param zUm        achieved focal plane in stage micrometers
     */
    private void updateMdaPositionsWithZ(PathObject annotation, double zUm) {
        try {
            Path regionDir = Paths.get(state.projectInfo.getTempTileDirectory(), annotation.getName());
            Path posFile = regionDir.resolve("MDA_" + annotation.getName() + ".pos");
            if (!Files.exists(posFile)) {
                logger.debug(
                        "No MDA .pos file for {}; skipping Z backfill (MDA export may have failed)",
                        annotation.getName());
                return;
            }
            List<TileStagePos> tiles = readTilesFromConfig(regionDir);
            if (tiles.isEmpty()) {
                logger.debug("No tiles to backfill MDA Z for {}", annotation.getName());
                return;
            }
            List<TileStagePos> tilesWithZ = new ArrayList<>(tiles.size());
            for (TileStagePos t : tiles) {
                tilesWithZ.add(new TileStagePos(t.label(), t.xUm(), t.yUm(), zUm));
            }
            MicroscopeConfigManager mgr =
                    MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
            MmStageDevices devices = mgr != null ? mgr.getMmStageDevices() : new MmStageDevices("XYStage", "ZStage");
            MdaSettingsWriter.updatePositionListZ(regionDir, annotation.getName(), tilesWithZ, devices);
            logger.info(
                    "Backfilled MDA position list Z for {} to {} um ({} tiles)",
                    annotation.getName(),
                    String.format("%.2f", zUm),
                    tilesWithZ.size());
        } catch (Exception e) {
            logger.warn("Could not backfill MDA position list Z for {}: {}", annotation.getName(), e.getMessage());
        }
    }

    /**
     * How many focus survey points to ask the server for: the preference, but 0 when the focus
     * surface is off or autofocus is disabled. The survey's points are fitted to the focus
     * surface, and the server skips a survey without one, so asking would only cost the tile
     * selection and two log lines.
     */
    static int focusSurveyPointsToRequest(int preferencePoints, String focusSurfaceMode, boolean autofocusDisabled) {
        if (preferencePoints <= 0 || autofocusDisabled || focusSurfaceMode == null) {
            return 0;
        }
        return "off".equals(focusSurfaceMode.strip()) || focusSurfaceMode.isBlank() ? 0 : preferencePoints;
    }

    /**
     * Resolves the channel library (id -> Channel) for the active modality via the modality handler,
     * matching the resolution path used by {@code ChannelResolutionService}. Returns an empty map for
     * non-channel-based modalities (PPM and other angle-only paths) so {@link MdaRequestBuilder} can
     * fall back to its degenerate ResolvedChannel form.
     *
     * @param profileKey the acquisition profile key (e.g. {@code lcpolscope_20x}), the same key the
     *     acquisition's own channel list is resolved with; the bare modality finds no profile
     */
    private Map<String, Channel> resolveChannelLibrary(String profileKey) {
        if (profileKey == null || state == null || state.sample == null) {
            return Map.of();
        }
        try {
            ModalityHandler handler = ModalityRegistry.getHandler(profileKey);
            List<Channel> channels = handler.getChannels(profileKey, state.sample.objective(), state.sample.detector())
                    .join();
            if (channels == null || channels.isEmpty()) {
                return Map.of();
            }
            Map<String, Channel> byId = new java.util.LinkedHashMap<>();
            for (Channel ch : channels) {
                byId.put(ch.id(), ch);
            }
            return byId;
        } catch (Exception e) {
            logger.debug("Could not resolve channel library for profile '{}': {}", profileKey, e.getMessage());
            return Map.of();
        }
    }

    /**
     * Gets the parent image name using the cached entry (viewer-independent).
     *
     * @return parent image name, or null if unavailable
     */
    private String getParentImageName() {
        if (parentEntry != null) {
            return parentEntry.getImageName();
        }
        // Fallback: try the live viewer (only relevant before caching completes)
        if (gui.getViewer().hasServer() && gui.getImageData() != null) {
            try {
                @SuppressWarnings("unchecked")
                Project<BufferedImage> project = (Project<BufferedImage>) state.projectInfo.getCurrentProject();
                ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());
                return entry != null ? entry.getImageName() : null;
            } catch (Exception e) {
                logger.debug("Could not get parent image name: {}", e.getMessage());
            }
        }
        return null;
    }

    /**
     * Gets the flip-X status for the current acquisition context. Delegates to
     * {@link FlipResolver}, which composes per-image metadata, the active preset (if any),
     * the detector YAML config, and the global preference.
     */
    private boolean getParentFlipX() {
        String detectorId = state.sample != null ? state.sample.detector() : null;
        return FlipResolver.resolveFlipX(parentEntry, null, detectorId);
    }

    /**
     * Gets the flip-Y status for the current acquisition context.
     *
     * @see #getParentFlipX()
     */
    private boolean getParentFlipY() {
        String detectorId = state.sample != null ? state.sample.detector() : null;
        return FlipResolver.resolveFlipY(parentEntry, null, detectorId);
    }

    /**
     * Parses per-tile measurement JSON and attaches values to detection objects.
     *
     * <p>The JSON is an array of objects produced by the Python server, each with:
     * position_index, filename, z_um, af_performed, af_type, af_drift_um, af_failed,
     * tile_time_ms.
     *
     * <p>Detections are matched by their TileNumber measurement (set during tile
     * generation in {@link qupath.ext.qpsc.acquisition.TilingUtilities}).
     *
     * @param annotation The annotation whose child detections should be updated
     * @param json       Raw JSON string (array of measurement objects)
     */
    @SuppressWarnings("unchecked")
    private void attachTileMeasurements(PathObject annotation, String json) {
        try {
            com.google.gson.Gson gson = new com.google.gson.Gson();
            java.lang.reflect.Type listType =
                    new com.google.gson.reflect.TypeToken<java.util.List<java.util.Map<String, Object>>>() {}.getType();
            java.util.List<java.util.Map<String, Object>> measurements = gson.fromJson(json, listType);

            if (measurements == null || measurements.isEmpty()) {
                logger.debug("No tile measurements to attach");
                return;
            }

            // Build lookup from position_index -> measurement entry
            java.util.Map<Integer, java.util.Map<String, Object>> measurementsByIndex = new java.util.HashMap<>();
            for (java.util.Map<String, Object> entry : measurements) {
                Number posIdx = (Number) entry.get("position_index");
                if (posIdx != null) {
                    measurementsByIndex.put(posIdx.intValue(), entry);
                }
            }

            // Find detection objects that belong to this annotation.
            // Tile detections are named "{index}_{annotationName}" where
            // annotationName contains the XY stage coordinates (e.g., "58394_50846").
            // They spatially intersect the annotation but are NOT hierarchical children.
            String annotationName = annotation.getName();
            var hierarchy = getSessionHierarchy();
            if (hierarchy == null) {
                logger.warn("No hierarchy available for tile measurement attachment");
                return;
            }

            java.util.List<PathObject> detections = hierarchy.getDetectionObjects().stream()
                    .filter(d -> {
                        String name = d.getName();
                        return name != null && name.contains(annotationName);
                    })
                    .collect(Collectors.toList());

            logger.debug(
                    "Found {} detections matching annotation '{}' (by name containment)",
                    detections.size(),
                    annotationName);

            int matched = 0;
            for (PathObject detection : detections) {
                // Match by TileNumber measurement (set during tile generation)
                Number tileNum = detection.getMeasurements().get("TileNumber");
                if (tileNum == null) continue;

                java.util.Map<String, Object> entry = measurementsByIndex.get(tileNum.intValue());
                if (entry == null) continue;

                applyMeasurementEntry(detection, entry);
                matched++;
            }

            logger.info(
                    "Attached tile measurements to {}/{} detections for annotation '{}'",
                    matched,
                    detections.size(),
                    annotation.getName());

            // Fire hierarchy update so measurement table refreshes -- but only if the
            // viewer is currently showing the session image. If the user switched images,
            // measurements are still on the correct PathObjects (in memory) and will
            // display when the user switches back.
            if (isSessionImageActive()) {
                hierarchy.fireHierarchyChangedEvent(hierarchy.getRootObject());
            }

        } catch (Exception e) {
            logger.warn("Failed to attach tile measurements: {}", e.getMessage());
        }
    }

    /**
     * Applies a single tile measurement record to a detection. Shared by the
     * batch post-acquisition path ({@link #attachTileMeasurements}) and the
     * live NDJSON tail poller used during acquisition.
     *
     * <p>The entry is expected to be a parsed JSON object with the same fields
     * the Python server writes to tile_measurements.json / tile_measurements.ndjson.
     */
    public static void applyMeasurementEntry(PathObject detection, java.util.Map<String, Object> entry) {
        Number zUm = (Number) entry.get("z_um");
        if (zUm != null) {
            detection.getMeasurements().put("z_position_um", zUm.doubleValue());
        }

        Boolean afPerformed = (Boolean) entry.get("af_performed");
        detection.getMeasurements().put("af_performed", (afPerformed != null && afPerformed) ? 1.0 : 0.0);

        // Encode af_type as numeric: 0=none, 1=sweep, 2=standard, 3=standard AF that failed
        // and was skipped (the tile was captured at a fallback Z, not a measured focus)
        String afType = (String) entry.get("af_type");
        double afTypeVal = 0.0;
        if ("sweep".equals(afType)) {
            afTypeVal = 1.0;
        } else if ("standard".equals(afType)) {
            afTypeVal = 2.0;
        } else if ("standard_skipped".equals(afType)) {
            afTypeVal = 3.0;
        }
        detection.getMeasurements().put("af_type", afTypeVal);

        Number afDrift = (Number) entry.get("af_drift_um");
        if (afDrift != null) {
            detection.getMeasurements().put("af_drift_um", afDrift.doubleValue());
        }

        Boolean afFailed = (Boolean) entry.get("af_failed");
        detection.getMeasurements().put("af_failed", (afFailed != null && afFailed) ? 1.0 : 0.0);

        Number tileTime = (Number) entry.get("tile_time_ms");
        if (tileTime != null) {
            detection.getMeasurements().put("tile_time_ms", tileTime.doubleValue());
        }

        Number satR = (Number) entry.get("saturation_R_pct");
        if (satR != null) {
            detection.getMeasurements().put("saturation_R_pct", satR.doubleValue());
        }
        Number satG = (Number) entry.get("saturation_G_pct");
        if (satG != null) {
            detection.getMeasurements().put("saturation_G_pct", satG.doubleValue());
        }
        Number satB = (Number) entry.get("saturation_B_pct");
        if (satB != null) {
            detection.getMeasurements().put("saturation_B_pct", satB.doubleValue());
        }
        Number satWorst = (Number) entry.get("saturation_worst_pct");
        if (satWorst != null) {
            detection.getMeasurements().put("saturation_worst_pct", satWorst.doubleValue());
        }

        // Per-role saturation aggregates -- the user's primary filter for PPM:
        // saturation_role_low_pct lets you find tiles where small-angle channels
        // saturated, ignoring the (intentionally bright) uncrossed angle.
        Number satRoleLow = (Number) entry.get("saturation_role_low_pct");
        if (satRoleLow != null) {
            detection.getMeasurements().put("saturation_role_low_pct", satRoleLow.doubleValue());
        }
        Number satRoleHigh = (Number) entry.get("saturation_role_high_pct");
        if (satRoleHigh != null) {
            detection.getMeasurements().put("saturation_role_high_pct", satRoleHigh.doubleValue());
        }
        Number satRoleNormal = (Number) entry.get("saturation_role_normal_pct");
        if (satRoleNormal != null) {
            detection.getMeasurements().put("saturation_role_normal_pct", satRoleNormal.doubleValue());
        }

        // saturation_role: numeric code for filtering ("signal_low"=0, "signal_normal"=1,
        // "signal_high"=2, "calibration_reference"=3). String label is also stored in
        // metadata so the dialog and downstream tools can show the human-readable name.
        String roleLabel = (String) entry.get("saturation_role");
        if (roleLabel != null) {
            double roleCode;
            switch (roleLabel) {
                case "signal_low" -> roleCode = 0.0;
                case "signal_normal" -> roleCode = 1.0;
                case "signal_high" -> roleCode = 2.0;
                case "calibration_reference" -> roleCode = 3.0;
                default -> roleCode = 1.0;
            }
            detection.getMeasurements().put("saturation_role_code", roleCode);
            try {
                detection.getMetadata().put("saturation_role", roleLabel);
            } catch (Exception ignored) {
                // getMetadata() returns the read-only metadata map on some QuPath
                // versions; falling back to measurements only is fine.
            }
        }

        // Acquisition order + timestamp -- enables sort-by-acquisition-order in
        // QuPath to spot drift across a long run.
        Number acqOrder = (Number) entry.get("acq_order_index");
        if (acqOrder != null) {
            detection.getMeasurements().put("acq_order_index", acqOrder.doubleValue());
        }
        String acqTs = (String) entry.get("acq_timestamp_iso");
        if (acqTs != null) {
            try {
                detection.getMetadata().put("acq_timestamp_iso", acqTs);
            } catch (Exception ignored) {
                // see note above
            }
        }

        // Per-channel percentile / mean / std / dynamic_range stats. Forwarded
        // through verbatim from the NDJSON; the Python side names them
        // p1_R/G/B/gray, p99_R/G/B/gray, mean_*, std_*, dynamic_range_*.
        // Surfaces dim-tile under-exposure (low p99) alongside saturation in
        // the same QuPath measurement table.
        for (String prefix : new String[] {"p1_", "p99_", "mean_", "std_", "dynamic_range_"}) {
            for (String suffix : new String[] {"R", "G", "B", "gray"}) {
                String key = prefix + suffix;
                Number val = (Number) entry.get(key);
                if (val != null) {
                    detection.getMeasurements().put(key, val.doubleValue());
                }
            }
        }
        Boolean underexposed = (Boolean) entry.get("underexposed");
        if (underexposed != null) {
            detection.getMeasurements().put("underexposed", underexposed ? 1.0 : 0.0);
        }
    }

    /**
     * Load the focus surface saved for the open slide, if there is one.
     *
     * <p>Resolved through the same macro lookup key the transform uses, so the surface
     * and the alignment always come from the same record. A surface measured through a
     * different objective is refused: tilt is geometric and would carry across, but the
     * absolute height does not, and we have no measured parfocal offset to correct it
     * with -- so using it would hand the server a hint that is wrong by exactly the
     * amount nobody has measured.
     */
    /**
     * Store the focus surface the server fitted through a finished region
     * ({@code focus_surface.json} beside its tiles) as this slide's surface, when it is
     * licensed and has at least as many points as the one already stored. The next region
     * then approaches from hundreds of measurements instead of the two or three taken at
     * alignment, and so does a later run on the same mount.
     */
    private void adoptRegionFocusSurface(PathObject annotation) {
        try {
            Path file = Paths.get(state.projectInfo.getTempTileDirectory(), annotation.getName())
                    .resolve("focus_surface.json");
            if (!Files.exists(file)) {
                return;
            }
            java.lang.reflect.Type mapType = new com.google.gson.reflect.TypeToken<Map<String, Object>>() {}.getType();
            Map<String, Object> record =
                    new com.google.gson.Gson().fromJson(Files.readString(file, StandardCharsets.UTF_8), mapType);
            var surface = AffineTransformManager.fromServerFocusSurface(record, state.sample.objective());
            if (surface == null) {
                logger.info(
                        "Region {} focus surface not kept: {}",
                        annotation.getName(),
                        record == null ? "unreadable" : record.getOrDefault("unlicensed_reason", "incomplete record"));
                return;
            }
            var project = gui.getProject();
            String lookupKey = surfaceLookupKey();
            if (project == null || lookupKey == null) {
                return;
            }
            var existing = AffineTransformManager.loadSlideFocusSurface(project, lookupKey);
            if (existing != null && existing.pointCount() > surface.pointCount()) {
                logger.info(
                        "Region {} focus surface ({} points) not kept: the slide already has one from {} points",
                        annotation.getName(),
                        surface.pointCount(),
                        existing.pointCount());
                return;
            }
            // Saving is unconditional; using it for the next region's hint follows the same
            // preference as loadSlideFocusSurface.
            if (AffineTransformManager.saveSlideFocusSurface(project, lookupKey, surface, null)
                    && !"off".equals(QPPreferenceDialog.getFocusSurfaceMode())) {
                slideFocusSurface = surface;
            }
        } catch (Exception e) {
            logger.warn("Could not keep the focus surface of {}: {}", annotation.getName(), e.getMessage());
        }
    }

    /**
     * Adds the slide's reference focus points (measured during setup, for the objective in use)
     * and the mounted insert's Z limit to an acquisition command.
     *
     * @param builder the command being built
     */
    private void sendZReference(qupath.ext.qpsc.service.AcquisitionCommandBuilder builder) {
        try {
            var project = gui.getProject();
            String key = surfaceLookupKey();
            if (project != null && key != null) {
                List<double[]> points =
                        AffineTransformManager.loadSlideFocusPoints(project, key, state.sample.objective());
                builder.zReference(points);
                logger.info("Z reference for '{}': {} setup focus point(s)", key, points.size());
            }
        } catch (RuntimeException e) {
            logger.warn("Could not read the slide's reference focus points: {}", e.getMessage());
        }
        builder.zLimit(
                MicroscopeSocketClient.insertZLimitForScan(QPPreferenceDialog.getMicroscopeConfigFileProperty()));
    }

    /** The macro lookup key the slide's alignment (and focus surface) is stored under. */
    private String surfaceLookupKey() {
        var project = gui.getProject();
        if (project == null || capturedImageData == null) {
            return null;
        }
        String imageName = QPProjectFunctions.getActualImageFileName(capturedImageData);
        return imageName == null ? null : AlignmentHelper.resolveMacroLookupKey(project, capturedImageData, imageName);
    }

    private void loadSlideFocusSurface() {
        slideFocusSurface = null;
        // Measuring a surface is unconditional -- it writes an additive record and costs
        // nothing. USING one is opt-in, under the same preference that governs the
        // server-side surface, because it changes which Z a region's autofocus starts
        // from. So a pull is inert until somebody turns the feature on, even on a slide
        // that has already accumulated a record.
        if ("off".equals(QPPreferenceDialog.getFocusSurfaceMode())) {
            return;
        }
        try {
            var project = gui.getProject();
            if (project == null || capturedImageData == null) {
                return;
            }
            String imageName = QPProjectFunctions.getActualImageFileName(capturedImageData);
            if (imageName == null) {
                return;
            }
            String lookupKey = AlignmentHelper.resolveMacroLookupKey(project, capturedImageData, imageName);
            if (lookupKey == null) {
                return;
            }
            var surface = AffineTransformManager.loadSlideFocusSurface(project, lookupKey);
            if (surface == null) {
                return;
            }
            String measuredWith = surface.objective();
            String nowUsing = state.sample.objective();
            if (measuredWith != null && nowUsing != null && !measuredWith.equals(nowUsing)) {
                logger.info(
                        "This slide has a focus surface, but it was measured with {} and the "
                                + "acquisition is using {}. Tilt would carry across objectives; the "
                                + "absolute height would not, and the parfocal offset between them "
                                + "has not been measured -- so it is not used as a hint.",
                        measuredWith,
                        nowUsing);
                return;
            }
            slideFocusSurface = surface;
            logger.info(
                    "Loaded this slide's focus surface: z0 {} um, tilt {} um/mm, {} points, " + "RMS {}, measured {}",
                    String.format("%.2f", surface.z0Um()),
                    String.format("%.2f", surface.tiltUmPerMm()),
                    surface.pointCount(),
                    Double.isNaN(surface.rmsUm())
                            ? "n/a (exactly determined)"
                            : String.format("%.2f um", surface.rmsUm()),
                    surface.measuredAt());
        } catch (Exception e) {
            logger.debug("No slide focus surface available: {}", e.getMessage());
        }
    }

    /**
     * Starting Z this slide's focus surface suggests at a stage position, or null.
     *
     * @param stageCoords stage {x, y} in um, as sent to the server
     */
    /**
     * Full-resolution pixel center of the region's last tile in acquisition order (the last
     * entry of its TileConfiguration_QP.txt), or the annotation's centroid when that file
     * cannot be read.
     */
    private double[] lastTilePixel(PathObject annotation) {
        try {
            Path file = Paths.get(state.projectInfo.getTempTileDirectory(), annotation.getName())
                    .resolve("TileConfiguration_QP.txt");
            double[] last = TileConfigurationFile.lastTileCenter(Files.readAllLines(file));
            if (last != null) {
                return last;
            }
        } catch (Exception e) {
            logger.debug("Could not read the last tile of {}: {}", annotation.getName(), e.getMessage());
        }
        logger.info("Last tile of {} unknown; recording the final Z at the annotation centroid", annotation.getName());
        return new double[] {
            annotation.getROI().getCentroidX(), annotation.getROI().getCentroidY()
        };
    }

    /**
     * Full-resolution pixel where the server will run this region's first autofocus (see
     * {@link FirstAutofocusSite}), or the annotation's centroid when the tiles are unknown.
     */
    private static double[] firstAutofocusPixel(WsiTileScan scan, int preferredTile, PathObject annotation) {
        if (scan != null && scan.sites() != null && !scan.sites().isEmpty()) {
            List<FirstAutofocusSite.Site> sites = new ArrayList<>(scan.sites().size());
            for (TileSite t : scan.sites()) {
                sites.add(new FirstAutofocusSite.Site(t.index(), t.cx(), t.cy()));
            }
            FirstAutofocusSite.Site first = FirstAutofocusSite.of(sites, preferredTile, scan.frameW(), scan.frameH());
            if (first != null) {
                logger.info("First autofocus for {} expected at tile {}", annotation.getName(), first.index());
                return new double[] {first.x(), first.y()};
            }
        }
        return new double[] {
            annotation.getROI().getCentroidX(), annotation.getROI().getCentroidY()
        };
    }

    private Double slideFocusHint(double[] stageCoords) {
        if (slideFocusSurface == null || stageCoords == null || stageCoords.length < 2) {
            return null;
        }
        double z = slideFocusSurface.predict(stageCoords[0], stageCoords[1]);
        return Double.isNaN(z) ? null : z;
    }

    /**
     * One tile's position in the macro image, for tissue scoring.
     *
     * @param index tile index as the acquisition numbers it, which is what the server expects
     * @param cx tile center X in macro-image pixels
     * @param cy tile center Y in macro-image pixels
     */
    private record TileSite(int index, double cx, double cy) {}

    /**
     * Everything needed to read tile regions out of the macro image, resolved once.
     *
     * @param server the macro image
     * @param frameW camera frame width in macro-image pixels
     * @param frameH camera frame height in macro-image pixels
     * @param downsample read downsample, chosen for speed
     * @param sites the annotation's tiles in acquisition order
     */
    private record WsiTileScan(
            ImageServer<BufferedImage> server,
            int frameW,
            int frameH,
            double downsample,
            List<TileSite> sites,
            Map<Integer, Double> scores) {
        /** A scan with no tile scored yet; each tile's score is read once and kept. */
        WsiTileScan(
                ImageServer<BufferedImage> server, int frameW, int frameH, double downsample, List<TileSite> sites) {
            this(server, frameW, frameH, downsample, sites, new java.util.concurrent.ConcurrentHashMap<>());
        }
    }

    /**
     * Resolve the macro image and this annotation's tile positions, or null when
     * anything needed is missing.
     *
     * <p>Shared by the single-tile and spread selectors so there is one parser for
     * {@code TileConfiguration_QP.txt} rather than two that can disagree.
     */
    private WsiTileScan prepareWsiTileScan(PathObject annotation) {
        // Use the ImageData captured at session start -- gui.getImageData() may be null
        // after stitching dialogs close and the viewer loses its image reference.
        if (capturedImageData == null) return null;

        var server = capturedImageData.getServer();
        double pixelSize = server.getPixelCalibration().getAveragedPixelSizeMicrons();
        if (pixelSize <= 0 || Double.isNaN(pixelSize)) return null;

        Path tileDir = Paths.get(state.projectInfo.getTempTileDirectory(), annotation.getName());
        Path tileConfigQP = tileDir.resolve("TileConfiguration_QP.txt");
        if (!Files.exists(tileConfigQP)) {
            logger.debug("No TileConfiguration_QP.txt for {}", annotation.getName());
            return null;
        }

        double[] fovUm;
        try {
            fovUm = MicroscopeController.getInstance()
                    .getCameraFOVFromConfig(state.sample.modality(), state.sample.objective(), state.sample.detector());
        } catch (Exception e) {
            return null;
        }
        int frameW = (int) Math.round(fovUm[0] / pixelSize);
        int frameH = (int) Math.round(fovUm[1] / pixelSize);

        List<TileSite> sites = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(tileConfigQP)) {
                // Format: "0.tif; ; (123.456, 789.012)"
                if (!line.contains(".tif")) continue;
                int parenStart = line.indexOf('(');
                int parenEnd = line.indexOf(')');
                if (parenStart < 0 || parenEnd < 0) continue;
                String[] coords = line.substring(parenStart + 1, parenEnd).split(",");
                sites.add(new TileSite(
                        Integer.parseInt(line.substring(0, line.indexOf('.')).trim()),
                        Double.parseDouble(coords[0].trim()),
                        Double.parseDouble(coords[1].trim())));
            }
        } catch (Exception e) {
            logger.debug("Failed to parse tile config: {}", e.getMessage());
            return null;
        }
        if (sites.isEmpty()) return null;

        // Lower-res reads are ~4x faster and tissue fraction survives downsampling.
        double downsample = Math.max(1.0, pixelSize < 0.5 ? 4.0 : 2.0);
        return new WsiTileScan(server, frameW, frameH, downsample, sites);
    }

    /**
     * Tissue fraction of one tile's region in the macro image, or -1 when unreadable. Read once
     * per scan: the first-autofocus pick, the tissue allow-list and the survey all ask for the
     * same tiles, and each read costs tens of milliseconds on a large slide image.
     */
    private double scoreSite(WsiTileScan scan, TileSite site, int whiteThreshold, int darkThreshold) {
        return scan.scores()
                .computeIfAbsent(site.index(), i -> readSiteScore(scan, site, whiteThreshold, darkThreshold));
    }

    private double readSiteScore(WsiTileScan scan, TileSite site, int whiteThreshold, int darkThreshold) {
        var server = scan.server();
        int x = Math.max(0, (int) (site.cx() - scan.frameW() / 2.0));
        int y = Math.max(0, (int) (site.cy() - scan.frameH() / 2.0));
        int w = Math.min(scan.frameW(), server.getWidth() - x);
        int h = Math.min(scan.frameH(), server.getHeight() - y);
        if (w <= 0 || h <= 0) return -1;
        try {
            var request =
                    qupath.lib.regions.RegionRequest.createInstance(server.getPath(), scan.downsample(), x, y, w, h);
            BufferedImage img = server.readRegion(request);
            if (img == null) return -1;
            return scoreTissueContent(img, whiteThreshold, darkThreshold);
        } catch (Exception e) {
            logger.debug("Failed to read WSI region for tile {}: {}", site.index(), e.getMessage());
            return -1;
        }
    }

    /**
     * Scores tiles from the WSI to find the best tile for initial autofocus.
     *
     * <p>Reads the TileConfiguration_QP.txt (QuPath pixel coordinates) and checks
     * each tile's region in the WSI for tissue content. Returns the index of the
     * first tile (in acquisition order) that has sufficient tissue.
     *
     * @param scan the prepared macro-image scan, or null when it could not be prepared
     * @param minTissueScore Tissue fraction that is good enough to stop looking
     * @param whiteThreshold Pixel mean RGB above this = white/blank
     * @param darkThreshold Pixel mean RGB below this = background/artifact
     * @return Index of the best AF tile, or -1 if scoring fails
     */
    private int findBestAfTileFromWSI(WsiTileScan scan, double minTissueScore, int whiteThreshold, int darkThreshold) {
        if (scan == null) return -1;

        int bestTile = -1;
        double bestScore = 0;
        for (TileSite site : scan.sites()) {
            double tissueScore = scoreSite(scan, site, whiteThreshold, darkThreshold);
            if (tissueScore < 0) continue;
            if (tissueScore > bestScore) {
                bestScore = tissueScore;
                bestTile = site.index();
            }
            // Accept first tile that meets the threshold
            if (tissueScore >= minTissueScore) {
                logger.info(
                        "WSI tissue scoring: tile {} has {}% tissue (threshold {}%)",
                        site.index(),
                        String.format("%.1f", tissueScore * 100),
                        String.format("%.0f", minTissueScore * 100));
                return site.index();
            }
        }

        // No tile met threshold -- return the one with most tissue (if any)
        if (bestTile >= 0 && bestScore > 0.02) {
            logger.info(
                    "WSI tissue scoring: no tile met {}% threshold, using best tile {} ({}%)",
                    (int) (minTissueScore * 100), bestTile, String.format("%.1f", bestScore * 100));
            return bestTile;
        }

        logger.info("WSI tissue scoring: insufficient tissue found in any tile");
        return -1;
    }

    /**
     * Every tile the macro image shows holding tissue: the server's autofocus allow-list.
     *
     * <p>Every site is scored, not a strided subset: a macro read per tile at the scan's
     * downsample is cheap, and a list with holes in it would let the server search on glass.
     * Regions above {@link #MAX_ALLOW_LIST_TILES_SCORED} tiles are left unscored (null) rather
     * than half-scored.
     *
     * @param scan the prepared macro-image scan, or null when it could not be prepared
     * @param minTissueScore Tissue fraction a tile must have to qualify
     * @param whiteThreshold Pixel mean RGB above this = white/blank
     * @param darkThreshold Pixel mean RGB below this = background/artifact
     * @return qualifying tile indices in acquisition order, possibly empty, or null when
     *     scoring did not run
     */
    private List<Integer> findTissueTilesFromWSI(
            WsiTileScan scan, double minTissueScore, int whiteThreshold, int darkThreshold) {
        if (scan == null) return null;
        List<TileSite> all = scan.sites();
        if (all.size() > MAX_ALLOW_LIST_TILES_SCORED) {
            logger.info(
                    "WSI tissue scoring: {} tiles exceed the {}-tile allow-list cap; leaving autofocus"
                            + " placement to the server",
                    all.size(),
                    MAX_ALLOW_LIST_TILES_SCORED);
            return null;
        }
        List<Integer> tissue = new ArrayList<>();
        int unreadable = 0;
        for (TileSite site : all) {
            double tissueScore = scoreSite(scan, site, whiteThreshold, darkThreshold);
            if (tissueScore < 0) {
                unreadable++;
                continue;
            }
            if (tissueScore >= minTissueScore) {
                tissue.add(site.index());
            }
        }
        if (unreadable == all.size()) {
            logger.info("WSI tissue scoring: no tile region could be read; leaving autofocus placement to the server");
            return null;
        }
        if (unreadable > 0) {
            logger.info(
                    "WSI tissue scoring: {} of {} tile regions could not be read and are not on the allow-list",
                    unreadable,
                    all.size());
        }
        tissue.sort(null);
        return tissue;
    }

    /**
     * Picks tiles for a pre-scan focus survey: tissue-bearing, and spread out.
     *
     * <p>A focus survey measures the slide's focus surface before the tile loop instead
     * of discovering it tile by tile. Both properties of the chosen set matter, and they
     * come from different places: the <b>surface</b> needs points spread in both axes,
     * because a set along one line fixes one tilt and says nothing about the other; the
     * <b>metric</b> needs tissue, because autofocus on blank glass still finds a peak and
     * that peak is the coverslip. So this scores for tissue and then selects for spread
     * among the tiles that qualify.
     *
     * <p>Only a strided subset of tiles is scored. A 1,300-tile annotation would otherwise
     * cost 1,300 macro-image reads to choose a dozen points, and a stride samples the
     * region evenly anyway, which is what the spread pass wants.
     *
     * @param scan the prepared macro-image scan, or null when it could not be prepared
     * @param regionName the annotation's name, for the log
     * @param count How many survey tiles to return
     * @param minTissueScore Tissue fraction a tile must have to qualify
     * @param whiteThreshold Pixel mean RGB above this = white/blank
     * @param darkThreshold Pixel mean RGB below this = background/artifact
     * @return Tile indices in acquisition order, or an empty list when scoring fails
     */
    private List<Integer> findSpreadAfTilesFromWSI(
            WsiTileScan scan,
            String regionName,
            int count,
            double minTissueScore,
            int whiteThreshold,
            int darkThreshold) {
        if (count <= 0) return List.of();
        if (scan == null) return List.of();

        List<TileSite> all = scan.sites();
        int stride = Math.max(1, all.size() / MAX_SURVEY_TILES_SCORED);
        List<TileSite> qualifying = new ArrayList<>();
        List<TileSite> scored = new ArrayList<>();
        List<Double> scoredScores = new ArrayList<>();
        for (int i = 0; i < all.size(); i += stride) {
            TileSite site = all.get(i);
            double tissueScore = scoreSite(scan, site, whiteThreshold, darkThreshold);
            if (tissueScore < 0) continue;
            scored.add(site);
            scoredScores.add(tissueScore);
            if (tissueScore >= minTissueScore) {
                qualifying.add(site);
            }
        }

        List<TileSite> pool = qualifying;
        if (pool.size() < count) {
            // Not enough tiles cleared the bar. Rather than return a short list -- which
            // would leave the surface under-determined -- fall back to the most
            // tissue-bearing of the tiles we scored. The server re-checks tissue at each
            // point anyway and skips the ones that turn out to be empty, so a weak
            // candidate costs a skipped point, not a wrong one.
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < scored.size(); i++) order.add(i);
            order.sort((a, b) -> Double.compare(scoredScores.get(b), scoredScores.get(a)));
            pool = new ArrayList<>();
            for (int i : order) pool.add(scored.get(i));
            logger.info(
                    "Focus survey: only {} of {} scored tiles reached {}% tissue; offering the "
                            + "{} most tissue-bearing instead",
                    qualifying.size(), scored.size(), (int) (minTissueScore * 100), Math.min(count, pool.size()));
        }
        if (pool.isEmpty()) {
            logger.info("Focus survey: no tile in {} had readable tissue", regionName);
            return List.of();
        }

        // Keep clear of the region boundary before spreading. Farthest-point sampling
        // fills the extremes first, and a boundary tile is the one most likely to be half
        // off the tissue -- the same reason the first AF position is inset one
        // diagonal FOV. Replaying real regions measured the cost of not
        // doing this: a 16-point farthest-point survey produced a worse point set than a
        // 9-point one on five regions, the extra picks all being edge. Tissue scoring
        // catches the blank ones, but a boundary tile that is half tissue still passes it
        // and is then actively preferred.
        List<TileSite> spreadPool = insetFromRegionEdge(pool, scan, count);
        List<Integer> picked = farthestPointSelect(spreadPool, Math.min(count, spreadPool.size()));
        logger.info(
                "Focus survey: {} tiles selected from {} candidates in {} (tissue >= {}%, " + "spread over the region)",
                picked.size(), pool.size(), regionName, (int) (minTissueScore * 100));
        return picked;
    }

    /**
     * Drop candidates within one camera frame of the candidate cloud's bounding box.
     *
     * <p>Abandoned rather than applied when it would leave too few to spread over: a
     * smaller survey is worse than an edge-heavy one, because below about five points the
     * fit has no redundancy and the surface refuses to act on it at all.
     */
    private static List<TileSite> insetFromRegionEdge(List<TileSite> pool, WsiTileScan scan, int count) {
        if (pool.size() <= count) {
            return pool;
        }
        double minX = pool.stream().mapToDouble(TileSite::cx).min().orElse(0);
        double maxX = pool.stream().mapToDouble(TileSite::cx).max().orElse(0);
        double minY = pool.stream().mapToDouble(TileSite::cy).min().orElse(0);
        double maxY = pool.stream().mapToDouble(TileSite::cy).max().orElse(0);
        double marginX = scan.frameW();
        double marginY = scan.frameH();
        List<TileSite> inside = new ArrayList<>();
        for (TileSite s : pool) {
            if (s.cx() >= minX + marginX
                    && s.cx() <= maxX - marginX
                    && s.cy() >= minY + marginY
                    && s.cy() <= maxY - marginY) {
                inside.add(s);
            }
        }
        if (inside.size() < Math.max(count, 4)) {
            logger.info(
                    "Focus survey: insetting one frame from the region edge would leave only {} "
                            + "candidates for {} points, so using the full pool including edge tiles",
                    inside.size(),
                    count);
            return pool;
        }
        logger.debug(
                "Focus survey: {} of {} candidates are at least one frame inside the region edge",
                inside.size(),
                pool.size());
        return inside;
    }

    /**
     * Farthest-point sampling: each pick is the candidate furthest from everything
     * already picked.
     *
     * <p>Fills the region's extremes first, which is the geometry that constrains a
     * tilt. Starting from the candidate furthest from the centroid means the first pick
     * is a corner rather than the middle.
     */
    private static List<Integer> farthestPointSelect(List<TileSite> candidates, int count) {
        List<TileSite> chosen = new ArrayList<>();
        double cx = candidates.stream().mapToDouble(TileSite::cx).average().orElse(0);
        double cy = candidates.stream().mapToDouble(TileSite::cy).average().orElse(0);
        TileSite first = candidates.get(0);
        double bestDist = -1;
        for (TileSite s : candidates) {
            double d = Math.hypot(s.cx() - cx, s.cy() - cy);
            if (d > bestDist) {
                bestDist = d;
                first = s;
            }
        }
        chosen.add(first);
        while (chosen.size() < count) {
            TileSite next = null;
            double bestMin = -1;
            for (TileSite s : candidates) {
                if (chosen.contains(s)) continue;
                double minDist = Double.MAX_VALUE;
                for (TileSite c : chosen) {
                    minDist = Math.min(minDist, Math.hypot(s.cx() - c.cx(), s.cy() - c.cy()));
                }
                if (minDist > bestMin) {
                    bestMin = minDist;
                    next = s;
                }
            }
            if (next == null) break;
            chosen.add(next);
        }
        List<Integer> indices = new ArrayList<>();
        for (TileSite s : chosen) indices.add(s.index());
        // Acquisition order, so the log reads in the order the stage will visit them.
        indices.sort(Integer::compareTo);
        return indices;
    }
    /**
     * Scores a BufferedImage for tissue content.
     * Returns the fraction of pixels that appear to contain tissue (0.0 to 1.0).
     *
     * @param img The image to score
     * @param whiteThreshold Pixel mean RGB above this = white/blank (from YAML)
     * @param darkThreshold Pixel mean RGB below this = background/artifact (from YAML)
     */
    private static double scoreTissueContent(BufferedImage img, int whiteThreshold, int darkThreshold) {
        int w = img.getWidth();
        int h = img.getHeight();
        int totalPixels = w * h;
        if (totalPixels == 0) return 0;

        int tissuePixels = 0;
        for (int py = 0; py < h; py++) {
            for (int px = 0; px < w; px++) {
                int rgb = img.getRGB(px, py);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                int mean = (r + g + b) / 3;
                if (mean < whiteThreshold && mean > darkThreshold) {
                    tissuePixels++;
                }
            }
        }
        return (double) tissuePixels / totalPixels;
    }
}
