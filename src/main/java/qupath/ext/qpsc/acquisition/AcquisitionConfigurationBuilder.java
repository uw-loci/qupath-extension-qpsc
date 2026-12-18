package qupath.ext.qpsc.acquisition;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.background.BackgroundProfiles;
import qupath.ext.qpsc.background.BackgroundSettingsReader;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.BackgroundValidationResult;
import qupath.ext.qpsc.model.ChannelExposure;
import qupath.ext.qpsc.model.FlatfieldMethod;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.service.AcquisitionCommandBuilder;

/**
 * Centralized builder for acquisition configuration that consolidates duplicated logic
 * from BoundedAcquisitionWorkflow and AcquisitionManager.
 */
public class AcquisitionConfigurationBuilder {

    private static final Logger logger = LoggerFactory.getLogger(AcquisitionConfigurationBuilder.class);

    /**
     * Configuration record containing all acquisition parameters
     */
    public record AcquisitionConfiguration(
            String objective,
            String detector,
            double WSI_pixelSize_um,
            boolean bgEnabled,
            String bgMethod,
            String bgFolder,
            int afTiles,
            int afSteps,
            double afRange,
            List<String> processingSteps,
            AcquisitionCommandBuilder commandBuilder) {}

    /**
     * Whether background correction will effectively run for this
     * {@code (modality, detector)} pair, accounting for the YAML enabled flag,
     * the monochrome flat-field correction user-preference override, and
     * JAI handling. Mirrors the gating inside {@link #buildConfiguration} so
     * pre-acquisition checks (e.g. the background/profile illumination warning)
     * can decide whether a mismatch is even relevant without running the full
     * build. Kept in sync with that block by hand -- if the gating there changes,
     * update here too.
     *
     * @param configManager config manager for the active microscope
     * @param baseModality   base modality name
     * @param detector       detector id in use
     * @return true if flat-field correction will be applied
     */
    public static boolean isBackgroundCorrectionEffectivelyEnabled(
            MicroscopeConfigManager configManager, String baseModality, String detector) {
        boolean bgEnabled = configManager.isBackgroundCorrectionEnabled(baseModality);
        String bgBaseFolder = configManager.getBackgroundProfileFolder();
        if (!configManager.isJAICamera(detector)) {
            boolean monoPref =
                    effectiveFlatfieldMethod(configManager, baseModality, detector) == FlatfieldMethod.BACKGROUND;
            if (bgEnabled && !monoPref) {
                bgEnabled = false;
            } else if (!bgEnabled && monoPref && bgBaseFolder != null) {
                bgEnabled = true;
            }
        }
        if (ModalityRegistry.getHandler(baseModality).reconstructsFromBackground()) {
            bgEnabled = bgBaseFolder != null;
        }
        return bgEnabled;
    }

    /**
     * Whether a run with this hardware saves its tiles raw, on a modality that does not build its
     * images from the background: the operator asked for it for this run, or background
     * correction is in effect and its configured method is "none".
     *
     * @param configManager config manager for the active microscope
     * @param baseModality base modality name
     * @param detector detector id in use
     * @param requestedForRun the acquisition dialog's "Save raw tiles" choice for this run
     * @return true if the tiles get no flat-field correction on purpose
     */
    public static boolean savesRawTiles(
            MicroscopeConfigManager configManager, String baseModality, String detector, boolean requestedForRun) {
        return savesRawTiles(
                requestedForRun,
                isBackgroundCorrectionEffectivelyEnabled(configManager, baseModality, detector),
                configManager.getBackgroundCorrectionMethod(baseModality),
                ModalityRegistry.getHandler(baseModality).reconstructsFromBackground());
    }

    /**
     * The rule behind {@link #savesRawTiles(MicroscopeConfigManager, String, String, boolean)}.
     *
     * @param requestedForRun the acquisition dialog's "Save raw tiles" choice for this run
     * @param correctionEnabled whether background correction is in effect for the run
     * @param method the configured background correction method; may be null
     * @param reconstructsFromBackground whether the modality builds its images from the background
     */
    static boolean savesRawTiles(
            boolean requestedForRun, boolean correctionEnabled, String method, boolean reconstructsFromBackground) {
        return !reconstructsFromBackground
                && (requestedForRun
                        || (correctionEnabled && AcquisitionCommandBuilder.BACKGROUND_METHOD_NONE.equals(method)));
    }

    /**
     * The flat-field correction a run with this hardware uses. A JAI camera and LC-PolScope manage
     * theirs elsewhere, and a saved BaSiC choice falls back to background images on a modality
     * that takes no profile, such as brightfield.
     *
     * @param configManager config manager for the active microscope
     * @param baseModality base modality name
     * @param detector detector id in use; null when the caller has not resolved one
     * @return the method to use
     */
    public static FlatfieldMethod effectiveFlatfieldMethod(
            MicroscopeConfigManager configManager, String baseModality, String detector) {
        if ((detector != null && configManager.isJAICamera(detector))
                || ModalityRegistry.getHandler(baseModality).reconstructsFromBackground()) {
            return FlatfieldMethod.BACKGROUND;
        }
        FlatfieldMethod chosen = PersistentPreferences.getFlatfieldMethod();
        return chosen == FlatfieldMethod.BASIC
                        && !ModalityRegistry.getHandler(baseModality).supportsFlatfieldProfile()
                ? FlatfieldMethod.BACKGROUND
                : chosen;
    }

    /**
     * The BaSiC profile folder this run should send to the server.
     *
     * <p>Logs a WARN for each profile that recorded a different objective or detector than the
     * run's: a flat-field profile is good for one detector, objective and zoom. The run still
     * uses it.
     *
     * @param objective objective id in use; null when the caller has not resolved one (not compared)
     * @param detector detector id in use; null when the caller has not resolved one
     * @return the folder, or null when the run does not use a profile. It is sent even when this
     *     machine cannot see it: the server reads it, and warns if it holds no profile.
     */
    public static String flatfieldFolderForRun(
            MicroscopeConfigManager configManager, String baseModality, String objective, String detector) {
        if (effectiveFlatfieldMethod(configManager, baseModality, detector) != FlatfieldMethod.BASIC) {
            return null;
        }
        String folder = PersistentPreferences.getFlatfieldProfileFolder();
        if (folder == null || folder.isBlank()) {
            logger.warn("BaSiC correction chosen but no profile folder is set; acquiring uncorrected");
            return null;
        }
        for (String mismatch :
                qupath.ext.qpsc.background.FlatfieldProfiles.hardwareMismatches(folder, objective, detector)) {
            logger.warn("{} Folder: {}", mismatch, folder);
        }
        return folder;
    }

    /**
     * Builds a complete acquisition configuration from the provided parameters.
     *
     * @param sample Sample setup result containing hardware configuration
     * @param configFileLocation Path to microscope configuration file
     * @param modalityWithIndex Imaging mode with index (e.g., "ppm_20x_1")
     * @param regionName Name of the annotation/region being acquired
     * @param angleExposures List of rotation angles and exposures
     * @param projectsFolder Base folder for projects (e.g., "D:/2025QPSC/data")
     * @param sampleName The actual sample name to use for paths (from ProjectInfo, not sample dialog)
     * @param explicitPixelSize Pixel size in micrometers
     * @param wbMode White balance mode (e.g., "camera_awb", "per_angle") for background validation, or null to skip
     * @return Complete acquisition configuration
     */
    public static AcquisitionConfiguration buildConfiguration(
            SampleSetupResult sample,
            String configFileLocation,
            String acquisitionFolder,
            String regionName,
            List<AngleExposure> angleExposures,
            String projectsFolder,
            String sampleName,
            double explicitPixelSize,
            String wbMode) {
        return buildConfiguration(
                sample,
                configFileLocation,
                acquisitionFolder,
                regionName,
                angleExposures,
                null,
                projectsFolder,
                sampleName,
                explicitPixelSize,
                wbMode);
    }

    /**
     * Channel-aware overload. When {@code channelExposures} is non-null and
     * non-empty, the resulting command builder will emit {@code --channels}
     * and {@code --channel-exposures} in place of {@code --angles}/{@code --exposures}.
     *
     * @param channelExposures per-channel acquisition sequence, or null for angle-based acquisition
     */
    public static AcquisitionConfiguration buildConfiguration(
            SampleSetupResult sample,
            String configFileLocation,
            String acquisitionFolder,
            String regionName,
            List<AngleExposure> angleExposures,
            List<ChannelExposure> channelExposures,
            String projectsFolder,
            String sampleName,
            double explicitPixelSize,
            String wbMode) {
        return buildConfiguration(
                sample,
                configFileLocation,
                acquisitionFolder,
                regionName,
                angleExposures,
                channelExposures,
                projectsFolder,
                sampleName,
                explicitPixelSize,
                wbMode,
                false);
    }

    /**
     * Channel-aware overload that also carries the dialog's raw tiles choice.
     *
     * @param saveRawTiles the acquisition dialog's "Save raw tiles" choice: no flat-field
     *     correction of any kind for this run; ignored on a modality that builds its images from
     *     the background
     */
    public static AcquisitionConfiguration buildConfiguration(
            SampleSetupResult sample,
            String configFileLocation,
            String acquisitionFolder,
            String regionName,
            List<AngleExposure> angleExposures,
            List<ChannelExposure> channelExposures,
            String projectsFolder,
            String sampleName,
            double explicitPixelSize,
            String wbMode,
            boolean saveRawTiles) {

        MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configFileLocation);

        // Use explicit hardware selections from sample setup
        String objective = sample.objective();
        String detector = sample.detector();
        String baseModality = sample.modality();

        // Background correction settings from the imageprocessing config. The folder is the
        // active background profile's; without one there are no backgrounds, whatever the YAML
        // flag says, and the acquisition runs uncorrected with the usual warnings.
        boolean bgEnabled = configManager.isBackgroundCorrectionEnabled(baseModality);
        String bgMethod = configManager.getBackgroundCorrectionMethod(baseModality);
        String bgBaseFolder = configManager.getBackgroundProfileFolder();
        String bgProfileId = bgBaseFolder == null ? null : BackgroundProfiles.activeId();
        if (bgEnabled && bgBaseFolder == null) {
            logger.warn(
                    "Background correction is enabled for {} but no background profile is active (or the active"
                            + " one is missing); acquiring without background correction",
                    baseModality);
        }

        // For monochrome (non-JAI) detectors, the user's
        // flat-field correction choice in the acquisition dialog
        // overrides the YAML enabled flag. JAI cameras continue to use the
        // WB mode selector which bundles background correction.
        boolean isJai = configManager.isJAICamera(detector);
        if (!isJai) {
            boolean monoPref =
                    effectiveFlatfieldMethod(configManager, baseModality, detector) == FlatfieldMethod.BACKGROUND;
            if (bgEnabled && !monoPref) {
                logger.info("Monochrome BG correction disabled by user preference for {}", detector);
                bgEnabled = false;
            } else if (!bgEnabled && monoPref && bgBaseFolder != null) {
                // Treat the checkbox as an opt-in even when the YAML flag
                // hasn't been flipped yet (e.g. prior to the first successful
                // background collection through the updated workflow).
                logger.info("Monochrome BG correction enabled by user preference even though YAML enabled=false");
                bgEnabled = true;
                if (bgMethod == null) {
                    bgMethod = "divide";
                }
            }
        }
        // LC-PolScope: the background is part of the reconstruction, not a flat-field divide, so
        // neither the flat-field correction choice nor the
        // YAML enabled flag gates it. Whenever a background folder is configured it is sent; the
        // server checks it against the current LC calibration and refuses a mismatched one, and
        // reconstructs uncorrected (with a warning) when no background is there.
        if (ModalityRegistry.getHandler(baseModality).reconstructsFromBackground()) {
            bgEnabled = bgBaseFolder != null;
            if (!bgEnabled) {
                logger.warn(
                        "{}: no background folder configured; tiles reconstruct uncorrected. Collect a background.",
                        baseModality);
            }
        }

        // Resolve detector-specific background folder path (WB-mode aware)
        String bgFolder = null;
        if (bgEnabled && bgBaseFolder != null) {
            bgFolder = BackgroundSettingsReader.resolveBackgroundFolder(
                    bgBaseFolder, baseModality, objective, detector, wbMode);
            // Channel backgrounds are collected one level deeper, in a folder per acquisition
            // profile (<base>/<detector>/<family>/<mag>/<profile>/<channel>.tif), and the server
            // looks for <channel>.tif directly in the folder it is sent. Sending the folder above
            // it meant channel backgrounds were collected and never found -- fluorescence and
            // LC-PolScope alike. Use the profile folder whenever it exists.
            if (channelExposures != null && !channelExposures.isEmpty()) {
                String profileKey = configManager.resolveProfileKey(baseModality, objective);
                String channelFolder = profileKey == null
                        ? null
                        : BackgroundSettingsReader.resolveChannelBackgroundFolder(
                                bgBaseFolder, baseModality, objective, detector, profileKey);
                if (channelFolder != null && new java.io.File(channelFolder).isDirectory()) {
                    bgFolder = channelFolder;
                } else {
                    logger.warn(
                            "No channel background folder for profile '{}' at {}; the acquisition will look in {}"
                                    + " and run uncorrected if the channels are not there",
                            profileKey,
                            channelFolder,
                            bgFolder);
                }
            }
            logger.info("Resolved background folder path: {}", bgFolder);
        }

        // Get autofocus parameters (skip entirely if user disabled all autofocus)
        boolean autofocusDisabled = qupath.ext.qpsc.preferences.AutofocusPolicy.offForAcquisition();
        int afTiles = 5; // defaults
        int afSteps = 11;
        double afRange = 50.0;

        if (autofocusDisabled) {
            logger.warn("ALL AUTOFOCUS DISABLED by user preference. Focus drift will NOT be corrected.");
        } else {
            Map<String, Object> afParams = configManager.getAutofocusParams(objective);

            if (afParams != null) {
                if (afParams.get("n_tiles") instanceof Number) {
                    afTiles = ((Number) afParams.get("n_tiles")).intValue();
                }
                if (afParams.get("n_steps") instanceof Number) {
                    afSteps = ((Number) afParams.get("n_steps")).intValue();
                }
                if (afParams.get("search_range_um") instanceof Number) {
                    afRange = ((Number) afParams.get("search_range_um")).doubleValue();
                }
                logger.debug(
                        "Using objective-specific autofocus parameters for {}: tiles={}, steps={}, range={}um",
                        objective,
                        afTiles,
                        afSteps,
                        afRange);
            } else {
                logger.warn(
                        "No autofocus parameters found for objective {}. Using generic defaults: tiles={}, steps={}, range={}um. "
                                + "This may result in suboptimal focus quality. Consider adding autofocus configuration for this objective.",
                        objective,
                        afTiles,
                        afSteps,
                        afRange);

                // Show user warning for missing autofocus configuration
                showAutofocusConfigurationWarning(objective, afTiles, afSteps, afRange);
            }
        }

        // Determine processing pipeline based on detector properties
        List<String> processingSteps = new ArrayList<>();
        if (configManager.detectorRequiresDebayering(detector)) {
            processingSteps.add("debayer");
        }
        boolean rawTiles = savesRawTiles(
                saveRawTiles,
                bgEnabled,
                bgMethod,
                ModalityRegistry.getHandler(baseModality).reconstructsFromBackground());
        if (bgEnabled && bgFolder != null && !rawTiles) {
            processingSteps.add("background_correction");
        }

        // Determine whether this modality is non-rotation (BF, fluorescence,
        // etc.) so the command builder can omit --angles and send only the
        // unified exposure via --exposures.
        ModalityHandler modalityHandler = ModalityRegistry.getHandler(baseModality);
        boolean isNonRotation = modalityHandler != null && modalityHandler.getDefaultAngleCount() <= 1;

        boolean channelBased = channelExposures != null && !channelExposures.isEmpty();

        // Defensive: when channel-based, force angleExposures to an empty list so any
        // stale angle data from upstream cannot be emitted alongside --channels. Mutual
        // exclusion is enforced in the command builder already, but this guarantees a
        // single source of truth even if a caller resolution path drifts.
        if (channelBased) {
            angleExposures = List.of();
        }

        // Build enhanced acquisition command
        // White balance mode is set later by the caller via .wbMode() from the dialog selection.
        // Use the sampleName parameter (from ProjectInfo) - NOT sample.sampleName() which may differ
        AcquisitionCommandBuilder acquisitionBuilder = AcquisitionCommandBuilder.builder()
                .yamlPath(configFileLocation)
                .projectsFolder(projectsFolder)
                .sampleLabel(sampleName)
                .scanType(acquisitionFolder)
                .regionName(regionName)
                .angleExposures(angleExposures)
                .nonRotation(isNonRotation)
                .hardware(objective, detector, explicitPixelSize)
                .processingPipeline(processingSteps);

        if (channelBased) {
            acquisitionBuilder.channelExposures(channelExposures);
        }

        // Only add autofocus parameters if autofocus is enabled
        if (!autofocusDisabled) {
            acquisitionBuilder.autofocus(afTiles, afSteps, afRange);
        }

        // The background profile's own white balance for this mode, when it keeps one. Without
        // it the server applies the scope-wide calibration; the operator was asked about that
        // before the run (ProfileWhiteBalanceGate).
        if (wbMode != null && configManager.hasProfileWhiteBalance(wbMode, baseModality, objective, detector)) {
            String wbFolder = qupath.ext.qpsc.background.ProfileWhiteBalance.folder(
                    configManager.getBackgroundProfileFolder(), baseModality, objective, detector, wbMode);
            if (wbFolder != null) {
                acquisitionBuilder.wbFolder(wbFolder);
                logger.info("White balance from the background profile: {}", wbFolder);
            }
        }

        // Method "none": tiles are saved raw. Nothing is validated against a background, and
        // the server needs no folder.
        if (rawTiles) {
            logger.warn(
                    "{}: tiles are saved RAW, with no flat-field correction ({})",
                    baseModality,
                    saveRawTiles
                            ? "\"Save raw tiles\" was ticked in the acquisition dialog"
                            : "background_correction." + baseModality + ".method is 'none' in the imageprocessing"
                                    + " config");
            acquisitionBuilder.rawTiles();
        } else if (bgEnabled && bgMethod != null && bgFolder != null) {
            // Perform background validation to determine which angles should have correction disabled.
            // Skipped entirely for channel-based acquisitions -- the per-angle disable concept
            // doesn't apply when there are no rotation angles.
            List<Double> disabledAngles = new ArrayList<>();
            try {
                BackgroundSettingsReader.BackgroundSettings backgroundSettings = channelBased
                        ? null
                        : BackgroundSettingsReader.findBackgroundSettings(
                                bgBaseFolder, baseModality, objective, detector, wbMode);

                if (backgroundSettings != null) {
                    ModalityHandler handler = ModalityRegistry.getHandler(baseModality);
                    BackgroundValidationResult validation =
                            handler.validateBackgroundSettings(backgroundSettings, angleExposures, wbMode);

                    // Only disable angles that have no background image at all
                    disabledAngles.addAll(validation.anglesWithoutBackground);
                    // Exposure mismatches are logged as warnings but do NOT disable correction.
                    // Flat field correction (divide method) is exposure-independent: the spatial
                    // illumination pattern (bg_pixel/bg_mean ratio) is constant regardless of
                    // exposure time. Disabling correction for exposure mismatch prevents critical
                    // vignetting correction from running.
                    if (!validation.angleswithExposureMismatches.isEmpty()) {
                        logger.warn(
                                "Exposure mismatch detected for angles {} "
                                        + "(background vs. acquisition exposures differ by >0.1ms). "
                                        + "Flat field correction will still be applied - "
                                        + "verify background image quality if artifacts appear.",
                                validation.angleswithExposureMismatches);
                    }

                    if (validation.wbModeMismatch) {
                        logger.warn(
                                "WB mode mismatch: background was collected with '{}' but acquisition uses '{}'",
                                validation.backgroundWbMode,
                                validation.currentWbMode);
                    }

                    logger.info(
                            "Background validation: {} angles will have correction disabled", disabledAngles.size());
                    if (!disabledAngles.isEmpty()) {
                        logger.info("Disabled angles: {}", disabledAngles);
                        // Surface a NON-blocking warning so the operator knows correction
                        // is silently off for these angles (missing background image) --
                        // acquisition still proceeds. Mirrors showAutofocusConfigurationWarning's
                        // "warn from this off-FX build path via Platform.runLater" pattern, but
                        // uses a toast (not a modal) since this is advisory, not a gate.
                        String angleList = disabledAngles.stream()
                                .map(a -> String.format("%.1f", a))
                                .collect(java.util.stream.Collectors.joining(", "));
                        javafx.application.Platform.runLater(() -> qupath.fx.dialogs.Dialogs.showWarningNotification(
                                "Background Subtraction",
                                "No background subtraction for angle(s) " + angleList
                                        + " deg -- no matching background image. Acquisition will proceed."));
                    }
                }
            } catch (Exception e) {
                logger.warn(
                        "Error during background validation, proceeding without angle-specific disabling: {}",
                        e.getMessage());
            }

            acquisitionBuilder.backgroundCorrection(true, bgMethod, bgFolder, disabledAngles);
            acquisitionBuilder.backgroundProfile(bgProfileId);
        }
        acquisitionBuilder.flatfieldFolder(
                rawTiles ? null : flatfieldFolderForRun(configManager, baseModality, objective, detector));

        // Z-stack configuration from persistent preferences
        if (PersistentPreferences.isZStackEnabled()) {
            double range = qupath.ext.qpsc.preferences.ZStackSelection.rangeUm();
            double step = PersistentPreferences.getZStackStep();
            double halfRange = range / 2.0;
            acquisitionBuilder.enableZStack(-halfRange, halfRange, step);
            // A fixed center applies only without autofocus; with it, each stack follows the
            // focus found at its tile.
            Double zCenter = qupath.ext.qpsc.preferences.ZStackSelection.plan().centerUm();
            if (zCenter != null && autofocusDisabled) {
                acquisitionBuilder.zStackCenter(zCenter);
            }

            String displayName = PersistentPreferences.getZStackProjection();
            String code =
                    switch (displayName) {
                        case "Min Intensity" -> "min";
                        case "Sum" -> "sum";
                        case "Mean" -> "mean";
                        case "Std Deviation" -> "std";
                        // Focus-aware fusion: takes each pixel from the Z-plane where that
                        // pixel is sharpest. The only projection here that is correct for
                        // brightfield -- max/min/mean assume the wanted signal is the
                        // brightest or darkest, and in transmitted light the brightest
                        // pixels are empty background and the most defocused tissue.
                        case "Extended Depth of Field" -> "edf";
                        // "None" preserves every Z-plane (and, with time-lapse, every
                        // timepoint) so the stitcher assembles a 5D mosaic instead of a
                        // projected 2D image. The server keys preserve-mode off "none".
                        case "None" -> "none";
                        default -> "max";
                    };
            acquisitionBuilder.zProjection(code);
            if ("edf".equals(code)) {
                // Only EDF has tuning; the builder drops these for any other
                // projection, so passing them unconditionally would be harmless
                // but misleading in the log.
                acquisitionBuilder.edfSettings(
                        PersistentPreferences.getEdfMetric(),
                        PersistentPreferences.getEdfWindow(),
                        PersistentPreferences.getEdfIndexSmooth());
                logger.info(
                        "Z-stack enabled: range=+/-{} um, step={} um, projection=edf "
                                + "(metric={}, window={}, indexSmooth={})",
                        halfRange,
                        step,
                        PersistentPreferences.getEdfMetric(),
                        PersistentPreferences.getEdfWindow(),
                        PersistentPreferences.getEdfIndexSmooth());
            } else {
                logger.info("Z-stack enabled: range=+/-{} um, step={} um, projection={}", halfRange, step, code);
            }
        }

        // LC-PolScope background drift correction: the AUTOFOCUS section's checkbox, sent on
        // every LC-PolScope run so the dialog, not a forgotten YAML block, decides.
        if (ModalityRegistry.getHandler(baseModality)
                instanceof qupath.ext.qpsc.modality.lcpolscope.LCPolScopeModalityHandler) {
            boolean driftOn = PersistentPreferences.isBackgroundDriftCorrection();
            double driftIntervalMin = PersistentPreferences.getBackgroundDriftIntervalMin();
            acquisitionBuilder.backgroundDrift(driftOn, driftIntervalMin);
            logger.info(
                    "Background drift correction: {}",
                    PersistentPreferences.describeBackgroundDrift(driftOn, driftIntervalMin));
        }

        // Time-lapse configuration from persistent preferences
        if (PersistentPreferences.isTimeLapseEnabled()) {
            int timepoints = PersistentPreferences.getTimeLapseTimepoints();
            double intervalSec = PersistentPreferences.getTimeLapseIntervalSec();
            if (timepoints < 2) {
                logger.warn(
                        "Time-lapse is on with {} timepoint(s): the run takes a single pass. Set 2 or more "
                                + "timepoints in the acquisition dialog's Time-lapse section.",
                        timepoints);
            }
            acquisitionBuilder.timeLapse(timepoints, intervalSec);
            String timeProjection = timeProjectionCode(PersistentPreferences.getTimeLapseProjection());
            acquisitionBuilder.timeProjection(timeProjection);
            qupath.ext.qpsc.model.TimeLapseOrder order = PersistentPreferences.getTimeLapseOrder();
            acquisitionBuilder.timeOrder(order.code());
            logger.info(
                    "Time-lapse enabled: timepoints={}, interval={} s, projection={}, order={}",
                    timepoints,
                    intervalSec,
                    timeProjection == null ? "none (every timepoint kept)" : timeProjection,
                    order.code());
        }

        return new AcquisitionConfiguration(
                objective,
                detector,
                explicitPixelSize,
                bgEnabled,
                bgMethod,
                rawTiles ? null : bgFolder,
                afTiles,
                afSteps,
                afRange,
                processingSteps,
                acquisitionBuilder);
    }

    /**
     * Helper method to extract magnification from objective name
     * Extracted from duplicated code in both workflows
     */
    private static String extractMagnificationFromObjective(String objective) {
        if (objective != null && objective.contains("_")) {
            String[] parts = objective.split("_");
            for (String part : parts) {
                if (part.toUpperCase(Locale.ROOT).endsWith("X")) {
                    return part.toLowerCase(Locale.ROOT);
                }
            }
        }
        return "unknown";
    }

    /**
     * Shows a warning dialog when autofocus parameters are missing for an objective.
     * This prevents silent degradation of focus quality.
     */
    private static void showAutofocusConfigurationWarning(
            String objective, int defaultTiles, int defaultSteps, double defaultRange) {
        javafx.application.Platform.runLater(() -> {
            javafx.scene.control.Alert warning =
                    new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
            warning.setTitle("Autofocus Configuration Missing");
            warning.setHeaderText("No autofocus parameters found for " + objective);

            StringBuilder message = new StringBuilder();
            message.append("No objective-specific autofocus parameters were found in the configuration.\n\n");
            message.append("Using generic defaults:\n");
            message.append(String.format("- Focus tiles: %d\n", defaultTiles));
            message.append(String.format("- Focus steps: %d\n", defaultSteps));
            message.append(String.format("- Search range: %.1f um\n\n", defaultRange));
            message.append(
                    "This may result in suboptimal focus quality, especially for high-magnification objectives.\n\n");
            message.append("Recommendation: Add autofocus configuration for ").append(objective);
            message.append(" in the microscope configuration file for optimal performance.");

            warning.setContentText(message.toString());
            warning.setResizable(true);
            warning.getDialogPane().setPrefWidth(500);
            warning.getDialogPane().setPrefHeight(350);

            qupath.ext.qpsc.ui.DialogOwner.own(warning);
            warning.showAndWait();
        });
    }

    /**
     * The server's time projection for the time-lapse preference's display name, or null
     * to keep every timepoint.
     */
    public static String timeProjectionCode(String displayName) {
        if (displayName == null) {
            return null;
        }
        return switch (displayName) {
            case "Mean" -> "mean";
            case "Max Intensity" -> "max";
            case "Min Intensity" -> "min";
            case "Sum" -> "sum";
            case "Std Deviation" -> "std";
            default -> null;
        };
    }
}
