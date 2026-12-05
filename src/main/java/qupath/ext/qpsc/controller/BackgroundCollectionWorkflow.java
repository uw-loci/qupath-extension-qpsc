package qupath.ext.qpsc.controller;

import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import qupath.ext.qpsc.QPScopeChecks;
import qupath.ext.qpsc.background.BackgroundProfiles;
import qupath.ext.qpsc.background.BackgroundSettingsReader;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.Channel;
import qupath.ext.qpsc.model.WbMode;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.ui.background.BackgroundCollectionController;
import qupath.ext.qpsc.utilities.MinorFunctions;
import qupath.fx.dialogs.Dialogs;

/**
 * BackgroundCollectionWorkflow - Simplified workflow for acquiring flat field correction backgrounds
 *
 * <p>This workflow provides an easy way to acquire background images for flat field correction:
 * <ol>
 *   <li>User selects modality and adjusts exposure times</li>
 *   <li>User positions microscope at clean, blank area</li>
 *   <li>Backgrounds are acquired for all angles with no processing</li>
 *   <li>Images are saved in the correct folder structure with proper names</li>
 * </ol>
 *
 * <p>Key features:
 * <ul>
 *   <li>No project creation or sample acquisition tracking</li>
 *   <li>No image processing (debayering, white balance, etc.)</li>
 *   <li>Direct save to background folder structure</li>
 *   <li>Exposure time persistence to YAML config</li>
 * </ul>
 *
 * @author Mike Nelson
 * @since 2.0
 */
public class BackgroundCollectionWorkflow {

    private static final Logger logger = LoggerFactory.getLogger(BackgroundCollectionWorkflow.class);

    /**
     * The one label for the handoff from a calibration into this workflow. A background set is
     * collected at the exposures, lamp level and (for LC-PolScope) palette in force at the time,
     * so every calibration that changes one of those offers this button, and it means the same
     * thing everywhere: open the collection dialog on the hardware that was just calibrated.
     */
    public static final String COLLECT_NOW = "Collect background now...";

    /**
     * What the collection dialog opens on. Every field may be null: the dialog then keeps the
     * default it would have had anyway (the live objective, the last detector, the last
     * white-balance mode), so a caller that knows only the modality passes only that.
     */
    public record Preselection(String modality, String objective, String detector, WbMode wbMode) {
        /** Modality only: the dialog resolves the objective and detector from what is mounted. */
        public static Preselection of(String modality) {
            return new Preselection(modality, null, null, null);
        }
    }

    /** Opens the collection dialog on the given hardware. */
    public static void run(Preselection preselection) {
        preselect(preselection);
        run();
    }

    /**
     * Records the preselection where the dialog reads its defaults: the shared modality and
     * objective state and the last-detector and WB-mode preferences, the same route the
     * Acquisition Wizard takes before it launches a sub-workflow. A modality the loaded
     * configuration does not declare is left alone, so the dialog does not open on nothing.
     */
    static void preselect(Preselection preselection) {
        if (preselection == null) {
            return;
        }
        if (preselection.modality() != null) {
            var state = qupath.ext.qpsc.state.ModalityState.getInstance();
            Set<String> valid = state.getValidModalities();
            if (valid.isEmpty() || valid.contains(preselection.modality())) {
                state.setModality(preselection.modality());
            } else {
                logger.warn(
                        "Background collection: modality '{}' is not in the loaded configuration; keeping '{}'",
                        preselection.modality(),
                        state.getModality());
            }
        }
        if (preselection.objective() != null) {
            qupath.ext.qpsc.state.ObjectiveState.getInstance().setObjective(preselection.objective());
        }
        if (preselection.detector() != null) {
            PersistentPreferences.setLastDetector(preselection.detector());
        }
        if (preselection.wbMode() != null) {
            PersistentPreferences.setLastWhiteBalanceMode(preselection.wbMode().getDisplayName());
        }
    }

    /**
     * Adds {@link #COLLECT_NOW} to a calibration's result dialog. Pressing it closes the dialog
     * and opens collection on {@code preselection}. Works for a dialog shown with either
     * {@code show()} or {@code showAndWait()}: the dialog closes first, the collection dialog
     * opens on the next FX pulse.
     */
    public static void offerCollection(Alert done, Preselection preselection) {
        Runnable open = () -> run(preselection);
        ButtonType collect = new ButtonType(COLLECT_NOW, ButtonBar.ButtonData.OK_DONE);
        done.getButtonTypes().add(collect);
        done.getDialogPane()
                .lookupButton(collect)
                .addEventFilter(javafx.event.ActionEvent.ACTION, event -> Platform.runLater(open));
    }

    /**
     * Main entry point for background collection workflow.
     * Shows UI for modality selection and exposure adjustment, then acquires backgrounds.
     */
    public static void run() {
        logger.info("Starting background collection workflow");

        // showDialog() already handles Platform.runLater() internally --
        // no outer runLater needed (avoids double-nesting delay)
        BackgroundCollectionController.showDialog()
                .thenAccept(result -> {
                    if (result != null) {
                        logger.info(
                                "Background collection parameters received: modality={}, angles={}",
                                result.modality(),
                                result.angleExposures().size());

                        // Execute background acquisition
                        CompletableFuture.runAsync(() -> {
                                    executeBackgroundAcquisition(
                                            result.modality(),
                                            result.objective(),
                                            result.detector(),
                                            result.angleExposures(),
                                            result.outputPath(),
                                            result.backgroundProfile(),
                                            result.wbMode(),
                                            result.targetIntensity(),
                                            result.profileKey(),
                                            result.exposureMode(),
                                            result.positions());
                                })
                                .exceptionally(ex -> {
                                    logger.error("Background acquisition failed", ex);
                                    Platform.runLater(() -> {
                                        UserErrors.show(
                                                logger,
                                                "Background Acquisition Error",
                                                "Failed to execute background acquisition: " + ex.getMessage());
                                    });
                                    return null;
                                });
                    } else {
                        // Also the path taken after a collection run from inside the dialog.
                        logger.info("Background collection dialog closed");
                    }
                })
                .exceptionally(ex -> {
                    logger.error("Error in background collection dialog", ex);
                    Platform.runLater(() -> UserErrors.show(
                            logger,
                            "Background Collection Error",
                            "Failed to show background collection dialog: " + ex.getMessage()));
                    return null;
                });
    }

    /**
     * Executes background acquisition directly (called from BackgroundCollectionController
     * when the dialog stays open during acquisition).
     */
    public static void executeBackgroundAcquisitionDirect(
            String modality,
            String objective,
            String detector,
            List<AngleExposure> angleExposures,
            String outputPath,
            String backgroundProfile,
            String wbMode,
            double targetIntensity,
            String profileKey,
            String exposureMode,
            MicroscopeSocketClient.BackgroundPositions positions) {
        executeBackgroundAcquisition(
                modality,
                objective,
                detector,
                angleExposures,
                outputPath,
                backgroundProfile,
                wbMode,
                targetIntensity,
                profileKey,
                exposureMode,
                positions);
    }

    /**
     * Executes the background acquisition process via socket communication.
     *
     * @param modality The modality (e.g., "ppm")
     * @param objective The selected objective
     * @param angleExposures List of angle-exposure pairs
     * @param outputPath the background base folder; the set is written under
     *     {@code <outputPath>/profiles/<backgroundProfile>/...}
     * @param backgroundProfile the background profile (id) to collect into; required
     * @param wbMode White balance mode: "camera_awb", "simple", "per_angle", or "off"
     * @param targetIntensity Target median intensity for adaptive exposure (0 = use server default)
     * @param positions where to collect: the current position, or several combined (null = current)
     */
    private static void executeBackgroundAcquisition(
            String modality,
            String objective,
            String detector,
            List<AngleExposure> angleExposures,
            String outputPath,
            String backgroundProfile,
            String wbMode,
            double targetIntensity,
            String profileKey,
            String exposureMode,
            MicroscopeSocketClient.BackgroundPositions positions) {
        logger.info(
                "Executing background acquisition for modality '{}' with {} angles, "
                        + "wbMode={}, detector={}, profile={}, exposureMode={}, backgroundProfile={}",
                modality,
                angleExposures.size(),
                wbMode,
                detector,
                profileKey,
                exposureMode,
                backgroundProfile);

        // Every background lives in a background profile (the sample setup it was collected
        // for). Without one there is nowhere to file the set, so stop before touching the camera.
        java.util.Optional<BackgroundProfiles.BackgroundProfile> targetProfile =
                BackgroundProfiles.find(outputPath, backgroundProfile);
        if (targetProfile.isEmpty()) {
            String why = backgroundProfile == null || backgroundProfile.isBlank()
                    ? "No background profile is selected."
                    : "The background profile '" + backgroundProfile + "' does not exist under " + outputPath + ".";
            logger.error("Background collection refused: {}", why);
            Platform.runLater(() -> UserErrors.show(
                    logger,
                    "Background Collection",
                    why + "\n\nBackgrounds are filed by background profile (the slide carrier, slide source and"
                            + " medium they were collected for). Create or choose one in the Background Collection"
                            + " dialog, or in Utilities > Image Quality > Background Profiles, then collect again."));
            return;
        }
        final String profileFolder = targetProfile.get().folder().toString();

        // Block if MicroManager's pixel size disagrees with the chosen objective. The output
        // folder structure encodes the objective magnification; a mismatch would file the
        // background for the wrong magnification and silently corrupt later acquisitions that
        // load it.
        if (objective != null && detector != null) {
            try {
                String configFileLocation0 = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                var configManager0 = MicroscopeConfigManager.getInstance(configFileLocation0);
                Double configPx = configManager0.getHardwarePixelSize(objective, detector);
                if (configPx != null
                        && configPx > 0.0
                        && !QPScopeChecks.validateObjectivePixelSize(objective, detector, modality, configPx)) {
                    logger.info("Background collection canceled by objective pixel-size mismatch");
                    return;
                }
                if (!QPScopeChecks.validateCameraRoi(detector)) {
                    logger.info("Background collection canceled by camera ROI mismatch");
                    return;
                }
            } catch (Exception ex) {
                logger.warn("Could not validate pixel size before background collection: {}", ex.getMessage());
                // Non-fatal -- proceed
            }
        }

        // Stop live viewer before background acquisition -- the server will snap images
        // which stops continuous acquisition at the hardware level. Without this, the
        // Live:ON button stays lit while the camera is actually stopped, causing desync.
        MicroscopeController.LiveViewState liveViewState =
                MicroscopeController.getInstance().stopAllLiveViewing();

        try {
            // Get socket client from MicroscopeController
            MicroscopeSocketClient socketClient =
                    MicroscopeController.getInstance().getSocketClient();

            // Ensure connection
            if (!MicroscopeController.getInstance().isConnected()) {
                logger.info("Connecting to microscope server for background acquisition");
                MicroscopeController.getInstance().userTriggeredConnect();
            }

            // Build parameters
            String configFileLocation = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            var configManager = MicroscopeConfigManager.getInstance(configFileLocation);

            // Detector now comes from the caller (BackgroundCollectionController
            // dropdown). Fall back to first-available only if the caller didn't
            // pass one (legacy paths) so we still produce a usable folder.
            if (detector == null || detector.isEmpty()) {
                Set<String> availableDetectors = configManager.getAvailableDetectors();
                detector = availableDetectors.isEmpty()
                        ? null
                        : availableDetectors.iterator().next();
                if (detector != null) {
                    logger.warn(
                            "BackgroundCollectionWorkflow: caller did not pass detector; "
                                    + "falling back to first available '{}'",
                            detector);
                }
            }

            // Resolve the acquisition profile so the server applies (and reports)
            // the right lamp intensity. If the caller passed one, trust it;
            // otherwise derive it from modality + objective -- but only when the
            // caller did not explicitly opt out via TARGET mode. In TARGET mode
            // the user said "no profile binding; hardware was set via the LV
            // Camera tab", so auto-resolving here would silently re-bind the
            // background to a profile.
            boolean targetModeNoProfile = PersistentPreferences.BG_EXPOSURE_MODE_TARGET.equalsIgnoreCase(exposureMode);
            String effectiveProfileKey;
            if (profileKey != null && !profileKey.isBlank()) {
                effectiveProfileKey = profileKey;
            } else if (targetModeNoProfile) {
                effectiveProfileKey = null;
            } else {
                effectiveProfileKey = configManager.resolveProfileKey(modality, objective);
            }
            Double profileIllumination = effectiveProfileKey != null
                    ? configManager.getProfileIlluminationIntensity(effectiveProfileKey)
                    : null;

            // Channel-based modalities (fluorescence) collect one background per
            // in-use channel, keyed by profile -- a separate path from the
            // angle-based collection below.
            List<qupath.ext.qpsc.model.Channel> profileChannels =
                    effectiveProfileKey != null ? configManager.getChannelsForProfile(effectiveProfileKey) : List.of();
            if (!profileChannels.isEmpty()) {
                executeChannelBackgroundAcquisition(
                        socketClient,
                        configFileLocation,
                        configManager,
                        modality,
                        objective,
                        detector,
                        outputPath,
                        profileFolder,
                        backgroundProfile,
                        effectiveProfileKey,
                        profileIllumination,
                        profileChannels,
                        positions);
                return;
            }

            // Resolve the output folder through the SAME canonical helper the
            // acquisition read-side uses (BackgroundSettingsReader.resolveBackgroundFolder).
            // Critically, that helper maps wbMode "off" (monochrome / no-WB) to the
            // FLAT base path (<detector>/<modalityFamily>/<mag>) -- NOT a "/off"
            // subfolder. The previous ad-hoc build appended every non-empty wbMode
            // (including "off") as a subfolder, so monochrome brightfield backgrounds
            // landed in ".../10x/off" while acquisition kept reading the flat
            // ".../10x" path and picked up a stale background. Routing both sides
            // through one helper makes the paths impossible to diverge again.
            String finalOutputPath = outputPath;
            if (objective != null && detector != null) {
                String effectiveWbMode = (wbMode == null || wbMode.isEmpty()) ? "off" : wbMode;
                String resolved = BackgroundSettingsReader.resolveBackgroundFolder(
                        profileFolder, modality, objective, detector, effectiveWbMode);
                if (resolved != null) {
                    finalOutputPath = resolved;
                }
            }

            // Create output directory
            java.io.File outputDir = new java.io.File(finalOutputPath);
            if (!outputDir.exists() && !outputDir.mkdirs()) {
                throw new IOException("Failed to create output directory: " + finalOutputPath);
            }

            // Format angles and exposures.
            // Non-rotation modalities send empty angles -- the server will collect
            // a single background at the current position. The exposure is still
            // sent as a starting point for adaptive exposure.
            ModalityHandler handler = ModalityRegistry.getHandler(modality);
            boolean isRotation = handler.getDefaultAngleCount() > 1;
            String angles;
            String exposures;
            if (isRotation) {
                angles = angleExposures.stream()
                        .map(ae -> String.valueOf(ae.ticks()))
                        .collect(java.util.stream.Collectors.joining(",", "(", ")"));
                exposures = angleExposures.stream()
                        .map(ae -> String.valueOf(ae.exposureMs()))
                        .collect(java.util.stream.Collectors.joining(",", "(", ")"));
            } else {
                // No rotation angles -- just send the starting exposure
                angles = "()";
                exposures = angleExposures.isEmpty()
                        ? "(50.0)"
                        : "(" + angleExposures.get(0).exposureMs() + ")";
            }

            logger.info("Starting background acquisition with angles: {}, exposures: {}", angles, exposures);

            // The white balance kept with this profile's backgrounds for this mode, applied
            // before collecting. Without one the operator chooses the scope-wide one or cancels.
            String wbFolder = null;
            if (qupath.ext.qpsc.background.ProfileWhiteBalance.exists(
                    profileFolder, modality, objective, detector, wbMode)) {
                wbFolder = finalOutputPath;
            } else if (!qupath.ext.qpsc.ui.background.ProfileWhiteBalanceGate.confirmForProfile(
                    profileFolder,
                    backgroundProfile,
                    modality,
                    objective,
                    detector,
                    wbMode,
                    "Background collection",
                    false)) {
                logger.info("Background collection canceled: the profile has no white balance");
                return;
            }

            // Call the synchronous background acquisition method.
            // Returns final exposures plus the lamp intensity the server applied.
            MicroscopeSocketClient.BackgroundAcquisitionResult bgResult = socketClient.startBackgroundAcquisition(
                    configFileLocation,
                    finalOutputPath,
                    modality,
                    angles,
                    exposures,
                    wbMode,
                    objective,
                    detector,
                    targetIntensity,
                    effectiveProfileKey,
                    wbFolder,
                    positions);
            Map<Double, Double> finalExposures = bgResult.finalExposures();

            logger.info(
                    "Background acquisition completed: {} final exposures, lamp={}, device={}, profile={}",
                    finalExposures.size(),
                    bgResult.appliedLampIntensity(),
                    bgResult.lampDeviceLabel(),
                    bgResult.resolvedProfileKey());

            // Save background collection defaults using actual exposures from server
            String resolvedProfile =
                    bgResult.resolvedProfileKey() != null ? bgResult.resolvedProfileKey() : effectiveProfileKey;
            saveBackgroundDefaults(
                    finalOutputPath,
                    modality,
                    objective,
                    detector,
                    angleExposures,
                    finalExposures,
                    wbMode,
                    resolvedProfile,
                    profileIllumination,
                    bgResult.appliedLampIntensity(),
                    bgResult.lampDeviceLabel(),
                    exposureMode,
                    backgroundProfile);

            // Record the base folder and enable the modality in the imageprocessing config, so
            // the acquisition workflow resolves this profile's backgrounds under it.
            try {
                updateBackgroundCorrectionConfig(configFileLocation, modality, outputPath);
            } catch (Exception cfgEx) {
                logger.warn("Could not update background_correction config: {}", cfgEx.getMessage());
            }

            // Reload config -- Python server may have written background exposure
            // data to imageprocessing_*.yml during background collection
            try {
                MicroscopeConfigManager.getInstance(configFileLocation).reload(configFileLocation);
                logger.info("Reloaded config after background collection");
            } catch (Exception reloadEx) {
                logger.warn("Could not reload config after background collection: {}", reloadEx.getMessage());
            }
            // Tell the Python server to re-read the YAML too
            try {
                MicroscopeController.getInstance().sendReconfig();
            } catch (Exception reconfigEx) {
                logger.warn("Server config reload failed (non-fatal): {}", reconfigEx.getMessage());
            }

            // Show success notification on UI thread -- report ALL the settings
            // the background was captured at (lamp + exposure + folder), not just
            // a count, so the user can confirm they match what acquisition uses.
            final String summary = "Background profile: " + backgroundProfile + "\n"
                    + buildBackgroundSummary(
                            modality,
                            finalOutputPath,
                            finalExposures,
                            bgResult.appliedLampIntensity(),
                            bgResult.lampDeviceLabel())
                    + positionsLine(bgResult);
            Platform.runLater(() -> Dialogs.showInfoNotification("Background Collection Complete", summary));
            qupath.ext.qpsc.ui.acquisition.AcquisitionWizardDialog.notifyCalibrationChanged();

        } catch (Exception e) {
            logger.error("Background acquisition failed", e);
            Platform.runLater(() -> {
                UserErrors.show(
                        logger,
                        "Background Acquisition Failed",
                        "Failed to acquire background images: " + e.getMessage());
            });
        } finally {
            // Restore live viewer state after background acquisition completes
            try {
                Thread.sleep(300); // Let camera settle
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            MicroscopeController.getInstance().restoreLiveViewState(liveViewState);
        }
    }
    /**
     * Collects one background image per in-use channel for a channel-based
     * (fluorescence) profile. Channels failing the unused-channel rule
     * ({@link Channel#isInUse()}) are skipped. Backgrounds are stored in a
     * profile-keyed folder with a {@code channels:}-shaped settings file.
     */
    private static void executeChannelBackgroundAcquisition(
            MicroscopeSocketClient socketClient,
            String configFileLocation,
            MicroscopeConfigManager configManager,
            String modality,
            String objective,
            String detector,
            String outputPath,
            String profileFolder,
            String backgroundProfile,
            String profileKey,
            Double profileIllumination,
            List<Channel> profileChannels,
            MicroscopeSocketClient.BackgroundPositions positions) {
        try {
            // Apply the unused-channel rule: collect only channels in use.
            List<Channel> inUse =
                    profileChannels.stream().filter(Channel::isInUse).toList();
            if (inUse.isEmpty()) {
                logger.warn("Profile '{}' has no in-use channels; nothing to collect", profileKey);
                Platform.runLater(() -> Dialogs.showWarningNotification(
                        "Background Collection",
                        "Profile '" + profileKey + "' has no in-use channels (all intensities are 0)."));
                return;
            }
            List<String> inUseIds = inUse.stream().map(Channel::id).toList();

            String channelFolder = BackgroundSettingsReader.resolveChannelBackgroundFolder(
                    profileFolder, modality, objective, detector, profileKey);
            java.io.File outDir = new java.io.File(channelFolder);
            if (!outDir.exists() && !outDir.mkdirs()) {
                throw new IOException("Failed to create channel background directory: " + channelFolder);
            }

            logger.info(
                    "Collecting per-channel backgrounds for profile '{}': {} in-use channel(s) {}",
                    profileKey,
                    inUseIds.size(),
                    inUseIds);

            MicroscopeSocketClient.BackgroundAcquisitionResult bgResult =
                    socketClient.startChannelBackgroundAcquisition(
                            configFileLocation,
                            channelFolder,
                            modality,
                            objective,
                            detector,
                            profileKey,
                            inUseIds,
                            positions);

            saveChannelBackgroundDefaults(
                    channelFolder,
                    modality,
                    objective,
                    detector,
                    profileKey,
                    profileIllumination,
                    inUse,
                    bgResult.channelExposures(),
                    bgResult.channelIntensities(),
                    backgroundProfile);

            try {
                updateBackgroundCorrectionConfig(configFileLocation, modality, outputPath);
            } catch (Exception cfgEx) {
                logger.warn("Could not update background_correction config: {}", cfgEx.getMessage());
            }
            try {
                MicroscopeConfigManager.getInstance(configFileLocation).reload(configFileLocation);
                MicroscopeController.getInstance().sendReconfig();
            } catch (Exception reloadEx) {
                logger.warn("Config reload after channel background collection failed: {}", reloadEx.getMessage());
            }

            final String summary = "Background profile: " + backgroundProfile + "\n"
                    + buildChannelBackgroundSummary(
                            profileKey,
                            channelFolder,
                            inUse,
                            bgResult.channelExposures(),
                            bgResult.channelIntensities())
                    + positionsLine(bgResult);
            Platform.runLater(() -> Dialogs.showInfoNotification("Background Collection Complete", summary));
            qupath.ext.qpsc.ui.acquisition.AcquisitionWizardDialog.notifyCalibrationChanged();
        } catch (Exception e) {
            logger.error("Channel background acquisition failed", e);
            Platform.runLater(() -> UserErrors.show(
                    logger,
                    "Background Acquisition Failed",
                    "Failed to acquire per-channel backgrounds: " + e.getMessage()));
        }
    }

    /**
     * Writes the {@code channels:}-shaped {@code background_settings.yml} (v2.0)
     * for a per-channel fluorescence background set.
     */
    private static void saveChannelBackgroundDefaults(
            String outputPath,
            String modality,
            String objective,
            String detector,
            String profileKey,
            Double profileIlluminationIntensity,
            List<Channel> inUseChannels,
            Map<String, Double> channelExposures,
            Map<String, Double> channelIntensities,
            String backgroundProfile)
            throws IOException {

        java.io.File settingsFile = new java.io.File(outputPath, "background_settings.yml");

        DumperOptions options = new DumperOptions();
        options.setIndent(2);
        options.setPrettyFlow(true);
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        Yaml yaml = new Yaml(options);

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        Map<String, Object> yamlData = new LinkedHashMap<>();

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("generated", timestamp);
        metadata.put("version", "2.0");
        metadata.put("description", "QPSC Background Collection Settings - per-channel (fluorescence)");
        yamlData.put("metadata", metadata);

        Map<String, Object> hardware = new LinkedHashMap<>();
        hardware.put("modality", modality);
        hardware.put("objective", objective != null ? objective : "unknown");
        hardware.put("detector", detector != null ? detector : "unknown");
        hardware.put("magnification", extractMagnificationFromObjective(objective));
        yamlData.put("hardware", hardware);

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("key", profileKey);
        if (profileIlluminationIntensity != null) {
            profile.put("illumination_intensity", profileIlluminationIntensity);
        }
        yamlData.put("profile", profile);

        List<Map<String, Object>> channelList = new ArrayList<>();
        for (Channel ch : inUseChannels) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", ch.id());
            entry.put("display_name", ch.displayName());
            Double exp = channelExposures != null ? channelExposures.get(ch.id()) : null;
            entry.put("exposure_ms", exp != null ? exp : ch.defaultExposureMs());
            Double resolvedIntensity = channelIntensity(ch, channelIntensities);
            // A channel with no intensity control (the LC-PolScope states) records none rather
            // than 0, which would read as a channel switched off.
            if (resolvedIntensity != null) {
                entry.put("intensity", resolvedIntensity);
            }
            if (ch.intensityProperty() != null) {
                entry.put("intensity_device", ch.intensityProperty().device());
                entry.put("intensity_property", ch.intensityProperty().property());
            }
            entry.put("image_file", ch.id() + ".tif");
            channelList.add(entry);
        }
        yamlData.put("channels", channelList);

        Map<String, Object> acquisition = new LinkedHashMap<>();
        acquisition.put("wb_mode", "off");
        acquisition.put("channel_count", channelList.size());
        yamlData.put("acquisition", acquisition);

        // Per-channel modalities track illumination per channel; the scalar
        // lamp block does not apply, so record available:false.
        Map<String, Object> lamp = new LinkedHashMap<>();
        lamp.put("available", false);
        yamlData.put("lamp", lamp);

        yamlData.put("context", contextBlock(backgroundProfile, timestamp));

        List<String> notes = new ArrayList<>();
        notes.add("Per-channel background set: one <channelId>.tif per in-use channel.");
        notes.add("Channels with 0 intensity were skipped (unused-channel rule).");
        yamlData.put("notes", notes);

        try (FileWriter writer = new FileWriter(settingsFile, StandardCharsets.UTF_8)) {
            writer.write("# QPSC Background Collection Settings (per-channel)\n");
            writer.write("# Generated: " + timestamp + "\n\n");
            yaml.dump(yamlData, writer);
        }
        logger.info(
                "Channel background settings saved: {} channels -> {}",
                channelList.size(),
                settingsFile.getAbsolutePath());
    }

    /**
     * Data class for background collection parameters.
     */
    public record BackgroundCollectionResult(
            String modality,
            String objective,
            String detector,
            List<AngleExposure> angleExposures,
            String outputPath,
            boolean usePerAngleWhiteBalance,
            String wbMode,
            double targetIntensity,
            String profileKey,
            String exposureMode,
            String backgroundProfile,
            MicroscopeSocketClient.BackgroundPositions positions) {}

    /**
     * Records the background base folder and enables the modality in the imageprocessing YAML
     * ({@code background_correction.base_folder}, {@code background_correction.<modality>.enabled}),
     * so later acquisitions resolve the collected set under the active background profile.
     *
     * <p>The reader ({@code MicroscopeConfigManager.getBackgroundBaseFolder} and
     * {@code getBackgroundCorrectionEntry}) looks in {@code imageprocessing_{microscope}.yml}, so this
     * writer targets that file -- NOT the modalities section of the main config.
     *
     * @param configPath Path to the main microscope config YAML (used to derive
     *                   the imageprocessing file path)
     * @param modality The modality name (e.g., "Brightfield")
     * @param baseFolder The background base folder (the profiles live under it)
     */
    /**
     * Records the background base folder in the imageprocessing YAML without touching any
     * modality's enabled flag (the Background Profiles dialog's "Choose..." button).
     */
    public static void setBackgroundBaseFolder(String configPath, String baseFolder) {
        updateBackgroundCorrectionConfig(configPath, null, baseFolder);
        try {
            MicroscopeConfigManager.getInstance(configPath).reload(configPath);
        } catch (Exception e) {
            logger.warn("Could not reload the config after setting the background folder: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void updateBackgroundCorrectionConfig(String configPath, String modality, String baseFolder) {
        try {
            java.io.File mainConfigFile = new java.io.File(configPath);
            if (!mainConfigFile.exists()) {
                logger.warn("Config file not found for BG correction update: {}", configPath);
                return;
            }

            // Derive imageprocessing_{microscope}.yml in the same directory.
            // Filename pattern: config_OWS3.yml -> OWS3 -> imageprocessing_OWS3.yml
            String mainName = mainConfigFile.getName();
            String microscopeName;
            if (mainName.startsWith("config_") && mainName.endsWith(".yml")) {
                microscopeName = mainName.substring("config_".length(), mainName.length() - ".yml".length());
            } else if (mainName.endsWith(".yml")) {
                microscopeName = mainName.substring(0, mainName.length() - ".yml".length());
            } else {
                microscopeName = mainName;
            }
            java.io.File imgprocFile =
                    new java.io.File(mainConfigFile.getParentFile(), "imageprocessing_" + microscopeName + ".yml");

            Yaml yaml = new Yaml();
            Map<String, Object> imgproc;
            if (imgprocFile.exists()) {
                try (FileReader reader = new FileReader(imgprocFile, java.nio.charset.StandardCharsets.UTF_8)) {
                    imgproc = yaml.load(reader);
                }
                if (imgproc == null) {
                    imgproc = new LinkedHashMap<>();
                }
            } else {
                imgproc = new LinkedHashMap<>();
            }

            Map<String, Object> bgCorrection = (Map<String, Object>) imgproc.get("background_correction");
            if (bgCorrection == null) {
                bgCorrection = new LinkedHashMap<>();
                imgproc.put("background_correction", bgCorrection);
            }

            // Normalize path separators to forward slashes for cross-platform YAML
            String normalizedFolder = baseFolder.replace('\\', '/');
            bgCorrection.put("base_folder", normalizedFolder);

            if (modality != null) {
                Map<String, Object> modalityBg = (Map<String, Object>) bgCorrection.get(modality);
                if (modalityBg == null) {
                    modalityBg = new LinkedHashMap<>();
                    bgCorrection.put(modality, modalityBg);
                }
                modalityBg.put("enabled", true);
                if (!modalityBg.containsKey("method")) {
                    modalityBg.put("method", "divide");
                }
                // The folder is scope-wide now; a per-modality copy from before profiles is not read.
                modalityBg.remove("base_folder");
            }

            DumperOptions options = new DumperOptions();
            options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
            options.setPrettyFlow(true);
            Yaml dumper = new Yaml(options);
            try (FileWriter writer = new FileWriter(imgprocFile, java.nio.charset.StandardCharsets.UTF_8)) {
                dumper.dump(imgproc, writer);
            }

            logger.info(
                    "Updated background_correction in {}: base_folder={}{}",
                    imgprocFile.getName(),
                    normalizedFolder,
                    modality == null ? "" : ", " + modality + ".enabled=true");
        } catch (Exception e) {
            logger.error("Failed to update background_correction config: {}", e.getMessage());
        }
    }

    /**
     * The {@code context} block of a {@code background_settings.yml}: the setup the set was
     * collected under. The profile is what the set is filed by; the insert, slide placement and
     * stage position are recorded when known so a later reader can tell what the background was
     * taken on. Nothing here is required by the readers.
     */
    private static Map<String, Object> contextBlock(String backgroundProfile, String timestamp) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("profile", backgroundProfile);
        String insert = BackgroundProfiles.currentInsert();
        if (insert != null) {
            context.put("insert", insert);
        }
        String insertion = BackgroundProfiles.currentSlideInsertion();
        if (insertion != null) {
            context.put("slide_insertion", insertion);
        }
        try {
            double[] xy = MicroscopeController.getInstance().getStagePositionXY();
            context.put("stage_xy_um", List.of(xy[0], xy[1]));
            context.put("stage_z_um", MicroscopeController.getInstance().getStagePositionZ());
        } catch (Exception e) {
            logger.debug("Stage position not recorded with the background: {}", e.toString());
        }
        context.put("collected_at", timestamp);
        return context;
    }

    /**
     * @param objective The objective ID used
     * @param detector The detector ID used
     * @param angleExposures The angle-exposure pairs originally requested (may differ from actual)
     * @param finalExposures The final exposures actually used by Python server (from adaptive exposure)
     * @throws IOException if file writing fails
     */
    /** "\nCombined from 5 of 5 positions" for a consensus background, logged; "" otherwise. */
    private static String positionsLine(MicroscopeSocketClient.BackgroundAcquisitionResult result) {
        if (result.positionsSummary() == null) {
            return "";
        }
        logger.info("Background: {}", result.positionsSummary());
        return "\n" + result.positionsSummary();
    }

    private static void saveBackgroundDefaults(
            String outputPath,
            String modality,
            String objective,
            String detector,
            List<AngleExposure> angleExposures,
            Map<Double, Double> finalExposures,
            String wbMode,
            String profileKey,
            Double profileIlluminationIntensity,
            Double appliedLampIntensity,
            String lampDeviceLabel,
            String exposureMode,
            String backgroundProfile)
            throws IOException {

        java.io.File settingsFile = new java.io.File(outputPath, "background_settings.yml");

        logger.info("Saving background collection settings to: {}", settingsFile.getAbsolutePath());

        DumperOptions options = new DumperOptions();
        options.setIndent(2);
        options.setPrettyFlow(true);
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        Yaml yaml = new Yaml(options);

        // Load existing angle data if file exists
        Map<Double, Double> existingAngleExposureMap = new LinkedHashMap<>();
        if (settingsFile.exists()) {
            try (FileReader reader = new FileReader(settingsFile, StandardCharsets.UTF_8)) {
                Map<String, Object> existingData = yaml.load(reader);

                // Try to load from angle_exposures list (the format readers expect)
                if (existingData != null && existingData.containsKey("angle_exposures")) {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Double>> existingList =
                            (List<Map<String, Double>>) existingData.get("angle_exposures");
                    for (Map<String, Double> pair : existingList) {
                        existingAngleExposureMap.put(pair.get("angle"), pair.get("exposure"));
                    }
                    logger.info("Loaded {} existing angle-exposure pairs", existingAngleExposureMap.size());
                }
            } catch (Exception e) {
                logger.warn("Could not load existing settings, creating new file", e);
            }
        }

        // Add/update with new angles using FINAL exposures from server
        // Priority: Use finalExposures from Python (adaptive exposure)
        // Fallback: Use angleExposures if server didn't return exposures (old version)
        if (finalExposures != null && !finalExposures.isEmpty()) {
            logger.info("Using {} final exposures from Python server", finalExposures.size());
            existingAngleExposureMap.putAll(finalExposures);
        } else {
            logger.warn("No final exposures from server, using requested exposures (old server version?)");
            for (AngleExposure ae : angleExposures) {
                existingAngleExposureMap.put(ae.ticks(), ae.exposureMs());
            }
        }

        // Build YAML in the expected format
        Map<String, Object> yamlData = new LinkedHashMap<>();
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);

        // Metadata
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("generated", timestamp);
        metadata.put("version", "2.0");
        metadata.put(
                "description",
                "QPSC Background Collection Settings - Contains settings used for background image acquisition");
        yamlData.put("metadata", metadata);

        // Hardware
        Map<String, Object> hardware = new LinkedHashMap<>();
        hardware.put("modality", modality);
        hardware.put("objective", objective != null ? objective : "unknown");
        hardware.put("detector", detector != null ? detector : "unknown");
        hardware.put("magnification", extractMagnificationFromObjective(objective));
        yamlData.put("hardware", hardware);

        // Profile: the acquisition profile this collection was keyed to.
        if (profileKey != null && !profileKey.isBlank()) {
            Map<String, Object> profile = new LinkedHashMap<>();
            profile.put("key", profileKey);
            if (profileIlluminationIntensity != null) {
                profile.put("illumination_intensity", profileIlluminationIntensity);
            }
            // Flag Mode C (Override): the saved exposure was driven by an
            // adaptive target rather than the profile's nominal value, so
            // downstream code can warn or de-trust the profile-implied exposure.
            if (PersistentPreferences.BG_EXPOSURE_MODE_OVERRIDE.equalsIgnoreCase(exposureMode)) {
                profile.put("exposure_overridden", true);
            }
            yamlData.put("profile", profile);
        }

        // Lamp: what the illumination device actually did. A scope with no
        // adjustable lamp records {available: false}; the acquisition-time
        // consistency check skips lamp validation entirely in that case.
        Map<String, Object> lamp = new LinkedHashMap<>();
        if (appliedLampIntensity != null) {
            lamp.put("available", true);
            lamp.put("applied_intensity", appliedLampIntensity);
            if (lampDeviceLabel != null && !lampDeviceLabel.isBlank()) {
                lamp.put("device_label", lampDeviceLabel);
            }
        } else {
            lamp.put("available", false);
        }
        yamlData.put("lamp", lamp);

        // Create sorted lists from the merged data
        List<Map<String, Double>> angleExposureList = new ArrayList<>();
        List<Double> angles = new ArrayList<>();
        List<Double> exposures = new ArrayList<>();

        // Sort by angle for consistent output
        List<Double> sortedAngles = new ArrayList<>(existingAngleExposureMap.keySet());
        sortedAngles.sort(Double::compare);

        for (Double angle : sortedAngles) {
            Double exposure = existingAngleExposureMap.get(angle);

            angles.add(angle);
            exposures.add(exposure);

            Map<String, Double> pair = new LinkedHashMap<>();
            pair.put("angle", angle);
            pair.put("exposure", exposure);
            angleExposureList.add(pair);
        }

        // Acquisition summary - flat structure that readers expect
        Map<String, Object> acquisition = new LinkedHashMap<>();
        acquisition.put("total_angles", angles.size());
        acquisition.put("angles_degrees", angles);
        acquisition.put("exposures_ms", exposures);
        if (wbMode != null) {
            acquisition.put("wb_mode", wbMode);
        }
        yamlData.put("acquisition", acquisition);

        // The main angle_exposures list - this is what readers look for
        yamlData.put("angle_exposures", angleExposureList);

        yamlData.put("context", contextBlock(backgroundProfile, timestamp));

        // Notes
        List<String> notes = new ArrayList<>();
        notes.add("Use these exact settings for background correction to work properly");
        notes.add("If exposure times are changed, new background images must be acquired");
        notes.add("This file should be included when sharing background image sets");
        notes.add("Images are saved as: <angle>.tif (e.g., 0.0.tif, 90.0.tif)");
        yamlData.put("notes", notes);

        // Write YAML file
        try (FileWriter writer = new FileWriter(settingsFile, StandardCharsets.UTF_8)) {
            writer.write("# QPSC Background Collection Settings\n");
            writer.write("# Generated: " + timestamp + "\n");
            writer.write("# Keep this file with the background images for reference\n\n");

            yaml.dump(yamlData, writer);
        }

        logger.info("Background collection settings saved successfully with {} angles: {}", angles.size(), angles);
    }

    /**
     * Builds a human-readable summary of the settings a (non-channel) background
     * was captured at -- count, lamp device + intensity, final exposure(s), and the
     * folder the images landed in. Used by the completion notification so every
     * background reports all the relevant levers for its modality, not just a count.
     */
    private static String buildBackgroundSummary(
            String modality,
            String folder,
            Map<Double, Double> finalExposures,
            Double lampIntensity,
            String lampDeviceLabel) {
        StringBuilder sb = new StringBuilder();
        int n = finalExposures != null ? finalExposures.size() : 0;
        sb.append(String.format("Acquired %d background image%s for %s.", n, n == 1 ? "" : "s", modality));
        if (lampIntensity != null) {
            String label = (lampDeviceLabel != null && !lampDeviceLabel.isBlank()) ? lampDeviceLabel : "Lamp";
            sb.append("\n").append(label).append(": ").append(MinorFunctions.formatOneDecimal(lampIntensity));
        }
        if (finalExposures != null && !finalExposures.isEmpty()) {
            if (finalExposures.size() == 1) {
                sb.append("\nExposure: ")
                        .append(MinorFunctions.formatOneDecimal(
                                finalExposures.values().iterator().next()))
                        .append(" ms");
            } else {
                sb.append("\nExposures (ms):");
                finalExposures.entrySet().stream()
                        .sorted(Map.Entry.comparingByKey())
                        .forEach(e -> sb.append("\n  ")
                                .append(MinorFunctions.formatOneDecimal(e.getKey()))
                                .append(" deg: ")
                                .append(MinorFunctions.formatOneDecimal(e.getValue())));
            }
        }
        if (folder != null && !folder.isBlank()) {
            sb.append("\nSaved to: ").append(folder);
        }
        return sb.toString();
    }

    /**
     * Builds a per-channel settings summary (exposure + intensity) for the
     * fluorescence background completion notification.
     */
    /**
     * The intensity a channel's background was taken at: the server's reported value, else the
     * channel's configured one, or null for a channel with no intensity control.
     */
    static Double channelIntensity(Channel ch, Map<String, Double> channelIntensities) {
        Double reported = channelIntensities != null ? channelIntensities.get(ch.id()) : null;
        if (reported != null) {
            return reported;
        }
        double configured = ch.currentIntensityValue();
        return Double.isNaN(configured) ? null : configured;
    }

    static String buildChannelBackgroundSummary(
            String profileKey,
            String folder,
            List<Channel> inUseChannels,
            Map<String, Double> channelExposures,
            Map<String, Double> channelIntensities) {
        StringBuilder sb = new StringBuilder();
        int n = inUseChannels != null ? inUseChannels.size() : 0;
        sb.append(String.format(
                "Collected %d per-channel background%s for profile %s.", n, n == 1 ? "" : "s", profileKey));
        if (inUseChannels != null) {
            for (Channel ch : inUseChannels) {
                Double exp = channelExposures != null ? channelExposures.get(ch.id()) : null;
                double resolvedExp = exp != null ? exp : ch.defaultExposureMs();
                Double resolvedIntensity = channelIntensity(ch, channelIntensities);
                sb.append("\n  ")
                        .append(ch.displayName())
                        .append(": ")
                        .append(MinorFunctions.formatOneDecimal(resolvedExp))
                        .append(" ms");
                if (resolvedIntensity != null) {
                    sb.append(", intensity ").append(MinorFunctions.formatOneDecimal(resolvedIntensity));
                }
            }
        }
        if (folder != null && !folder.isBlank()) {
            sb.append("\nSaved to: ").append(folder);
        }
        return sb.toString();
    }

    /**
     * Extract magnification from objective identifier.
     * Examples:
     * - "LOCI_OBJECTIVE_OLYMPUS_10X_001" -> "10x"
     * - "LOCI_OBJECTIVE_OLYMPUS_20X_POL_001" -> "20x"
     * - "LOCI_OBJECTIVE_OLYMPUS_40X_POL_001" -> "40x"
     */
    private static String extractMagnificationFromObjective(String objective) {
        if (objective == null) return "unknown";

        // Look for pattern like "10X", "20X", "40X"
        java.util.regex.Pattern pattern =
                java.util.regex.Pattern.compile("(\\d+)X", java.util.regex.Pattern.CASE_INSENSITIVE);
        java.util.regex.Matcher matcher = pattern.matcher(objective);

        if (matcher.find()) {
            return matcher.group(1).toLowerCase(Locale.ROOT) + "x"; // "20X" -> "20x"
        }

        // Fallback: return "unknown" if pattern not found
        return "unknown";
    }
}
