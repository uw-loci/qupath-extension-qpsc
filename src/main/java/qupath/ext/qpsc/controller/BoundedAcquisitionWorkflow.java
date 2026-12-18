package qupath.ext.qpsc.controller;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.QPScopeChecks;
import qupath.ext.qpsc.acquisition.AcquisitionConfigurationBuilder;
import qupath.ext.qpsc.acquisition.AcquisitionSpaceCheck;
import qupath.ext.qpsc.acquisition.TilingRequest;
import qupath.ext.qpsc.acquisition.TilingUtilities;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.config.ObjectiveUtils;
import qupath.ext.qpsc.controller.workflow.AcquisitionManager;
import qupath.ext.qpsc.controller.workflow.AcquisitionMonitorService;
import qupath.ext.qpsc.controller.workflow.StitchingHelper;
import qupath.ext.qpsc.controller.workflow.TileCleanupHelper;
import qupath.ext.qpsc.geometry.StagePolarity;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.model.AcquisitionPlan;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.AngleResolutionService;
import qupath.ext.qpsc.service.ChannelResolutionService;
import qupath.ext.qpsc.service.ManualFocusHandler;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient;
import qupath.ext.qpsc.service.notification.NotificationEvent;
import qupath.ext.qpsc.service.notification.NotificationPriority;
import qupath.ext.qpsc.service.notification.NotificationService;
import qupath.ext.qpsc.stitching.StitchingConfiguration;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.acquisition.UnifiedAcquisitionController;
import qupath.ext.qpsc.ui.background.BackgroundIlluminationCheck;
import qupath.ext.qpsc.ui.components.WorkflowDialogs;
import qupath.ext.qpsc.utilities.*;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.scripting.QPEx;
import qupath.lib.projects.Project;

/**
 * Bounded acquisition workflow using the unified acquisition dialog.
 * <p>
 * This workflow provides a streamlined user experience with all configuration
 * visible in a single dialog.
 * <p>
 * Workflow steps:
 * <ol>
 *   <li>Show unified acquisition dialog (sample, hardware, region, preview)</li>
 *   <li>Create/open a QuPath project</li>
 *   <li>Compute tiling grid and write TileConfiguration.txt</li>
 *   <li>Launch microscope acquisition via socket</li>
 *   <li>When acquisition finishes, perform stitching</li>
 *   <li>Handle tile cleanup per preference</li>
 * </ol>
 */
public class BoundedAcquisitionWorkflow {

    private static final Logger logger = LoggerFactory.getLogger(BoundedAcquisitionWorkflow.class);

    /** Message of the cancellation that ends a "Save Workflow" run after the step is written. */
    private static final String WORKFLOW_SAVED = "Saved as a workflow step; nothing acquired";

    /**
     * Executor for running stitching jobs.
     * Daemon threads so they won't block JVM shutdown.
     */
    private static final ExecutorService STITCH_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "bounded-stitching-worker");
        t.setDaemon(true);
        return t;
    });

    /**
     * Entry point for the "boundedAcquisition" menu command.
     * Shows the unified dialog, then handles acquisition and stitching.
     */
    public static void run() {
        var res = ResourceBundle.getBundle("qupath.ext.qpsc.ui.strings");

        // Ensure connection to microscope server
        try {
            if (!MicroscopeController.getInstance().isConnected()) {
                logger.info("Connecting to microscope server for stage control");
                MicroscopeController.getInstance().userTriggeredConnect();
            }
        } catch (IOException e) {
            logger.error("Failed to connect to microscope server: {}", e.getMessage());
            UIFunctions.notifyUserOfError(
                    "Cannot connect to microscope server.\nPlease check server is running and try again.",
                    "Connection Error");
            return;
        }

        // Show the unified acquisition dialog
        UnifiedAcquisitionController.showDialog()
                .thenAccept(result -> {
                    if (result == null) {
                        logger.info("Unified acquisition dialog canceled");
                        return;
                    }
                    final boolean saveWorkflowOnly = qupath.ext.qpsc.controller.chain.SaveWorkflowRequest.take();

                    logger.info(
                            "Starting bounded acquisition: sample={}, modality={}, " + "bounds=({},{}) to ({},{})",
                            result.sampleName(),
                            result.modality(),
                            result.x1(),
                            result.y1(),
                            result.x2(),
                            result.y2());

                    // The folder the dialog shows (prefilled from the preference, editable there);
                    // the preference alone ignored whatever the operator typed.
                    String prefProjectsFolder = result.projectsFolder() != null
                                    && !result.projectsFolder().getPath().isBlank()
                            ? result.projectsFolder().getAbsolutePath()
                            : QPPreferenceDialog.getProjectsFolderProperty();
                    double overlapPercent = QPPreferenceDialog.getTileOverlapPercentProperty();
                    // Stage polarity is read via the composite StagePolarity enum
                    // so it matches what the rest of the refactored pipeline sees.
                    qupath.ext.qpsc.geometry.StagePolarity stagePolarity = StagePolarity.current();
                    boolean stageInvertedX = stagePolarity.invertX;
                    boolean stageInvertedY = stagePolarity.invertY;

                    // Derive the profile key (enhanced modality with objective suffix, e.g.
                    // "Fluorescence_10x"). This is the key that acquisition_profiles[] is
                    // indexed by in the YAML, and therefore the key that must be passed to
                    // angle/channel resolution services and the per-profile channel library
                    // lookup. The base modality name (result.modality(), e.g. "Fluorescence")
                    // is only for user display and handler registry prefix matching.
                    final String modalityFolder =
                            ObjectiveUtils.createEnhancedFolderName(result.modality(), result.objective());
                    logger.info("Using enhanced modality for project: {} -> {}", result.modality(), modalityFolder);

                    // Create/open the QuPath project
                    QuPathGUI qupathGUI = QPEx.getQuPath();
                    Map<String, Object> pd;
                    // If a project is already open, derive the output folder from its
                    // actual location rather than the user preference (which is only
                    // correct for creating brand-new projects).
                    String projectsFolder;
                    try {

                        // Check if a project is already open
                        Project<BufferedImage> existingProject = qupathGUI.getProject();
                        if (existingProject != null) {
                            logger.info("Using existing project: {}", existingProject.getPath());
                            // Derive projectsFolder AND sampleName from the project's actual location
                            // Project structure: <projectsFolder>/<sampleName>/project.qpproj
                            java.nio.file.Path projectPath = existingProject.getPath();
                            if (projectPath != null
                                    && projectPath.getParent() != null
                                    && projectPath.getParent().getParent() != null) {
                                projectsFolder =
                                        projectPath.getParent().getParent().toString();
                                logger.info(
                                        "Overriding projectsFolder from project path: {} -> {}",
                                        prefProjectsFolder,
                                        projectsFolder);
                            } else {
                                projectsFolder = prefProjectsFolder;
                            }
                            // Use the actual project folder name, NOT the user-entered sample name.
                            // The user may type a new name, but tiles must go inside the existing project.
                            String existingFolderName =
                                    projectPath.getParent().getFileName().toString();
                            logger.info(
                                    "Using existing project folder name '{}' (user entered '{}')",
                                    existingFolderName,
                                    result.sampleName());
                            pd = QPProjectFunctions.getCurrentProjectInformation(
                                    projectsFolder, existingFolderName, modalityFolder);
                        } else {
                            projectsFolder = prefProjectsFolder;
                            logger.info("Creating new project with sample name: {}", result.sampleName());
                            // Bounded acquisition works directly with stage coordinates -- no optical
                            // flipping is needed. (Flip prefs control macro image orientation for the
                            // ExistingImage workflow, which is not used here.)
                            pd = QPProjectFunctions.createAndOpenQuPathProject(
                                    qupathGUI, projectsFolder, result.sampleName(), modalityFolder, false, false);
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }

                    String tempTileDir = (String) pd.get("tempTileDirectory");
                    String modeWithIndex = (String) pd.get("imagingModeWithIndex");
                    @SuppressWarnings("unchecked")
                    Project<BufferedImage> project = (Project<BufferedImage>) pd.get("currentQuPathProject");

                    // Derive actual sample name and projectsFolder from tempTileDir path structure:
                    // tempTileDir = <projectsFolder>/<sampleName>/<modeWithIndex>
                    // Get parent (sampleName dir) then get its name
                    java.nio.file.Path tempTilePath = java.nio.file.Paths.get(tempTileDir);
                    String actualSampleName =
                            tempTilePath.getParent().getFileName().toString();
                    String actualProjectsFolder =
                            tempTilePath.getParent().getParent().toString();
                    logger.debug(
                            "Derived sample name '{}' and projectsFolder '{}' from tempTileDir path",
                            actualSampleName,
                            actualProjectsFolder);

                    // Get camera FOV using explicit hardware selections
                    String configFileLocation = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                    MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configFileLocation);

                    // Copy microscope configs to project for provenance tracking
                    if (project != null && project.getPath() != null) {
                        try {
                            configManager.copyConfigsToProject(project.getPath().getParent());
                        } catch (Exception e) {
                            logger.debug("Could not copy configs to project: {}", e.getMessage());
                        }
                    }

                    double frameWidthUm, frameHeightUm;
                    try {
                        double[] fov =
                                configManager.getModalityFOV(result.modality(), result.objective(), result.detector());
                        if (fov == null) {
                            throw new IOException("Could not calculate FOV for the selected hardware configuration");
                        }
                        frameWidthUm = fov[0];
                        frameHeightUm = fov[1];
                        logger.info("Camera FOV: {} x {} microns", frameWidthUm, frameHeightUm);
                    } catch (Exception e) {
                        UIFunctions.notifyUserOfError("Failed to get camera FOV: " + e.getMessage(), "FOV Error");
                        return;
                    }

                    // Get pixel size for stitching
                    double WSI_pixelSize_um;
                    try {
                        WSI_pixelSize_um = configManager.getPixelSize(result.objective(), result.detector());
                    } catch (IllegalArgumentException e) {
                        UIFunctions.notifyUserOfError(
                                "Failed to get pixel size: " + e.getMessage(), "Configuration Error");
                        return;
                    }

                    // Validate pixel size against MicroManager's active calibration
                    if (!QPScopeChecks.validateObjectivePixelSize(
                            result.objective(), result.detector(), result.modality(), WSI_pixelSize_um)) {
                        return; // user canceled
                    }
                    if (!QPScopeChecks.validateCameraRoi(result.detector())) {
                        return; // ROI mismatch -- user canceled
                    }

                    // Validate stitching settings -- loop to let user fix preferences if needed
                    if (!StitchingConfiguration.validateWithRetry()) {
                        return; // user canceled
                    }

                    // Create tile configuration
                    TilingRequest request = new TilingRequest.Builder()
                            .outputFolder(tempTileDir)
                            .modalityName(modeWithIndex)
                            .frameSize(frameWidthUm, frameHeightUm)
                            .overlapPercent(overlapPercent)
                            .boundingBox(result.x1(), result.y1(), result.x2(), result.y2())
                            .stageInvertedAxes(stageInvertedX, stageInvertedY)
                            .createDetections(false)
                            .build();

                    try {
                        TilingUtilities.createTiles(request);
                    } catch (IOException e) {
                        UIFunctions.notifyUserOfError(
                                "Failed to create tile configuration: " + e.getMessage(), "Tiling Error");
                        return;
                    }

                    ModalityHandler modalityHandler = ModalityRegistry.getHandler(modalityFolder);

                    double finalWSI_pixelSize_um = WSI_pixelSize_um;

                    // Refuse early if the user deselected every channel on a channel-based
                    // modality. Same error surface as the one inside runAsync below, but
                    // checked here so the workflow never enters the async chain.
                    if (ChannelResolutionService.isEmptySelectionForChannelBasedModality(
                            modalityFolder, result.objective(), result.detector(), result.angleOverrides())) {
                        MicroscopeController.getInstance().setAcquisitionActive(false);
                        UIFunctions.notifyUserOfError(
                                "No fluorescence channels selected. Enable at least one channel, "
                                        + "or uncheck 'Customize channel selection' to use the library defaults.",
                                "No Channels Selected");
                        return;
                    }

                    // Resolve the channel sequence up front (synchronous). For angle-based
                    // modalities this returns an empty list, so the workflow falls through
                    // to the legacy angle path. The focus channel (if any) is moved to
                    // position 0 so it's collected first per tile and the autofocus snap
                    // shares hardware state with the first acquired image.
                    final List<qupath.ext.qpsc.model.ChannelExposure> channelExposures =
                            ChannelResolutionService.resolve(
                                    modalityFolder,
                                    result.objective(),
                                    result.detector(),
                                    result.angleOverrides(),
                                    result.focusChannelId());

                    // Resolve angles via shared service. For channel-based modalities the
                    // service short-circuits to an empty list (no rotation axis).
                    CompletableFuture<List<qupath.ext.qpsc.model.AngleExposure>> anglesFuture =
                            AngleResolutionService.resolve(
                                    modalityFolder,
                                    result.objective(),
                                    result.detector(),
                                    result.angleOverrides(),
                                    result.wbMode());

                    anglesFuture
                            .thenAccept(angleExposures -> {
                                List<Double> rotationAngles = angleExposures.stream()
                                        .map(ae -> ae.ticks())
                                        .collect(Collectors.toList());
                                logger.info("Rotation angles: {}", rotationAngles);
                                if (!channelExposures.isEmpty()) {
                                    logger.info(
                                            "Channels: {}",
                                            channelExposures.stream()
                                                    .map(qupath.ext.qpsc.model.ChannelExposure::channelId)
                                                    .collect(Collectors.toList()));
                                }

                                String boundsMode = "bounds";

                                // Sequence-step count: channels and angles are mutually exclusive
                                // axes, so the multiplier is whichever is populated. Fallback of 1
                                // for legacy single-snap modalities.
                                int sequenceSteps = !channelExposures.isEmpty()
                                        ? channelExposures.size()
                                        : Math.max(1, angleExposures.size());

                                // Disk space pre-check -- warn if estimated output exceeds free space at save location.
                                // The estimate is approximate (detector dims x bytes/px x tiles x sequence-steps x Z
                                // planes
                                // x timepoints, plus projections, x headroom);
                                // actual size varies with modality, compression, and stitched output.
                                long tileCount = MinorFunctions.countTifEntriesInTileConfig(List.of(
                                        Paths.get(tempTileDir, boundsMode).toString()));
                                if (tileCount > 0) {
                                    long bytesPerTile = AcquisitionSpaceCheck.estimateBytesPerTilePerAngle(
                                            configManager, result.detector());
                                    AcquisitionSpaceCheck.Result spaceResult = AcquisitionSpaceCheck.checkAndWarn(
                                            Paths.get(tempTileDir),
                                            tileCount,
                                            AcquisitionSpaceCheck.filesPerTileFromPreferences(sequenceSteps),
                                            bytesPerTile);
                                    if (!spaceResult.proceed()) {
                                        logger.warn("Acquisition canceled by user after low-disk-space warning");
                                        return;
                                    }
                                } else {
                                    logger.warn(
                                            "Skipping disk space check -- tile count is 0 (TileConfiguration not readable at {})",
                                            tempTileDir);
                                }

                                if (!ModalityRegistry.getUi(result.modality())
                                        .confirmBeforeAcquiring(result.modality(), saveWorkflowOnly)) {
                                    return;
                                }

                                // The chosen white-balance mode's own calibration, now that it is known.
                                if (!BackgroundIlluminationCheck.checkChosenWbModeAndWarn(
                                        result.modality(), result.objective(), result.detector(), result.wbMode())) {
                                    logger.warn(
                                            "Acquisition canceled by user after the white balance calibration warning");
                                    return;
                                }

                                // Warn if the flat-field background was collected at a different lamp
                                // level than the profile about to be used (silent flat-field artifacts).
                                // Only relevant when correction will actually run.
                                // First: the background profile keeps its own white balance; without
                                // one, the operator chooses to use the scope-wide one or cancel.
                                if (!qupath.ext.qpsc.ui.background.ProfileWhiteBalanceGate.confirm(
                                        result.modality(),
                                        result.objective(),
                                        result.detector(),
                                        result.wbMode(),
                                        "This acquisition",
                                        false)) {
                                    logger.warn("Acquisition canceled: the background profile has no white balance");
                                    return;
                                }
                                // Method "none": the tiles are saved raw; the operator confirms first.
                                if (!qupath.ext.qpsc.ui.background.RawTilesWarning.confirm(
                                        configManager, result.modality(), result.detector(), result.saveRawTiles())) {
                                    return;
                                }
                                if (!AcquisitionConfigurationBuilder.savesRawTiles(
                                                configManager,
                                                result.modality(),
                                                result.detector(),
                                                result.saveRawTiles())
                                        && AcquisitionConfigurationBuilder.isBackgroundCorrectionEffectivelyEnabled(
                                                configManager, result.modality(), result.detector())) {
                                    String bgBaseFolder = configManager.getBackgroundProfileFolder();
                                    boolean proceed = BackgroundIlluminationCheck.checkAndWarn(
                                            configManager,
                                            result.modality(),
                                            result.objective(),
                                            result.detector(),
                                            result.wbMode(),
                                            bgBaseFolder,
                                            angleExposures);
                                    if (!proceed) {
                                        logger.warn("Acquisition canceled by user after background/profile "
                                                + "illumination mismatch warning");
                                        return;
                                    }
                                }

                                // Lock stage movements and stop live viewing before acquisition starts
                                MicroscopeController.getInstance().setAcquisitionActive(true);
                                MicroscopeController.LiveViewState liveState =
                                        MicroscopeController.getInstance().stopAllLiveViewing();

                                // Start socket-based acquisition
                                CompletableFuture<Void> acquisitionFuture = CompletableFuture.runAsync(() -> {
                                    try {
                                        // Build acquisition configuration
                                        // Create a SampleSetupResult-like object for the builder
                                        var sampleResult = new SampleSetupResult(
                                                result.sampleName(),
                                                result.projectsFolder(),
                                                result.modality(),
                                                result.objective(),
                                                result.detector());

                                        // Channel/angle resolution happened up front (outside the async
                                        // block). The captured lists are used directly below.

                                        // For new projects, sample name from dialog is correct
                                        AcquisitionConfigurationBuilder.AcquisitionConfiguration config =
                                                AcquisitionConfigurationBuilder.buildConfiguration(
                                                        sampleResult,
                                                        configFileLocation,
                                                        modeWithIndex,
                                                        boundsMode,
                                                        angleExposures,
                                                        channelExposures,
                                                        actualProjectsFolder,
                                                        actualSampleName,
                                                        finalWSI_pixelSize_um,
                                                        result.wbMode(),
                                                        result.saveRawTiles());

                                        // Apply user's explicit white balance mode choice (required)
                                        if (result.wbMode() != null) {
                                            config.commandBuilder().wbMode(result.wbMode());
                                        } else {
                                            throw new IllegalStateException(
                                                    "White balance mode must be explicitly selected. "
                                                            + "The acquisition dialog should always provide a wbMode value.");
                                        }

                                        // Per-channel intensity overrides (widefield IF). Empty/null map
                                        // means "use YAML defaults" and produces no CLI flag.
                                        config.commandBuilder()
                                                .channelIntensityOverrides(result.channelIntensityOverrides());

                                        // Focus channel for AF / first-collection ordering. Null means
                                        // "no preference" and produces no CLI flag.
                                        config.commandBuilder().focusChannel(result.focusChannelId());

                                        // Dedicated focus channel: AF runs on this channel at its own
                                        // exposure/intensity. Null unless the operator opted in.
                                        if (result.dedicatedFocusChannel() != null) {
                                            config.commandBuilder()
                                                    .dedicatedFocusChannel(
                                                            result.dedicatedFocusChannel()
                                                                    .channelId(),
                                                            result.dedicatedFocusChannel()
                                                                    .exposureMs(),
                                                            result.dedicatedFocusChannel()
                                                                    .intensity());
                                        }

                                        // Autofocus strategy override (from Advanced panel dropdown).
                                        // Null means "use YAML default" and produces no CLI flag.
                                        config.commandBuilder().afStrategy(result.afStrategy());

                                        // AF method benchmark (Advanced panel checkbox). When on, every
                                        // tile times sweep + streaming AF and applies neither.
                                        config.commandBuilder().afBenchmark(result.afBenchmark());

                                        // "Sample is already in focus" (Advanced panel checkbox). Skips the
                                        // pre-acquisition search and starts from the current Z; per-tile AF
                                        // and drift correction still run.
                                        config.commandBuilder().sampleAlreadyInFocus(result.sampleAlreadyInFocus());

                                        // Per-tile snap-loop inner axis (loop-order toggle).
                                        // Null means "use per-modality default" and produces no CLI flag.
                                        config.commandBuilder().innerAxis(result.innerAxis());

                                        logger.info(
                                                "Starting acquisition - Sample: {}, Mode: {}, Angles: {}, wbMode: {}",
                                                result.sampleName(),
                                                modeWithIndex,
                                                angleExposures.size(),
                                                result.wbMode());

                                        // Let the modality handler configure builder flags (e.g., no debayer for LSM)
                                        modalityHandler.configureCommandBuilder(config.commandBuilder());

                                        String commandString =
                                                config.commandBuilder().buildSocketMessage();
                                        MinorFunctions.saveAcquisitionCommand(
                                                commandString,
                                                actualProjectsFolder,
                                                actualSampleName,
                                                modeWithIndex,
                                                boundsMode);

                                        // Save the set-up acquisition as a runnable workflow step; with
                                        // "Save Workflow" stop here without acquiring.
                                        java.nio.file.Path stepFile = null;
                                        try {
                                            stepFile = qupath.ext.qpsc.controller.chain.WorkflowStep.record(
                                                    "bounded",
                                                    commandString,
                                                    actualProjectsFolder,
                                                    actualSampleName,
                                                    modeWithIndex,
                                                    boundsMode,
                                                    configFileLocation,
                                                    result.modality(),
                                                    result.objective(),
                                                    result.detector(),
                                                    finalWSI_pixelSize_um,
                                                    config.bgEnabled() ? config.bgFolder() : null);
                                            logger.info("Workflow step written: {}", stepFile);
                                        } catch (IOException | RuntimeException stepEx) {
                                            logger.warn("Could not write the workflow step: {}", stepEx.getMessage());
                                        }
                                        if (saveWorkflowOnly) {
                                            if (stepFile == null) {
                                                throw new IOException("Could not save the workflow step (see the log); "
                                                        + "nothing was acquired");
                                            }
                                            qupath.ext.qpsc.ui.chain.WorkflowChainWindow.stepSaved(stepFile);
                                            // Ends the run the way a cancel does: no monitor, no stitching.
                                            throw new java.util.concurrent.CancellationException(WORKFLOW_SAVED);
                                        }

                                        MicroscopeController.getInstance().startAcquisition(config.commandBuilder());

                                        // Monitor acquisition
                                        MicroscopeSocketClient socketClient = MicroscopeController.getInstance()
                                                .getSocketClient();

                                        // Progress expectation: channels and angles are mutually exclusive,
                                        // so use whichever axis is populated.
                                        int expectedFilesPerTile = !channelExposures.isEmpty()
                                                ? channelExposures.size()
                                                : Math.max(1, angleExposures.size());
                                        final int filesPerPlane = expectedFilesPerTile;
                                        // Z-stack multiplier: each tile captures N Z-planes
                                        int zPlanesForPlan = 1;
                                        if (PersistentPreferences.isZStackEnabled()) {
                                            double zRange = qupath.ext.qpsc.preferences.ZStackSelection.rangeUm();
                                            double zStep = PersistentPreferences.getZStackStep();
                                            if (zStep > 0) {
                                                int nZPlanes = (int) Math.ceil(zRange / zStep) + 1;
                                                expectedFilesPerTile *= nZPlanes;
                                                zPlanesForPlan = nZPlanes;
                                            }
                                        }
                                        // A time-lapse repeats every position at each timepoint, and
                                        // the server counts every file; same preferences as the
                                        // command's --timepoints/--interval.
                                        int timepoints = PersistentPreferences.isTimeLapseEnabled()
                                                ? Math.max(1, PersistentPreferences.getTimeLapseTimepoints())
                                                : 1;
                                        double intervalSec =
                                                timepoints > 1 ? PersistentPreferences.getTimeLapseIntervalSec() : 0.0;
                                        int regionTiles = MinorFunctions.countTifEntriesInTileConfig(
                                                List.of(Paths.get(tempTileDir, boundsMode)
                                                        .toString()));
                                        int expectedFiles = regionTiles * expectedFilesPerTile * timepoints;
                                        // The plan lets the progress window name the tile, Z plane and
                                        // timepoint in the order the server visits them.
                                        AcquisitionPlan progressPlan = null;
                                        if (regionTiles > 0) {
                                            boolean ppmPlan = channelExposures.isEmpty() && !angleExposures.isEmpty();
                                            String axis =
                                                    config.commandBuilder().getInnerAxis();
                                            if (axis == null || axis.isBlank()) {
                                                axis = ppmPlan ? "angle" : "z";
                                            }
                                            progressPlan = AcquisitionPlan.compute(
                                                    regionTiles,
                                                    ppmPlan ? 0 : filesPerPlane,
                                                    zPlanesForPlan,
                                                    ppmPlan ? filesPerPlane : 0,
                                                    timepoints,
                                                    axis,
                                                    ppmPlan,
                                                    List.of(),
                                                    List.of(),
                                                    PersistentPreferences.getTimeLapseOrder());
                                        }

                                        AtomicInteger progressCounter = new AtomicInteger(0);

                                        WorkflowDialogs.ProgressHandle progressHandle = null;
                                        if (expectedFiles > 0) {
                                            // Pass expectedFilesPerTile as the steps-per-position
                                            // so the progress dialog displays physical XY
                                            // positions, not raw image file counts. For 4-channel
                                            // widefield IF with 10 tiles this shows "10 of 10
                                            // positions", not "40 of 40".
                                            progressHandle = WorkflowDialogs.showProgressBarAsync(
                                                    progressCounter,
                                                    expectedFiles,
                                                    300000,
                                                    true,
                                                    expectedFilesPerTile,
                                                    timepoints,
                                                    intervalSec,
                                                    progressPlan);

                                            final WorkflowDialogs.ProgressHandle finalHandle = progressHandle;
                                            progressHandle.setCancelCallback(v -> {
                                                logger.info("User requested acquisition cancellation");
                                                AcquisitionManager.sendCancelOnWorker();
                                            });
                                        }

                                        Thread.sleep(1000);

                                        // Show Tiles support: display each new tile in the Live Viewer
                                        // as it is acquired. The tile directory layout is
                                        // tempTileDir/<annotationName>/... where annotationName is
                                        // boundsMode for this workflow (e.g. "bounds").
                                        final String tileDirPath = Paths.get(tempTileDir, boundsMode)
                                                .toString();
                                        final AtomicInteger lastTileProgress = new AtomicInteger(0);

                                        AcquisitionMonitorService.monitorAndHandle(
                                                socketClient,
                                                AcquisitionMonitorService.MonitorConfig.create()
                                                        .progress(progress -> {
                                                            progressCounter.set(progress.current);
                                                            if (qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow
                                                                            .isShowTilesEnabled()
                                                                    && progress.current > lastTileProgress.get()) {
                                                                lastTileProgress.set(progress.current);
                                                                qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow
                                                                        .scanAndShowLatestTile(tileDirPath);
                                                            }
                                                        })
                                                        .manualFocus(retriesRemaining -> ManualFocusHandler.handle(
                                                                socketClient,
                                                                retriesRemaining,
                                                                null,
                                                                null,
                                                                WorkflowDialogs::showManualFocusDialog))
                                                        .tileDir(tileDirPath)
                                                        .modality(modalityFolder)
                                                        .pollInterval(500)
                                                        .timeout(300000));

                                        if (progressHandle != null) {
                                            progressHandle.close();
                                        }

                                    } catch (java.util.concurrent.CancellationException e) {
                                        // Cancellation is expected - don't log as error, just re-throw to prevent
                                        // stitching
                                        throw e;
                                    } catch (Exception e) {
                                        logger.error("Acquisition failed", e);
                                        throw e instanceof RuntimeException
                                                ? (RuntimeException) e
                                                : new RuntimeException(e);
                                    }
                                });

                                // Restore live viewing and release acquisition lock when acquisition completes
                                // (stitching continues in background but does not use the stage)
                                acquisitionFuture.whenComplete((ignored0, ex0) -> {
                                    MicroscopeController.getInstance().restoreLiveViewState(liveState);
                                    MicroscopeController.getInstance().setAcquisitionActive(false);
                                });

                                // Handle stitching after acquisition
                                acquisitionFuture
                                        .thenCompose(ignored -> {
                                            CompletableFuture<Void> stitchFuture =
                                                    StitchingHelper.performRegionStitching(
                                                                    boundsMode,
                                                                    new SampleSetupResult(
                                                                            result.sampleName(),
                                                                            result.projectsFolder(),
                                                                            result.modality(),
                                                                            result.objective(),
                                                                            result.detector()),
                                                                    modeWithIndex,
                                                                    angleExposures,
                                                                    finalWSI_pixelSize_um,
                                                                    qupathGUI,
                                                                    project,
                                                                    STITCH_EXECUTOR,
                                                                    modalityHandler,
                                                                    actualSampleName, // Use derived sample name for
                                                                    // correct path
                                                                    actualProjectsFolder, // Use derived projectsFolder
                                                                    // for correct path
                                                                    // Stage bounds carried through so the stitched
                                                                    // output(s) get an automatic pixel->stage
                                                                    // alignment registered at import time, which
                                                                    // enables Live Viewer Move-to-centroid / click-
                                                                    // to-center on the resulting image without a
                                                                    // separate manual alignment step.
                                                                    result.x1(),
                                                                    result.y1(),
                                                                    result.x2(),
                                                                    result.y2(),
                                                                    new StitchingHelper.StitchingOptions(
                                                                            result.stitchingOrganization(),
                                                                            result.splitChannelIds(),
                                                                            result.alignmentChannelIds(),
                                                                            // The channel autofocus actually ran on:
                                                                            // the
                                                                            // dedicated one when opted in, else the
                                                                            // Focus radio.
                                                                            result.dedicatedFocusChannel() != null
                                                                                    ? result.dedicatedFocusChannel()
                                                                                            .channelId()
                                                                                    : result.focusChannelId()))
                                                            .thenRun(() -> {
                                                                WorkflowDialogs.playWorkflowCompletionBeep();

                                                                String msg = angleExposures.size() > 1
                                                                        ? "All angles stitched successfully"
                                                                        : "Stitching complete";
                                                                Platform.runLater(() ->
                                                                        qupath.fx.dialogs.Dialogs.showInfoNotification(
                                                                                "Stitching complete", msg));

                                                                NotificationService.getInstance()
                                                                        .notify(
                                                                                "Stitching Complete",
                                                                                "Sample \"" + actualSampleName + "\" - "
                                                                                        + angleExposures.size()
                                                                                        + " angle(s)\n"
                                                                                        + "Project: "
                                                                                        + actualProjectsFolder,
                                                                                NotificationPriority.DEFAULT,
                                                                                NotificationEvent.STITCHING_COMPLETE);
                                                                TileCleanupHelper.performCleanup(tempTileDir);
                                                            })
                                                            .exceptionally(ex -> {
                                                                logger.error("Stitching failed", ex);
                                                                Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                                                        "Stitching failed:\n" + ex.getMessage(),
                                                                        "Stitching Error"));

                                                                NotificationService.getInstance()
                                                                        .notify(
                                                                                "Stitching Error",
                                                                                "Sample \"" + actualSampleName
                                                                                        + "\" failed\n" + "Error: "
                                                                                        + ex.getMessage(),
                                                                                NotificationPriority.HIGH,
                                                                                NotificationEvent.STITCHING_ERROR);
                                                                return null;
                                                            });

                                            return stitchFuture;
                                        })
                                        .exceptionally(ex -> {
                                            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                                            if (cause instanceof java.util.concurrent.CancellationException
                                                    && WORKFLOW_SAVED.equals(cause.getMessage())) {
                                                logger.info("Saved as a workflow step; nothing was acquired");
                                            } else if (cause instanceof java.util.concurrent.CancellationException) {
                                                logger.info("Acquisition workflow canceled by user");
                                            } else {
                                                logger.error("Workflow failed", ex);
                                                String errorMessage =
                                                        qupath.ext.qpsc.service.microscope.ServerErrorText.readable(
                                                                cause.getMessage() != null
                                                                        ? cause.getMessage()
                                                                        : ex.getMessage());
                                                Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                                        errorMessage, "Acquisition Error"));

                                                NotificationService.getInstance()
                                                        .notify(
                                                                "Acquisition Error",
                                                                "Sample \"" + actualSampleName + "\" failed\n"
                                                                        + "Error: " + errorMessage,
                                                                NotificationPriority.HIGH,
                                                                NotificationEvent.ACQUISITION_ERROR);
                                            }
                                            return null;
                                        });
                            })
                            .exceptionally(ex -> {
                                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                                String message = cause.getMessage();

                                // Defensive: if the failure happened between setAcquisitionActive(true)
                                // (line ~336) and the acquisitionFuture.whenComplete registration that
                                // normally clears it (line ~505), the flag is stuck. Clearing it here
                                // is idempotent in the happy path (whenComplete already cleared it) and
                                // recovers the StageMap from a permanent "Locked during acquisition"
                                // state in the rare-exception path.
                                MicroscopeController.getInstance().setAcquisitionActive(false);

                                // User cancellation from dialogs (angle selection, background mismatch)
                                // can arrive as CancellationException or as a message containing
                                // specific cancel tokens.
                                boolean isCancellation = cause instanceof java.util.concurrent.CancellationException
                                        || (message != null
                                                && (message.contains("BACKGROUND_MISMATCH_CANCELLED")
                                                        || message.contains("ANGLE_SELECTION_CANCELLED")));

                                if (isCancellation) {
                                    logger.info("Acquisition canceled by user");
                                    Platform.runLater(() -> qupath.fx.dialogs.Dialogs.showInfoNotification(
                                            "Acquisition Canceled", "Acquisition was canceled by user request"));
                                } else {
                                    logger.error("Workflow failed", ex);
                                    final String finalErrorMsg =
                                            qupath.ext.qpsc.service.microscope.ServerErrorText.readable(message);
                                    Platform.runLater(
                                            () -> UIFunctions.notifyUserOfError(finalErrorMsg, "Acquisition Error"));
                                }
                                return null;
                            });
                })
                .exceptionally(ex -> {
                    // Anything thrown while the run is being set up, before a future exists to carry it.
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (cause instanceof java.util.concurrent.CancellationException) {
                        return null;
                    }
                    logger.error("Bounded acquisition could not be started", ex);
                    MicroscopeController.getInstance().setAcquisitionActive(false);
                    String text = qupath.ext.qpsc.service.microscope.ServerErrorText.readable(
                            cause.getMessage() != null ? cause.getMessage() : cause.toString());
                    Platform.runLater(() -> UIFunctions.notifyUserOfError(text, "Acquisition Error"));
                    return null;
                });
    }
}
