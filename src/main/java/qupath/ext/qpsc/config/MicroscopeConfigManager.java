package qupath.ext.qpsc.config;

import com.google.gson.GsonBuilder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.Yaml;
import qupath.ext.qpsc.background.BackgroundProfiles;
import qupath.ext.qpsc.background.ProfileWhiteBalance;
import qupath.ext.qpsc.model.Channel;
import qupath.ext.qpsc.model.PresetRef;
import qupath.ext.qpsc.model.PropertyRef;
import qupath.ext.qpsc.model.PropertyWrite;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;

/**
 * MicroscopeConfigManager
 *
 * <p>Singleton for loading and querying your microscope YAML configuration:
 *   - Parses nested YAML into a {@code Map<String,Object>}.
 *   - Offers type safe getters (getDouble, getSection, getList, etc.).
 *   - Validates required keys and reports missing paths.
 *   - Supports new acquisition profile format with defaults and specific profiles
 */
public class MicroscopeConfigManager {
    private static final Logger logger = LoggerFactory.getLogger(MicroscopeConfigManager.class);

    // Singleton instance
    private static MicroscopeConfigManager instance;

    // Primary config data loaded from the chosen microscope YAML.
    // Volatile for thread-safe atomic swap during reload().
    private volatile Map<String, Object> configData;

    // Shared LOCI resource data loaded from resources_LOCI.yml
    private volatile Map<String, Object> resourceData;
    private volatile Map<String, String> lociSectionMap;
    private volatile String configPath;

    // External autofocus settings loaded from autofocus_{microscope}.yml
    // Maps objective ID -> autofocus parameters map
    private volatile Map<String, Map<String, Object>> autofocusData;

    // External imageprocessing settings loaded from imageprocessing_{microscope}.yml
    // Contains imaging_profiles and background_correction settings
    private volatile Map<String, Object> imageprocessingData;

    // Optional sidecar with calibrated parfocality offsets, loaded from
    // parfocality_{microscope}.yml in the same directory as the main config.
    // When present, sidecar values override profile.parfocal_offset_um declared
    // inline in the main YAML. Empty map when the sidecar is absent.
    private volatile Map<String, Object> parfocalityData;

    // One-shot WARN guard for missing mm_stage_devices: block. Volatile so concurrent
    // callers don't all log -- a single warn per config load is enough.
    private volatile boolean warnedNoMmStageDevices = false;

    /**
     * Private constructor: loads microscope YAML, shared LOCI resources, external autofocus settings, and imageprocessing settings.
     *
     * @param configPath Filesystem path to the microscope YAML configuration file.
     */
    /** Empty-state constructor for when no config path is set yet. */
    private MicroscopeConfigManager() {
        this.configPath = null;
        this.configData = Collections.emptyMap();
        this.resourceData = Collections.emptyMap();
        this.autofocusData = Collections.emptyMap();
        this.imageprocessingData = Collections.emptyMap();
        this.parfocalityData = Collections.emptyMap();
        this.lociSectionMap = Collections.emptyMap();
    }

    private MicroscopeConfigManager(String configPath) {
        this.configPath = configPath;
        Map<String, Object> raw = loadConfig(configPath);
        // One-shot migration of pre-v3 configs (stage.streaming_af missing).
        // Mutates the map in place + writes the migrated YAML to disk, so it runs on the
        // values read from disk, before the camera overlay.
        migrateStreamingAfIfNeeded(configPath, raw);
        this.configData = DetectorOverlay.apply(raw, overlayDetector(raw));
        String resPath = computeResourcePath(configPath);
        this.resourceData = loadConfig(resPath);

        // Load external autofocus settings if available
        this.autofocusData = loadAutofocusConfig(configPath);

        // Load external imageprocessing settings if available
        this.imageprocessingData = loadImageprocessingConfig(configPath);

        // Load parfocality calibration sidecar if available
        this.parfocalityData = loadParfocalityConfig(configPath);

        // Dynamically build field-to-section map from the top-level of resources_LOCI.yml
        this.lociSectionMap = new HashMap<>();
        for (String section : resourceData.keySet()) {
            if (section.startsWith("ID_") || section.startsWith("id_")) {
                String field = section.substring(3) // remove "id_"
                        .replaceAll("_", "") // e.g. "OBJECTIVE_LENS" -> "OBJECTIVELENS"
                        .toLowerCase(Locale.ROOT); // "OBJECTIVELENS" -> "objectivelens"
                lociSectionMap.put(field, section);
            }
        }
        if (lociSectionMap.isEmpty()) logger.warn("No LOCI sections found in shared resources!");
    }

    /**
     * Initializes and returns the singleton instance. Must be called first with the path to the microscope YAML.
     *
     * @param configPath Path to the microscope YAML file.
     * @return Shared MicroscopeConfigManager instance.
     */
    public static synchronized MicroscopeConfigManager getInstance(String configPath) {
        if (configPath == null || configPath.isBlank()) {
            if (instance != null) {
                return instance;
            }
            logger.warn("No microscope config path set -- configure it in "
                    + "Edit > Preferences > QuPath SCope > Microscope Config File");
            // Create an empty-state instance so callers don't NPE
            instance = new MicroscopeConfigManager();
            return instance;
        }
        if (instance == null || (instance.configPath == null || instance.configPath.isBlank())) {
            instance = new MicroscopeConfigManager(configPath);
            watchActiveDetector();
        } else if (!configPath.equals(instance.configPath)) {
            logger.info("Config path changed from {} to {} -- reloading", instance.configPath, configPath);
            instance.reload(configPath);
        }
        return instance;
    }

    /**
     * Returns the existing singleton instance, or null if not yet initialized.
     * Use this when you need the config manager but don't have a config path
     * (e.g., for copying configs to a project after setup is complete).
     *
     * @return the existing instance, or null
     */
    public static synchronized MicroscopeConfigManager getInstanceIfAvailable() {
        return instance;
    }

    /**
     * The loaded config, or the one the preference names if none is loaded yet.
     *
     * @return the config manager, or null if none is loaded and the preference is empty
     */
    public static synchronized MicroscopeConfigManager current() {
        if (instance == null) {
            String path = QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (path != null && !path.isBlank()) {
                return getInstance(path);
            }
        }
        return instance;
    }

    /**
     * Whether the currently loaded config is the bundled "Offline / Analysis"
     * placeholder microscope (marked with {@code microscope.placeholder: true}).
     *
     * <p>QPSC auto-installs this placeholder on a fresh install so the extension
     * runs cleanly with no microscope and no command server. When true, callers
     * (notably the menu builder) run in analysis-only mode: PPM analysis and
     * project utilities stay available while hardware/acquisition workflows are
     * disabled. Keyed on the {@code placeholder} flag rather than the name so a
     * renamed scope cannot accidentally flip the behavior. Missing or false
     * flag means a real scope.
     *
     * @return true only when the active config explicitly declares
     *         {@code microscope.placeholder: true}
     */
    public boolean isOfflineScope() {
        return Boolean.TRUE.equals(getBoolean("microscope", "placeholder"));
    }

    /**
     * Whether the currently loaded config is the bundled demo microscope (marked with
     * {@code microscope.demo: true}), the simulated scope behind
     * <em>Connect to a Demo Microscope...</em>. Unlike the offline placeholder, the demo is
     * a complete acquisition-capable config; the flag only lets the UI say what it is
     * driving. Missing or false flag means a real scope.
     *
     * @return true only when the active config explicitly declares {@code microscope.demo: true}
     */
    public boolean isDemoScope() {
        return Boolean.TRUE.equals(getBoolean("microscope", "demo"));
    }

    /**
     * Build a NON-singleton config manager pointing at {@code configPath}.
     *
     * <p>Use this for cross-scope lookups (e.g. back-propagation needs the FOV
     * for a sub-acquisition that was captured on a different microscope than
     * the one currently active). The result does not affect or replace the
     * singleton {@link #getInstance(String)}.
     *
     * @param configPath path to the microscope YAML
     * @return a fresh, detached config manager, or null if the file is missing
     */
    public static MicroscopeConfigManager createDetached(String configPath) {
        if (configPath == null || configPath.isBlank()) return null;
        if (!new java.io.File(configPath).exists()) return null;
        return new MicroscopeConfigManager(configPath);
    }

    /**
     * Retrieves an unmodifiable view of the entire configuration map currently loaded
     * from the microscope-specific YAML file.
     *
     * <p>This method provides a convenient way to inspect the entire loaded configuration,
     * which can be helpful for debugging or validation purposes.</p>
     *
     * @return An unmodifiable Map containing the full configuration data.
     */
    public Map<String, Object> getAllConfig() {
        return Collections.unmodifiableMap(configData);
    }

    /**
     * Reloads from the singleton's current {@link #configPath}. Atomic against
     * {@link #getInstance(String)} and {@link #reload(String)} since all three
     * are synchronized on the same monitor -- callers that need "refresh from
     * disk in place" should use this rather than {@code reload(getConfigPath())}
     * which has a read-then-act window.
     */
    public synchronized void reload() {
        if (configPath == null || configPath.isBlank()) {
            logger.warn("reload() called on uninitialized singleton; nothing to reload");
            return;
        }
        reload(configPath);
    }

    /**
     * Reloads the microscope YAML, shared LOCI resources, external autofocus settings, and imageprocessing settings.
     *
     * @param configPath Path to the microscope YAML file.
     */
    public synchronized void reload(String configPath) {
        // Atomic swap: build new maps first, then assign all at once.
        // This prevents a race where a reader sees an empty map between
        // clear() and putAll() on a concurrent thread.
        Map<String, Object> raw = loadConfig(configPath);
        // Migrate before any reader sees the new config (idempotent on
        // already-migrated v3 files), and before the camera overlay.
        migrateStreamingAfIfNeeded(configPath, raw);
        Map<String, Object> newConfig = DetectorOverlay.apply(raw, overlayDetector(raw));
        String resPath = computeResourcePath(configPath);
        Map<String, Object> newResources = loadConfig(resPath);
        Map<String, Map<String, Object>> newAutofocus = loadAutofocusConfig(configPath);
        Map<String, Object> newImgproc = loadImageprocessingConfig(configPath);
        Map<String, Object> newParfocality = loadParfocalityConfig(configPath);

        this.configData = newConfig;
        this.resourceData = newResources;
        this.autofocusData = newAutofocus;
        this.imageprocessingData = newImgproc;
        this.parfocalityData = newParfocality;
        this.configPath = configPath;

        // Rebuild lociSectionMap from new resources
        Map<String, String> newSectionMap = new HashMap<>();
        for (String section : newResources.keySet()) {
            if (section.startsWith("ID_") || section.startsWith("id_")) {
                String field = section.substring(3).replaceAll("_", "").toLowerCase(Locale.ROOT);
                newSectionMap.put(field, section);
            }
        }
        this.lociSectionMap = newSectionMap;

        logger.debug("Reloaded all config data from: {}", configPath);
    }

    /**
     * The camera whose {@code per_detector} values apply: the only one the config declares, or,
     * when it declares several, the one recorded as in use ({@code LastDetector}, which
     * {@code ActiveDetectorSync} sets from the server's camera on connect). Null when that is
     * not known yet; the shared values then stand.
     */
    static String overlayDetector(Map<String, Object> rawConfig) {
        List<String> declared = new ArrayList<>();
        if (rawConfig != null
                && rawConfig.get("hardware") instanceof Map<?, ?> hw
                && hw.get("detectors") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof String id) {
                    declared.add(id);
                }
            }
        }
        if (declared.size() == 1) {
            return declared.get(0);
        }
        try {
            String last = qupath.ext.qpsc.preferences.PersistentPreferences.getLastDetector();
            if (last != null && declared.contains(last)) {
                return last;
            }
        } catch (RuntimeException | LinkageError e) {
            logger.debug("No recorded detector for the config overlay: {}", e.getMessage());
        }
        return null;
    }

    /**
     * Re-resolves the config when the camera in use changes, so per-camera values follow it.
     * Registered once, on the first config load.
     */
    private static void watchActiveDetector() {
        if (!detectorWatchRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            qupath.ext.qpsc.preferences.PersistentPreferences.lastDetectorProperty()
                    .addListener((obs, oldV, newV) -> {
                        MicroscopeConfigManager current = instance;
                        if (current != null && current.configPath != null && !Objects.equals(oldV, newV)) {
                            logger.info("Camera in use is now '{}'; re-reading the config for its values", newV);
                            current.reload();
                        }
                    });
        } catch (RuntimeException | LinkageError e) {
            logger.debug("Could not watch the detector preference: {}", e.getMessage());
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean detectorWatchRegistered =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Retrieves a section from the resources file directly.
     * This bypasses the normal config lookup and goes straight to resources.
     *
     * @param sectionName The top-level section name in resources (e.g., "id_detector")
     * @return Map containing the section data, or null if not found
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getResourceSection(String sectionName) {
        Object section = resourceData.get(sectionName);
        return (section instanceof Map<?, ?>) ? (Map<String, Object>) section : null;
    }

    /**
     * Get the merged id_detector section: config-local entries override resources.
     *
     * <p>The setup wizard writes detector definitions directly into the microscope
     * config file (id_detector section), so these may not exist in resources_LOCI.yml.
     * This method merges both sources, preferring config-local definitions.
     *
     * @return Merged map of detector ID to config, or empty map if none found
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getMergedDetectorSection() {
        Map<String, Object> merged = new java.util.HashMap<>();

        // Start with resources (shared across microscopes)
        Object resSection = resourceData.get("id_detector");
        if (resSection instanceof Map<?, ?>) {
            merged.putAll((Map<String, Object>) resSection);
        }

        // Override with config-local id_detector (from setup wizard or manual edit)
        Object localSection = configData.get("id_detector");
        if (localSection instanceof Map<?, ?>) {
            merged.putAll((Map<String, Object>) localSection);
        }

        return merged;
    }

    /**
     * Computes the path to the shared LOCI resources file based on the microscope config path.
     * For example, transforms ".../microscopes/config_PPM.yml" -> ".../resources_LOCI.yml".
     *
     * @param configPath Path to the microscope YAML file.
     * @return Path to resources_LOCI.yml.
     */
    private static String computeResourcePath(String configPath) {
        Path cfg = Paths.get(configPath);
        // Get the parent folder of the config file
        Path baseDir = cfg.getParent();
        // Append "resources/resources_LOCI.yml"
        Path resourcePath =
                baseDir.resolve("resources").resolve("resources_LOCI.yml").toAbsolutePath();

        File resourceFile = resourcePath.toFile();
        if (!resourceFile.exists()) {
            Logger logger = LoggerFactory.getLogger(MicroscopeConfigManager.class);
            logger.warn("Could not find shared LOCI resource file at: {}", resourcePath);
            // Optionally, throw an error if this file is required:
            // throw new FileNotFoundException("Shared LOCI resource file not found: " + resourcePath);
        }
        return resourcePath.toString();
    }

    /**
     * Loads a YAML file into a Map.
     *
     * @param path Filesystem path to the YAML file.
     * @return Map of YAML data, or empty map on error.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadConfig(String path) {
        Yaml yaml = new Yaml();
        try (InputStream in = new FileInputStream(path)) {
            Object loaded = yaml.load(in);
            if (loaded instanceof Map) {
                return new LinkedHashMap<>((Map<String, Object>) loaded);
            } else {
                logger.error("YAML root is not a map: {}", path);
            }
        } catch (FileNotFoundException e) {
            logger.error("YAML file not found: {}", path, e);
        } catch (Exception e) {
            logger.error("Error parsing YAML: {}", path, e);
        }
        return new LinkedHashMap<>();
    }

    /**
     * One-shot auto-migration: write legacy streaming-AF defaults into a
     * pre-v3 config that lacks the {@code stage.streaming_af} block.
     *
     * <p>Mutates {@code configData} in place and persists the migrated
     * YAML back to disk. Idempotent on already-migrated configs.
     *
     * <p>Defaults match the constants hardcoded in
     * {@code streaming_focus.py} (Prior 1-100% scale, 11.5 um/s slow
     * speed). They are correct for PPM and wrong for any other vendor;
     * a one-time JavaFX dialog (gated by the
     * {@code streamingAfMigrationAcknowledged} preference) directs the
     * user to "Re-probe Stage AF" to verify.
     *
     * @return true if migration was applied (new keys written + file
     *         persisted), false if the block was already present.
     */
    @SuppressWarnings("unchecked")
    private static boolean migrateStreamingAfIfNeeded(String configPath, Map<String, Object> configData) {
        if (configData == null || configData.isEmpty()) {
            return false;
        }
        Object stageObj = configData.get("stage");
        if (!(stageObj instanceof Map)) {
            // No stage block at all -- a deeper config problem; let
            // validation flag it. Don't try to migrate.
            return false;
        }
        Map<String, Object> stage = (Map<String, Object>) stageObj;
        Object saObj = stage.get("streaming_af");
        Map<String, Object> sa = (saObj instanceof Map) ? (Map<String, Object>) saObj : null;

        boolean missing = (sa == null);
        boolean incomplete = sa != null
                && (!sa.containsKey("enabled")
                        || !sa.containsKey("slow_speed_value")
                        || !sa.containsKey("slow_speed_um_per_s")
                        || !sa.containsKey("normal_speed_value"));
        if (!missing && !incomplete) {
            return false;
        }

        Map<String, Object> defaults = new LinkedHashMap<>();
        if (sa != null) defaults.putAll(sa);
        defaults.putIfAbsent("enabled", true);
        defaults.putIfAbsent("speed_property", null);
        defaults.putIfAbsent("slow_speed_value", "1");
        defaults.putIfAbsent("slow_speed_um_per_s", 11.5);
        defaults.putIfAbsent("normal_speed_value", "100");
        stage.put("streaming_af", defaults);

        try {
            Yaml yaml = new Yaml();
            try (Writer w = new FileWriter(configPath, StandardCharsets.UTF_8)) {
                yaml.dump(configData, w);
            }
            logger.warn(
                    "[CONFIG] auto-migrated {}: added stage.streaming_af with legacy "
                            + "defaults. Run 'Re-probe Stage AF' from the QuPath SCope menu to verify "
                            + "these values match your hardware.",
                    configPath);
            notifyStreamingAfMigrationOnce();
        } catch (Exception e) {
            logger.error("Failed to persist streaming_af auto-migration to {}: {}", configPath, e.toString());
        }
        return true;
    }

    /**
     * Fire a one-time JavaFX info dialog announcing the auto-migration.
     * Gated by a persistent preference so the dialog only appears once.
     * No-ops cleanly when JavaFX isn't ready (e.g., headless tests).
     */
    private static void notifyStreamingAfMigrationOnce() {
        try {
            if (qupath.ext.qpsc.preferences.QPPreferenceDialog.getStreamingAfMigrationAcknowledged()) {
                return;
            }
        } catch (Throwable t) {
            return;
        }
        try {
            javafx.application.Platform.runLater(() -> {
                try {
                    javafx.scene.control.Alert a =
                            new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
                    a.setTitle("Streaming AF migration");
                    a.setHeaderText("Microscope config updated to schema v3.");
                    a.setContentText("Legacy streaming-autofocus defaults (Prior 1-100% scale, "
                            + "11.5 um/s slow speed) were written into your config. They "
                            + "are correct for PPM and likely wrong for other stages.\n\n"
                            + "Run 'Re-probe Stage AF' from the QuPath SCope menu to "
                            + "calibrate for your hardware.");
                    qupath.ext.qpsc.ui.DialogOwner.own(a);
                    a.showAndWait();
                } catch (Throwable inner) {
                    logger.debug("notifyStreamingAfMigrationOnce alert failed: {}", inner.toString());
                }
            });
            qupath.ext.qpsc.preferences.QPPreferenceDialog.setStreamingAfMigrationAcknowledged(true);
        } catch (Throwable t) {
            logger.debug("notifyStreamingAfMigrationOnce skipped ({})", t.toString());
        }
    }

    /**
     * Loads external autofocus configuration from autofocus_{microscope}.yml file.
     * This file contains per-objective autofocus parameters separate from the main config.
     *
     * @param configPath Path to the main microscope YAML file
     * @return Map of objective ID -> autofocus parameters, or empty map if file doesn't exist
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> loadAutofocusConfig(String configPath) {
        Map<String, Map<String, Object>> autofocusMap = new LinkedHashMap<>();

        try {
            File configFile = new File(configPath);
            if (!configFile.exists()) {
                logger.debug("Config file not found for autofocus lookup: {}", configPath);
                return autofocusMap;
            }

            // Extract microscope name from config filename (e.g., "config_PPM.yml" -> "PPM")
            String microscopeName = extractMicroscopeName(configFile.getName());

            // Construct autofocus config path in same directory
            File configDir = configFile.getParentFile();
            File autofocusFile = new File(configDir, "autofocus_" + microscopeName + ".yml");

            if (!autofocusFile.exists()) {
                logger.info("No external autofocus config file found: {}", autofocusFile.getAbsolutePath());
                return autofocusMap;
            }

            // Load and parse autofocus YAML
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(Files.newInputStream(autofocusFile.toPath()));

            if (data != null && data.containsKey("autofocus_settings")) {
                List<Map<String, Object>> settings = (List<Map<String, Object>>) data.get("autofocus_settings");

                for (Map<String, Object> entry : settings) {
                    String objective = (String) entry.get("objective");
                    if (objective != null) {
                        // Store all autofocus parameters for this objective
                        Map<String, Object> params = new LinkedHashMap<>();
                        params.put("n_steps", entry.get("n_steps"));
                        params.put("search_range_um", entry.get("search_range_um"));
                        params.put("n_tiles", entry.get("n_tiles"));
                        params.put("interp_strength", entry.get("interp_strength"));
                        params.put("interp_kind", entry.get("interp_kind"));
                        params.put("score_metric", entry.get("score_metric"));

                        autofocusMap.put(objective, params);
                    }
                }

                logger.debug(
                        "Loaded external autofocus settings for {} objectives from: {}",
                        autofocusMap.size(),
                        autofocusFile.getAbsolutePath());
            }

        } catch (Exception e) {
            logger.warn("Error loading external autofocus config", e);
        }

        return autofocusMap;
    }

    /**
     * Loads external imageprocessing configuration from imageprocessing_{microscope}.yml file.
     * This file contains imaging profiles (exposure, gain, white balance) and background correction settings
     * organized by modality -> objective -> detector hierarchy.
     *
     * @param configPath Path to the main microscope YAML file
     * @return Map containing imageprocessing data (imaging_profiles and background_correction), or empty map if file doesn't exist
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadImageprocessingConfig(String configPath) {
        Map<String, Object> imageprocessingMap = new LinkedHashMap<>();

        try {
            File configFile = new File(configPath);
            if (!configFile.exists()) {
                logger.debug("Config file not found for imageprocessing lookup: {}", configPath);
                return imageprocessingMap;
            }

            // Extract microscope name from config filename (e.g., "config_PPM.yml" -> "PPM")
            String microscopeName = extractMicroscopeName(configFile.getName());

            // Construct imageprocessing config path in same directory
            File configDir = configFile.getParentFile();
            File imageprocessingFile = new File(configDir, "imageprocessing_" + microscopeName + ".yml");

            if (!imageprocessingFile.exists()) {
                logger.info("No external imageprocessing config file found: {}", imageprocessingFile.getAbsolutePath());
                return imageprocessingMap;
            }

            // Load and parse imageprocessing YAML
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(Files.newInputStream(imageprocessingFile.toPath()));

            if (data != null) {
                // Store the entire imageprocessing config
                imageprocessingMap.putAll(data);

                logger.debug("Loaded external imageprocessing config from: {}", imageprocessingFile.getAbsolutePath());
                if (data.containsKey("imaging_profiles")) {
                    logger.debug("  - Found imaging_profiles section");
                }
                if (data.containsKey("background_correction")) {
                    logger.debug("  - Found background_correction section");
                }
            }

        } catch (Exception e) {
            logger.warn("Error loading external imageprocessing config", e);
        }

        return imageprocessingMap;
    }

    /**
     * Loads the optional parfocality calibration sidecar from
     * {@code parfocality_{microscope}.yml}. Sidecar layout:
     * <pre>
     * metadata: {generated, version, description}
     * reference_profile_per_objective:
     *   LOCI_OBJECTIVE_OLYMPUS_10X_001: Brightfield_10x
     * offsets:
     *   Brightfield_10x: 0.0
     *   Fluorescence_10x: -12.5
     * </pre>
     * <p>When the sidecar is present its {@code offsets:} map overrides any
     * inline {@code parfocal_offset_um} declared on {@code acquisition_profiles}
     * in the main YAML. Returns an empty map when the file is absent or
     * unreadable -- callers must tolerate that.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadParfocalityConfig(String configPath) {
        Map<String, Object> parfocalityMap = new LinkedHashMap<>();
        try {
            File configFile = new File(configPath);
            if (!configFile.exists()) {
                return parfocalityMap;
            }
            String microscopeName = extractMicroscopeName(configFile.getName());
            File configDir = configFile.getParentFile();
            File sidecar = new File(configDir, "parfocality_" + microscopeName + ".yml");
            if (!sidecar.exists()) {
                logger.debug("No parfocality calibration sidecar at: {}", sidecar.getAbsolutePath());
                return parfocalityMap;
            }
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(Files.newInputStream(sidecar.toPath()));
            if (data != null) {
                parfocalityMap.putAll(data);
                logger.info("Loaded parfocality calibration sidecar from: {}", sidecar.getAbsolutePath());
            }
        } catch (Exception e) {
            logger.warn("Error loading parfocality calibration sidecar", e);
        }
        return parfocalityMap;
    }

    /**
     * Extracts microscope name from config filename.
     * E.g., "config_PPM.yml" -> "PPM", "config_ppm.yml" -> "ppm"
     *
     * @param configFilename The config filename
     * @return Microscope name extracted from filename
     */
    public static String extractMicroscopeName(String configFilename) {
        // Remove extension
        String nameWithoutExt = configFilename.replaceFirst("\\.[^.]+$", "");

        // Remove "config_" prefix if present (case insensitive)
        if (nameWithoutExt.toLowerCase(Locale.ROOT).startsWith("config_")) {
            return nameWithoutExt.substring(7);
        }

        return nameWithoutExt;
    }

    /**
     * Retrieve a deeply nested value from the microscope configuration,
     * following references to resources_LOCI.yml dynamically if needed.
     * <p>
     * If a String value matching "LOCI-..." is encountered during traversal,
     * this method will search all top-level sections of resources_LOCI.yml to find
     * the corresponding entry and continue the lookup there.
     *
     * @param keys Sequence of keys (e.g., "modalities", "bf_10x", "objective", "id").
     * @return The value at the end of the key path, or null if not found.
     */
    @SuppressWarnings("unchecked")
    public Object getConfigItem(String... keys) {
        ResourceBundle res = ResourceBundle.getBundle("qupath.ext.qpsc.ui.strings");
        // Capture volatile references once for consistent snapshot
        Map<String, Object> config = this.configData;
        Map<String, Object> resources = this.resourceData;
        Object current = config;

        // Diagnostic: detect empty configData early
        if (config.isEmpty()) {
            logger.error(
                    "configData is EMPTY when looking up {}. Config path: {}",
                    java.util.Arrays.toString(keys),
                    configPath);
        }

        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            // Standard descent into the Map
            if (current instanceof Map<?, ?> map && map.containsKey(key)) {
                current = map.get(key);

                // If this is a LOCI reference and more keys remain, switch to resources and continue
                if (current instanceof String id && id.startsWith("LOCI") && i + 1 < keys.length) {
                    logger.info(res.getString("configManager.switchingToResource"), id, Arrays.toString(keys), i, key);
                    String section = findResourceSectionForID(key, resources, res);
                    if (section == null) {
                        logger.warn(
                                res.getString("configManager.resourceSectionNotFound"), key, id, Arrays.toString(keys));
                        return null;
                    }
                    String normalized = id.replace('-', '_');
                    Object sectionObj = resources.get(section);
                    if (sectionObj instanceof Map<?, ?> secMap && secMap.containsKey(normalized)) {
                        current = ((Map<?, ?>) secMap).get(normalized);
                        logger.info(res.getString("configManager.foundResourceEntry"), section, normalized, current);
                        continue; // proceed with remaining keys
                    } else {
                        logger.warn(
                                res.getString("configManager.resourceEntryNotFound"),
                                normalized,
                                section,
                                Arrays.toString(keys));
                        return null;
                    }
                }
                continue;
            }
            // If at this point current is a Map, attempt descent
            if (current instanceof Map<?, ?> map2 && map2.containsKey(key)) {
                current = map2.get(key);
                continue;
            }
            // Not found. This is a normal outcome for OPTIONAL lookups (e.g. an
            // acquisition_profiles section a PPM config simply doesn't have), so it is a
            // debug breadcrumb -- not a WARN, and without dumping the entire config map.
            // Callers that require a key handle the null return (and surface their own error);
            // this generic getter must not spam a full-config warning on every optional miss.
            logger.debug("Config key '{}' not found at step {} (path: {})", key, i, Arrays.toString(keys));
            return null;
        }
        logger.debug(res.getString("configManager.lookupSuccess"), Arrays.toString(keys), current);
        return current;
    }

    /**
     * Helper to guess the correct resource section for a given parent field (e.g., "detector").
     * Dynamically searches all top-level keys in resources_LOCI.yml.
     *
     * @param parentField   The key referring to a hardware part ("detector", "objectiveLens", etc.)
     * @param resourceData  The parsed LOCI resource map
     * @param res           The strings ResourceBundle
     * @return Section name in resourceData (e.g., "id_detector"), or null if not found
     */
    private static String findResourceSectionForID(
            String parentField, Map<String, Object> resourceData, ResourceBundle res) {
        for (String section : resourceData.keySet()) {
            if (section.toLowerCase(Locale.ROOT).contains(parentField.toLowerCase(Locale.ROOT))) {
                return section;
            }
        }
        logger.warn(res.getString("configManager.sectionGuessFallback"), parentField, resourceData.keySet());
        // Fallback: just use first section, but warn!
        return resourceData.keySet().stream().findFirst().orElse(null);
    }

    /**
     * Retrieves a String value from the config or resources.
     *
     * @param keys Sequence of keys.
     * @return String value or null.
     */
    public String getString(String... keys) {
        Object v = getConfigItem(keys);
        return (v instanceof String) ? (String) v : null;
    }

    /**
     * Retrieves an Integer value from the config or resources.
     *
     * @param keys Sequence of keys.
     * @return Integer value or null.
     */
    public Integer getInteger(String... keys) {
        Object v = getConfigItem(keys);
        if (v instanceof Number n) return n.intValue();
        try {
            return (v != null) ? Integer.parseInt(v.toString()) : null;
        } catch (NumberFormatException e) {
            logger.warn("Expected int at {} but got {}", String.join("/", keys), v);
            return null;
        }
    }

    /**
     * Countdown, in seconds, before a multi-slide setup dialog auto-confirms its
     * primary action in the automatic acquisition modes. Read from
     * {@code acquisition > multislide > auto_advance_seconds}.
     *
     * <p>The key is optional -- a scope that never runs unattended batches does not
     * need it. Missing, unparseable, or negative values fall back to
     * {@value #DEFAULT_AUTO_ADVANCE_SECONDS}. The value is clamped to
     * {@value #MAX_AUTO_ADVANCE_SECONDS} so a typo cannot stall a batch for hours.
     *
     * @return countdown seconds, always in [0, {@value #MAX_AUTO_ADVANCE_SECONDS}]
     */
    public int getMultiSlideAutoAdvanceSec() {
        Integer v = getInteger("acquisition", "multislide", "auto_advance_seconds");
        if (v == null || v < 0) {
            return DEFAULT_AUTO_ADVANCE_SECONDS;
        }
        return Math.min(v, MAX_AUTO_ADVANCE_SECONDS);
    }

    /**
     * First {@code acquisition_profiles} entry whose {@code modality} looks like the given
     * modality, or null when nothing matches.
     *
     * <p>The match is deliberately loose -- the first two characters -- because profile
     * modality strings and runtime modality names are not required to agree beyond their
     * family ("ppm" vs "ppm_20x", "bf" vs "bf_10x"). Extracted from the Live Viewer's camera
     * tab so the alignment-prep path resolves a profile the same way the camera tab does; a
     * second heuristic that disagreed would be worse than a loose shared one.
     *
     * @param modality runtime modality name
     * @return the profile key, or null
     */
    public String findFirstProfileForModality(String modality) {
        if (modality == null || modality.isBlank()) {
            return null;
        }
        try {
            Object profiles = getConfigItem("acquisition_profiles");
            if (!(profiles instanceof Map<?, ?> profileMap) || profileMap.isEmpty()) {
                return null;
            }
            String modalityLower = modality.toLowerCase(Locale.ROOT);
            for (Map.Entry<?, ?> entry : profileMap.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> profileCfg)
                        || !profileFitsDetector(profileCfg, activeDetectorQuietly())) {
                    continue;
                }
                Object profModality = profileCfg.get("modality");
                if (profModality == null) {
                    continue;
                }
                String profModStr = profModality.toString().toLowerCase(Locale.ROOT);
                int prefix = Math.min(2, Math.min(modalityLower.length(), profModStr.length()));
                if (modalityLower.regionMatches(0, profModStr, 0, prefix)) {
                    return String.valueOf(entry.getKey());
                }
            }
        } catch (Exception e) {
            logger.debug("findFirstProfileForModality({}) failed: {}", modality, e.getMessage());
        }
        return null;
    }

    /**
     * The declared retracted ("safe") stage Z to approach the sample from, resolved for a
     * specific insert and modality.
     *
     * <p>Safety-critical, and genuinely three-dimensional:
     * <ul>
     *   <li><b>Per insert</b> -- a 35 mm dish, a 96-well plate and a slide put the sample plane
     *       at quite different heights, so one retraction cannot be clear for all of them.</li>
     *   <li><b>Per modality</b> -- measured on OWS3, fluorescence and brightfield sit at
     *       consistent offsets from each other.</li>
     *   <li><b>Clear of the SHORTEST working distance</b> among objectives that can be
     *       mounted for that combination.</li>
     * </ul>
     *
     * <p>Declaring it also declares the approach DIRECTION -- the scan runs from here toward
     * wherever focus lies -- which is why nothing downstream has to reason about upright vs
     * inverted or stage polarity. Those are easy to get backwards, and getting them backwards
     * is a collision.
     *
     * <p>Resolution is most-specific-first:
     * <ol>
     *   <li>{@code stage.inserts.configurations.<insert>.safe_z_um_by_modality.<modality>}</li>
     *   <li>the same block keyed by the modality FAMILY ({@code ppm_20x} -> {@code ppm})</li>
     *   <li>{@code stage.inserts.configurations.<insert>.safe_z_um}</li>
     *   <li>{@code stage.safe_z_um}</li>
     * </ol>
     *
     * <p>Returns null when nothing matches. There is no safe default: a guessed retraction
     * could be on the wrong side of the sample.
     *
     * @param insertId insert configuration key (e.g. {@code quad_v}); may be null to skip the
     *                 insert-specific levels
     * @param modality runtime modality name; may be null to skip the modality-specific level
     * @return the resolved safe Z in micrometers, or null
     */
    public Double getSafeZUm(String insertId, String modality) {
        if (insertId != null && !insertId.isBlank()) {
            if (modality != null && !modality.isBlank()) {
                Double byModality =
                        getDouble("stage", "inserts", "configurations", insertId, "safe_z_um_by_modality", modality);
                if (byModality != null) {
                    return byModality;
                }
                int underscore = modality.indexOf('_');
                if (underscore > 0) {
                    Double byFamily = getDouble(
                            "stage",
                            "inserts",
                            "configurations",
                            insertId,
                            "safe_z_um_by_modality",
                            modality.substring(0, underscore));
                    if (byFamily != null) {
                        return byFamily;
                    }
                }
            }
            Double perInsert = getDouble("stage", "inserts", "configurations", insertId, "safe_z_um");
            if (perInsert != null) {
                return perInsert;
            }
        }
        return getDouble("stage", "safe_z_um");
    }

    /**
     * The closest the stage may come to the sample with this insert mounted, from
     * {@code stage.inserts.configurations.<insert>.z_limit_um}, or null when the insert
     * declares none.
     *
     * <p>{@code stage.limits.z_um} is the travel envelope of the hardware and on PPM it is
     * about seven times wider than any focus range; it stops nothing short of the end stop.
     * This is the other bound, the one on the sample side, and it is per insert because a dish
     * and a slide put the sample at different heights. Measured by the operator with the
     * thickest sample the insert carries in focus, a little closer than any focus will need.
     * There is no scope-wide fallback and no default: an insert without one has no sample-side
     * limit, as before.
     *
     * @param insertId insert configuration key (e.g. {@code quad_v}); null or blank yields null
     * @return the limit in micrometers, or null
     */
    public Double getInsertZLimitUm(String insertId) {
        if (insertId == null || insertId.isBlank()) {
            return null;
        }
        return getDouble("stage", "inserts", "configurations", insertId, "z_limit_um");
    }

    /**
     * Why a move to {@code z} would pass the insert's sample-side Z limit, or null when it
     * would not (or no limit applies).
     *
     * <p>Which side of the limit is "past" comes from {@code stage.focus.retract_sign}: when
     * increasing Z retracts, the limit is a floor; when decreasing Z retracts, a ceiling. A
     * limit declared on a scope that has not declared its retract direction cannot be
     * oriented and is logged, not enforced.
     *
     * @param z        the target Z in micrometers
     * @param insertId the insert mounted now
     * @return a human-readable refusal, or null
     */
    public String insertZLimitProblem(double z, String insertId) {
        Double limit = getInsertZLimitUm(insertId);
        if (limit == null) {
            return null;
        }
        Double retractSign = getFocusRetractSign();
        if (retractSign == null) {
            logger.warn(
                    "Insert '{}' declares z_limit_um {} but stage.focus.retract_sign is not declared, so the"
                            + " limit cannot be oriented and is not enforced",
                    insertId,
                    limit);
            return null;
        }
        return zLimitProblem(z, limit, retractSign, insertId);
    }

    /**
     * The orientation rule behind {@link #insertZLimitProblem(double, String)}, kept separate so
     * it can be tested without a config file.
     *
     * @param z           target Z
     * @param limitUm     the insert's sample-side limit
     * @param retractSign +1 when increasing Z retracts, -1 when decreasing Z retracts
     * @param insertId    for the message
     * @return a refusal, or null when {@code z} is on the retracted side of the limit
     */
    public static String zLimitProblem(double z, double limitUm, double retractSign, String insertId) {
        boolean past = retractSign > 0 ? z < limitUm : z > limitUm;
        if (!past) {
            return null;
        }
        return String.format(
                "Z %.1f is past the Z limit of %.1f um declared for insert '%s' (the closest the stage may come to"
                        + " the sample with it mounted). Refusing the move. If the limit is wrong, re-measure it in"
                        + " Stage Map > Calibrate.",
                z, limitUm, insertId);
    }

    /**
     * Which direction of Z increases the objective-sample separation, from
     * {@code stage.focus.retract_sign} ({@code positive} | {@code negative}).
     *
     * <p>Every question that matters -- is this position clear, which way do I approach, is
     * focus drifting toward the retraction point -- is about the objective-sample GAP. The
     * mechanism is deliberately not modeled: some scopes drive the stage, others (the Nikon
     * Eclipse on LC-PolScope) drive the objective, and in an infinity-corrected system the two
     * are optically equivalent. Only the separation is real.
     *
     * <p>Declared, never derived from {@code scope_type} crossed with which element moves.
     * That would be a two-factor sign composition, and this project's sign defects have almost
     * all been exactly that -- flip XOR invert, stage polarity XOR camera orientation. One
     * measured fact beats two composed ones when the failure mode is a collision.
     *
     * @return +1.0 when increasing Z retracts, -1.0 when decreasing Z retracts, or null when
     *         the scope has not declared it (which disables approach-from-safe-Z rather than
     *         guessing)
     */
    public Double getFocusRetractSign() {
        String raw = getString("stage", "focus", "retract_sign");
        if (raw == null) {
            return null;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (v.equals("positive") || v.equals("+1") || v.equals("1")) {
            return 1.0;
        }
        if (v.equals("negative") || v.equals("-1")) {
            return -1.0;
        }
        logger.warn("stage.focus.retract_sign is '{}'; expected positive or negative. Treating as undeclared.", raw);
        return null;
    }

    /**
     * Checks a candidate safe Z against the declared retract direction, given a position where
     * the sample is known to be in focus.
     *
     * <p>This is the check {@code stage.limits.z_um} cannot make. A wrong-SIDE safe Z is
     * usually still comfortably inside the travel envelope -- PPM's limits are
     * {@code [-720, 1000]} and a value of -500 sat happily inside them while pointing at the
     * objective. Only a direction, plus one known focus position, distinguishes retracted from
     * plunging.
     *
     * @param safeZUm  the candidate retracted position
     * @param focusZUm a Z at which the sample is in focus
     * @return null when the safe Z is on the retracted side (or the direction is undeclared),
     *         else a human-readable reason it is not
     */
    public String validateSafeZDirection(double safeZUm, double focusZUm) {
        Double retractSign = getFocusRetractSign();
        if (retractSign == null) {
            return null;
        }
        double actual = Math.signum(safeZUm - focusZUm);
        if (actual == 0) {
            return String.format("safe Z (%.1f) is the same as the focus position; it is not a retraction", safeZUm);
        }
        if (actual != retractSign) {
            return String.format(
                    "safe Z (%.1f) is on the WRONG SIDE of focus (%.1f). This scope declares that %s Z "
                            + "retracts, so moving there would drive the objective toward the sample, not away.",
                    safeZUm, focusZUm, retractSign > 0 ? "increasing" : "decreasing");
        }
        return null;
    }

    /** Scope-level fallback only; prefer {@link #getSafeZUm(String, String)}. */
    public Double getSafeZUm() {
        return getSafeZUm(null, null);
    }

    /**
     * Whether the safe Z resolved for this insert/modality is inside {@code stage.limits.z_um}.
     *
     * <p>A safe Z outside the envelope is a typo, not a policy: the limit gate would refuse
     * every scan window that tried to reach it, so autofocus would fail on every slide rather
     * than move anywhere dangerous. Checking it up front turns a baffling run-time failure into
     * a config error.
     *
     * @param insertId insert configuration key, or null
     * @param modality runtime modality name, or null
     * @return null when valid (or unset), else a human-readable reason it is not usable
     */
    public String validateSafeZUm(String insertId, String modality) {
        Double safeZ = getSafeZUm(insertId, modality);
        if (safeZ == null) {
            return null;
        }
        Double low = getDouble("stage", "limits", "z_um", "low");
        Double high = getDouble("stage", "limits", "z_um", "high");
        if (low != null && safeZ < low) {
            return String.format("safe Z (%.1f) is below stage.limits.z_um.low (%.1f)", safeZ, low);
        }
        if (high != null && safeZ > high) {
            return String.format("safe Z (%.1f) is above stage.limits.z_um.high (%.1f)", safeZ, high);
        }
        return null;
    }

    /** Default multi-slide auto-advance countdown when the YAML does not set one. */
    public static final int DEFAULT_AUTO_ADVANCE_SECONDS = 10;

    /** Upper clamp on the auto-advance countdown, so a typo cannot stall a batch. */
    public static final int MAX_AUTO_ADVANCE_SECONDS = 300;

    /**
     * Retrieves a Double value from the config or resources.
     *
     * @param keys Sequence of keys.
     * @return Double value or null.
     */
    public Double getDouble(String... keys) {
        Object v = getConfigItem(keys);
        if (v instanceof Number n) return n.doubleValue();
        try {
            return (v != null) ? Double.parseDouble(v.toString()) : null;
        } catch (NumberFormatException e) {
            logger.warn("Expected double at {} but got {}", String.join("/", keys), v);
            return null;
        }
    }

    /**
     * Retrieves a Boolean value from the config or resources.
     *
     * @param keys Sequence of keys.
     * @return Boolean value or null.
     */
    public Boolean getBoolean(String... keys) {
        Object v = getConfigItem(keys);
        if (v instanceof Boolean b) return b;
        return v != null && Boolean.parseBoolean(v.toString());
    }

    /**
     * Retrieves a List value from the config or resources.
     *
     * @param keys Sequence of keys.
     * @return List<Object> or null.
     */
    @SuppressWarnings("unchecked")
    public List<Object> getList(String... keys) {
        Object v = getConfigItem(keys);
        return (v instanceof List<?>) ? (List<Object>) v : null;
    }

    /**
     * Retrieves a nested Map section from the config or resources.
     *
     * @param keys Sequence of keys.
     * @return {@code Map<String,Object>} or null.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getSection(String... keys) {
        Object v = getConfigItem(keys);
        return (v instanceof Map<?, ?>) ? (Map<String, Object>) v : null;
    }

    /**
     * Gets a modality-specific configuration section.
     * @param key Top-level modality key (e.g., "PPM")
     * @return Map containing settings, or empty map if not found
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getModalityConfig(String key) {
        Object section = configData.get(key);
        if (section instanceof Map) {
            return (Map<String, Object>) section;
        }
        return new HashMap<>();
    }

    // ========== ACQUISITION PROFILE METHODS ==========

    /**
     * Check if a modality/objective/detector combination is valid based on hardware configuration.
     * With simplified config, all combinations are valid if the objective and detector exist.
     *
     * @param modality The modality name (checked against available modalities)
     * @param objective The objective ID (checked against hardware.objectives)
     * @param detector The detector ID (checked against hardware.detectors)
     * @return true if all components exist in configuration
     */
    public boolean isValidHardwareCombination(String modality, String objective, String detector) {
        // Check modality exists
        Set<String> availableModalities = getAvailableModalities();
        if (!availableModalities.contains(modality)) {
            logger.debug("Modality {} not found in available modalities: {}", modality, availableModalities);
            return false;
        }

        // Check objective exists in hardware
        Set<String> availableObjectives = getAvailableObjectives();
        if (!availableObjectives.contains(objective)) {
            logger.debug("Objective {} not found in hardware objectives: {}", objective, availableObjectives);
            return false;
        }

        // Check detector exists in hardware
        Set<String> availableDetectors = getHardwareDetectors();
        if (!availableDetectors.contains(detector)) {
            logger.debug("Detector {} not found in hardware detectors: {}", detector, availableDetectors);
            return false;
        }

        return true;
    }

    /**
     * Get a setting from the external imageprocessing configuration file.
     * Settings like exposures, gains, and white balance are stored in imageprocessing_{microscope}.yml.
     * Pixel sizes are now in the hardware section of the main config.
     *
     * <p>The {@code modality} parameter may be either the bare family form ({@code ppm}) or a
     * magnification-suffixed variant ({@code ppm_10x}); imaging_profiles keys use the family
     * form, so if the exact key does not match we fall back to {@link #modalityFamily(String)}.
     *
     * @param modality The modality name
     * @param objective The objective ID
     * @param detector The detector ID
     * @param settingPath Path to the setting within the profile
     * @return The setting value, or null if not found
     */
    public Object getProfileSetting(String modality, String objective, String detector, String... settingPath) {
        // White balance keys come from the active background profile's white balance for the
        // mode they belong to when it has one; the scope-wide values below otherwise.
        if (settingPath.length > 0 && ProfileWhiteBalance.isWhiteBalanceKey(settingPath[0])) {
            String mode = whiteBalanceModeFor(
                    settingPath[0], qupath.ext.qpsc.preferences.PersistentPreferences.getLastWhiteBalanceMode());
            return getWhiteBalanceSetting(mode, modality, objective, detector, settingPath);
        }
        return getScopeWideSetting(modality, objective, detector, settingPath);
    }

    /**
     * The white balance mode a white balance key is read for when the caller names none:
     * {@code simple_wb} exists only in the simple calibration, so it is always read from
     * there; every other key follows the white balance mode selected for acquisition.
     *
     * @param key the first element of the setting path
     * @param selectedModeDisplayName the selected mode's display name (the last-used preference)
     * @return the mode's protocol name ("per_angle" or "simple")
     */
    static String whiteBalanceModeFor(String key, String selectedModeDisplayName) {
        if ("simple_wb".equals(key)) {
            return qupath.ext.qpsc.model.WbMode.SIMPLE.getProtocolName();
        }
        return qupath.ext.qpsc.model.WbMode.fromDisplayName(selectedModeDisplayName)
                .getProtocolName();
    }

    /**
     * A white balance value for one named white balance mode: the active background profile's
     * own calibration for that mode when it has one, the scope-wide value otherwise. Use this
     * where the mode is known from what is shown or applied: the Live Viewer's per-angle
     * presets are per-angle values whatever mode the last acquisition used.
     *
     * @param wbMode "per_angle" or "simple"
     * @param settingPath the same path as in the imageprocessing YAML, e.g. "exposures_ms"
     */
    public Object getWhiteBalanceSetting(
            String wbMode, String modality, String objective, String detector, String... settingPath) {
        Object fromProfile = getProfileWhiteBalanceSetting(wbMode, modality, objective, detector, settingPath);
        if (fromProfile != null) {
            return fromProfile;
        }
        return getScopeWideSetting(modality, objective, detector, settingPath);
    }

    /** The value from {@code imaging_profiles} of the imageprocessing YAML, ignoring background profiles. */
    @SuppressWarnings("unchecked")
    private Object getScopeWideSetting(String modality, String objective, String detector, String... settingPath) {
        if (imageprocessingData == null || !imageprocessingData.containsKey("imaging_profiles")) {
            logger.debug(
                    "Setting not found: {} for {}/{}/{}", Arrays.toString(settingPath), modality, objective, detector);
            return null;
        }
        Map<String, Object> imagingProfiles = (Map<String, Object>) imageprocessingData.get("imaging_profiles");
        if (imagingProfiles == null) {
            logger.debug(
                    "Setting not found: {} for {}/{}/{}", Arrays.toString(settingPath), modality, objective, detector);
            return null;
        }

        // Try exact modality key first
        Object value = extractProfileValue(imagingProfiles, modality, objective, detector, settingPath);
        if (value != null) {
            return value;
        }

        // Fall back to family form (ppm_10x -> ppm, BF_IF_10x -> BF_IF). imaging_profiles
        // keys are family-form by convention; magnification-suffixed modalities resolve here.
        String family = modalityFamily(modality);
        if (family != null && !family.equals(modality)) {
            value = extractProfileValue(imagingProfiles, family, objective, detector, settingPath);
            if (value != null) {
                logger.debug(
                        "Resolved imaging_profiles '{}' -> family '{}' for setting {} ({}/{})",
                        modality,
                        family,
                        Arrays.toString(settingPath),
                        objective,
                        detector);
                return value;
            }
        }

        logger.debug("Setting not found: {} for {}/{}/{}", Arrays.toString(settingPath), modality, objective, detector);
        return null;
    }

    @SuppressWarnings("unchecked")
    private Object extractProfileValue(
            Map<String, Object> imagingProfiles,
            String modality,
            String objective,
            String detector,
            String... settingPath) {
        Map<String, Object> modalityProfiles = (Map<String, Object>) imagingProfiles.get(modality);
        if (modalityProfiles == null) return null;
        Map<String, Object> objectiveProfiles = (Map<String, Object>) modalityProfiles.get(objective);
        if (objectiveProfiles == null) return null;
        Map<String, Object> detectorProfile = (Map<String, Object>) objectiveProfiles.get(detector);
        if (detectorProfile == null) return null;
        return getNestedValue(detectorProfile, settingPath);
    }

    /**
     * Helper method to get nested value from a map using a path.
     *
     * @param map The map to search in
     * @param path The path to the value
     * @return The value at the path, or null if not found
     */
    @SuppressWarnings("unchecked")
    private Object getNestedValue(Map<String, Object> map, String... path) {
        Object current = map;
        for (String key : path) {
            if (current instanceof Map<?, ?>) {
                current = ((Map<?, ?>) current).get(key);
                if (current == null) return null;
            } else {
                return null;
            }
        }
        return current;
    }

    /**
     * Get exposure settings for a specific modality/objective/detector combination.
     *
     * @param modality The modality name
     * @param objective The objective ID
     * @param detector The detector ID
     * @return Map of exposure settings, or null if not found
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getModalityExposures(String modality, String objective, String detector) {
        Object exposures = getProfileSetting(modality, objective, detector, "exposures_ms");
        return (exposures instanceof Map<?, ?>) ? (Map<String, Object>) exposures : null;
    }

    /**
     * Exposure settings for one named white balance mode (see {@link #getWhiteBalanceSetting}).
     *
     * @param wbMode "per_angle" or "simple"
     * @return Map of exposure settings, or null if not found
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getModalityExposures(String modality, String objective, String detector, String wbMode) {
        Object exposures = getWhiteBalanceSetting(wbMode, modality, objective, detector, "exposures_ms");
        return (exposures instanceof Map<?, ?>) ? (Map<String, Object>) exposures : null;
    }

    /**
     * Get gain settings for a specific modality/objective/detector combination.
     *
     * @param modality The modality name
     * @param objective The objective ID
     * @param detector The detector ID
     * @return Map of gain settings, single gain value, or null if not found
     */
    public Object getModalityGains(String modality, String objective, String detector) {
        return getProfileSetting(modality, objective, detector, "gains");
    }

    /**
     * Gain settings for one named white balance mode (see {@link #getWhiteBalanceSetting}).
     *
     * @param wbMode "per_angle" or "simple"
     * @return Map of gain settings, single gain value, or null if not found
     */
    public Object getModalityGains(String modality, String objective, String detector, String wbMode) {
        return getWhiteBalanceSetting(wbMode, modality, objective, detector, "gains");
    }

    /**
     * Get pixel size for a specific modality/objective/detector combination.
     * Pixel sizes are stored in the hardware.objectives section of the main config.
     *
     * @param objective The objective ID
     * @param detector The detector ID
     * @return Pixel size in microns
     * @throws IllegalArgumentException if pixel size cannot be determined
     */
    public double getPixelSize(String objective, String detector) {
        Double pixelSize = getHardwarePixelSize(objective, detector);

        if (pixelSize != null && pixelSize > 0) {
            logger.debug("Pixel size for {}/{}: {} um", objective, detector, pixelSize);
            return pixelSize;
        }

        logger.error("No valid pixel size found for objective {} with detector {}", objective, detector);
        throw new IllegalArgumentException(String.format(
                "No valid pixel size found for objective '%s' with detector '%s'. "
                        + "Please check hardware configuration.",
                objective, detector));
    }

    // ====== Streaming-AF (stage.streaming_af.*) =====================
    // Populated by the setup-wizard probe step (or auto-migrated to
    // legacy defaults on first load of a pre-v3 config). The
    // streaming-autofocus Python handler reads these from YAML; these
    // getters exist for callers in the Java side that want to reflect
    // the current values back to the user (e.g., the wizard's
    // pre-populated review screen, the standalone Re-probe workflow's
    // confirmation dialog, troubleshooting tooling).

    /** Whether streaming AF should attempt the slow-speed sweep on this rig. */
    public Boolean getStreamingAfEnabled() {
        return getBoolean("stage", "streaming_af", "enabled");
    }

    /** Name of the writable speed property (or null if the stage has none). */
    public String getStreamingAfSpeedProperty() {
        return getString("stage", "streaming_af", "speed_property");
    }

    /** Raw stage value to set during the slow sweep (e.g. "1" or "0.50mm/sec"). */
    public String getStreamingAfSlowSpeedValue() {
        return getString("stage", "streaming_af", "slow_speed_value");
    }

    /** Actual velocity in um/s when the slow value is set. */
    public Double getStreamingAfSlowSpeedUmPerS() {
        return getDouble("stage", "streaming_af", "slow_speed_um_per_s");
    }

    /** Raw stage value to restore after the slow sweep. */
    public String getStreamingAfNormalSpeedValue() {
        return getString("stage", "streaming_af", "normal_speed_value");
    }

    /**
     * Returns the Micro-Manager device names used for XY and Z stages.
     * Falls back to {@code ("XYStage", "ZStage")} (MM's demo defaults) with a one-shot
     * WARN log line when the YAML block is missing -- this keeps MDA export functional
     * on configs that haven't been updated yet.
     */
    public MmStageDevices getMmStageDevices() {
        Map<String, Object> section = getSection("mm_stage_devices");
        if (section == null) {
            if (!warnedNoMmStageDevices) {
                warnedNoMmStageDevices = true;
                logger.warn("No mm_stage_devices: block in microscope YAML; MDA export will use MM demo defaults "
                        + "(XYStage / ZStage). Add an mm_stage_devices: block with xy_stage and z_stage "
                        + "entries to override.");
            }
            return new MmStageDevices("XYStage", "ZStage");
        }
        Object xy = section.get("xy_stage");
        Object z = section.get("z_stage");
        String xyName = (xy instanceof String s && !s.isBlank()) ? s : "XYStage";
        String zName = (z instanceof String s && !s.isBlank()) ? s : "ZStage";
        return new MmStageDevices(xyName, zName);
    }

    /**
     * Get pixel size for a modality by searching through hardware objectives.
     * This is a convenience method for when you only have the modality name.
     * Returns the pixel size for the first available objective/detector combination.
     *
     * @param modalityName The modality name (e.g., "bf_10x", "ppm_20x", "bf_10x_1")
     * @return Pixel size in microns
     * @throws IllegalArgumentException if no pixel size can be determined
     */
    public double getPixelSizeForModality(String modalityName) {
        logger.debug("Finding pixel size for modality: {}", modalityName);

        // Handle indexed modality names (e.g., "bf_10x_1" -> "bf_10x")
        String baseModality = modalityName;
        if (baseModality.matches(".*_\\d+$")) {
            baseModality = baseModality.substring(0, baseModality.lastIndexOf('_'));
        }

        // Get available hardware and try to find a valid pixel size
        List<Map<String, Object>> objectives = getHardwareObjectives();
        Set<String> detectors = getHardwareDetectors();

        if (objectives.isEmpty()) {
            throw new IllegalArgumentException("No objectives defined in hardware configuration");
        }

        if (detectors.isEmpty()) {
            throw new IllegalArgumentException("No detectors defined in hardware configuration");
        }

        // Try each objective/detector combination until we find a valid pixel size
        for (Map<String, Object> objective : objectives) {
            String objectiveId = (String) objective.get("id");
            if (objectiveId == null) continue;

            for (String detectorId : detectors) {
                try {
                    double pixelSize = getPixelSize(objectiveId, detectorId);
                    if (pixelSize > 0) {
                        logger.debug(
                                "Found pixel size {} um for modality {} using {}/{}",
                                pixelSize,
                                modalityName,
                                objectiveId,
                                detectorId);
                        return pixelSize;
                    }
                } catch (IllegalArgumentException e) {
                    // Continue searching if this combination doesn't have pixel size
                    logger.debug("No pixel size for {}/{}: {}", objectiveId, detectorId, e.getMessage());
                }
            }
        }

        throw new IllegalArgumentException(String.format(
                "Cannot determine pixel size for modality '%s'. " + "No valid hardware configuration found.",
                modalityName));
    }

    /**
     * Get autofocus parameters for a specific objective from the external autofocus file.
     * Autofocus settings are stored in autofocus_{microscope}.yml.
     *
     * @param objective The objective ID
     * @return Map of autofocus parameters, or null if not found
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getAutofocusParams(String objective) {
        logger.debug("Getting autofocus parameters for objective: {}", objective);

        // Check external autofocus file
        if (autofocusData != null && autofocusData.containsKey(objective)) {
            Map<String, Object> params = autofocusData.get(objective);
            logger.debug("Found autofocus params for {} in external autofocus file", objective);
            return params;
        }

        logger.warn(
                "No autofocus parameters found for objective: {} (check autofocus_{}.yml)",
                objective,
                getString("microscope", "name"));
        return null;
    }

    /**
     * Get a specific autofocus parameter as integer.
     *
     * @param objective The objective ID
     * @param parameter The parameter name
     * @return The parameter value as Integer, or null if not found
     */
    public Integer getAutofocusIntParam(String objective, String parameter) {
        Map<String, Object> params = getAutofocusParams(objective);
        if (params == null) {
            return null;
        }

        Object value = params.get(parameter);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }

        logger.error("Autofocus parameter {} not found for objective {}", parameter, objective);
        return null;
    }

    // ========== UPDATED METHODS FOR NEW NAMING ==========

    /**
     * Get default detector for the microscope.
     *
     * @return Default detector ID, or empty string if not found
     */
    public String getDefaultDetector() {
        String detector = getString("microscope", "default_detector");
        if (detector == null) {
            logger.error("No default detector configured");
            return "";
        }
        return detector;
    }

    /**
     * Get detector dimensions (width or height) from resources.
     *
     * @param detector Detector ID
     * @param dimension "width_px" or "height_px"
     * @return Dimension in pixels, or -1 if not found
     */
    @SuppressWarnings("unchecked")
    public int getDetectorDimension(String detector, String dimension) {
        Map<String, Object> detectorSection = getMergedDetectorSection();
        if (detectorSection != null && detectorSection.containsKey(detector)) {
            Map<String, Object> detectorData = (Map<String, Object>) detectorSection.get(detector);
            if (detectorData != null && detectorData.get(dimension) instanceof Number) {
                return ((Number) detectorData.get(dimension)).intValue();
            }
        }
        logger.warn("Detector {} {} not found", detector, dimension);
        return -1;
    }

    /**
     * Get detector dimensions from resources.
     *
     * @param detector Detector ID
     * @return Array of [width, height] in pixels, or null if not found
     */
    @SuppressWarnings("unchecked")
    public int[] getDetectorDimensions(String detector) {
        logger.debug("Getting dimensions for detector: {}", detector);

        Map<String, Object> detectorSection = getMergedDetectorSection();
        if (detectorSection != null && detectorSection.containsKey(detector)) {
            Map<String, Object> detectorData = (Map<String, Object>) detectorSection.get(detector);

            if (detectorData != null) {
                Integer width = null;
                Integer height = null;

                if (detectorData.get("width_px") instanceof Number) {
                    width = ((Number) detectorData.get("width_px")).intValue();
                }
                if (detectorData.get("height_px") instanceof Number) {
                    height = ((Number) detectorData.get("height_px")).intValue();
                }

                if (width != null && height != null && width > 0 && height > 0) {
                    logger.debug("Detector {} dimensions: {}x{}", detector, width, height);
                    return new int[] {width, height};
                }
            }
        }

        logger.error("Detector dimensions not found for: {}", detector);
        return null;
    }

    /**
     * Calculate field of view for a modality/objective/detector combination.
     *
     * @param modality The modality name
     * @param objective The objective ID
     * @param detector The detector ID
     * @return Array of [width, height] in microns, or null if cannot calculate
     */
    public double[] getModalityFOV(String modality, String objective, String detector) {
        logger.debug("Calculating FOV for modality: {}, objective: {}, detector: {}", modality, objective, detector);

        if (detector == null || detector.isBlank()) {
            // No explicit detector: resolve the active one. getActiveDetector()
            // returns the sole hardware.detectors entry when only one is
            // configured (the common single-camera case), then the last
            // user-picked detector; it refuses to guess among several. This
            // replaces getDefaultDetector(), whose microscope.default_detector
            // key is absent from every shipped config.
            detector = getActiveDetector();
            if (detector == null || detector.isBlank()) {
                logger.error("No detector specified and active detector could not be resolved");
                return null;
            }
        }

        double pixelSize = getPixelSize(objective, detector);
        if (pixelSize <= 0) {
            logger.error("Invalid pixel size for {}/{}", objective, detector);
            return null;
        }

        int[] dimensions = getDetectorDimensions(detector);
        if (dimensions == null) {
            logger.error("Cannot calculate FOV - detector dimensions not found");
            return null;
        }

        double width = dimensions[0] * pixelSize;
        double height = dimensions[1] * pixelSize;
        logger.info(
                "FOV for {}/{}/{}: {} x {} um",
                modality,
                objective,
                detector,
                String.format("%.1f", width),
                String.format("%.1f", height));
        return new double[] {width, height};
    }

    /**
     * Calculate field of view, handling indexed modality names and throwing on failure.
     *
     * <p>This is a convenience wrapper around {@link #getModalityFOV} that strips
     * modality index suffixes (e.g., "bf_10x_1" -> "bf_10x") and converts null
     * returns to IOExceptions with descriptive messages.
     *
     * @param modality The modality name (may include index suffix)
     * @param objective The objective ID
     * @param detector The detector ID
     * @return Array of [width, height] in microns
     * @throws IOException if FOV cannot be calculated
     */
    public double[] getCameraFOV(String modality, String objective, String detector) throws IOException {
        // Handle indexed modality names (e.g., "bf_10x_1" -> "bf_10x")
        String baseModality = modality;
        if (baseModality.matches(".*_\\d+$")) {
            baseModality = baseModality.substring(0, baseModality.lastIndexOf('_'));
        }

        double[] fov = getModalityFOV(baseModality, objective, detector);
        if (fov == null) {
            throw new IOException(String.format(
                    "Cannot calculate FOV for modality '%s', objective '%s', detector '%s'",
                    modality, objective, detector));
        }
        return fov;
    }

    /**
     * Get rotation angles configuration for PPM modalities.
     * Returns empty list if none found.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getRotationAngles(String modality) {
        logger.debug("Getting rotation angles for modality: {}", modality);

        // Check modality-specific angles
        List<Object> angles = getList("modalities", modality, "rotation_angles");

        if (angles != null && !angles.isEmpty()) {
            List<Map<String, Object>> result = new ArrayList<>();
            for (Object angle : angles) {
                if (angle instanceof Map) {
                    result.add((Map<String, Object>) angle);
                }
            }
            logger.debug("Found {} rotation angles for {}", result.size(), modality);
            return result;
        }

        logger.debug("No rotation angles found for {}", modality);
        return new ArrayList<>();
    }

    // ========== EXISTING METHODS THAT REMAIN UNCHANGED ==========

    /**
     * Validates that each of the provided key paths exists in the config or resources.
     *
     * @param requiredPaths Set of String[] representing nested key paths.
     * @return Set of missing paths (empty if all are present).
     */
    public Set<String[]> validateRequiredKeys(Set<String[]> requiredPaths) {
        Set<String[]> missing = new LinkedHashSet<>();
        for (String[] path : requiredPaths) {
            if (getConfigItem(path) == null) missing.add(path);
        }
        if (!missing.isEmpty()) {
            logger.error(
                    "Missing required configuration keys: {}",
                    missing.stream().map(p -> String.join("/", p)).collect(Collectors.toList()));
        }
        return missing;
    }

    /**
     * Container for slide boundary information
     */
    public static class SlideBounds {
        public final int xMin, xMax, yMin, yMax;

        public SlideBounds(int xMin, int xMax, int yMin, int yMax) {
            this.xMin = xMin;
            this.xMax = xMax;
            this.yMin = yMin;
            this.yMax = yMax;
        }

        public int getWidth() {
            return xMax - xMin;
        }

        public int getHeight() {
            return yMax - yMin;
        }

        @Override
        public String toString() {
            return String.format("SlideBounds[x:%d-%d, y:%d-%d]", xMin, xMax, yMin, yMax);
        }
    }

    /**
     * Writes the provided metadata map out as pretty-printed JSON for debugging or record-keeping.
     *
     * @param metadata   Map of properties to serialize.
     * @param outputPath Target JSON file path.
     * @throws IOException On write error.
     */
    public void writeMetadataAsJson(Map<String, Object> metadata, Path outputPath) throws IOException {
        try (Writer w = new FileWriter(outputPath.toFile(), StandardCharsets.UTF_8)) {
            new GsonBuilder().setPrettyPrinting().create().toJson(metadata, w);
        }
    }

    /**
     * Get list of available scanners from configuration
     */
    public List<String> getAvailableScanners() {
        List<String> scanners = new ArrayList<>();
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> scannersMap = (Map<String, Object>) configData.get("scanners");
            if (scannersMap != null) {
                scanners.addAll(scannersMap.keySet());
            }
        } catch (Exception e) {
            logger.warn("No scanners section found in configuration");
        }
        return scanners;
    }

    /**
     * The Z travel of the stage, {@code |stage.limits.z_um.high - stage.limits.z_um.low|}, in
     * micrometers, or null when either limit is missing.
     *
     * <p>This is the largest span a Z-stack can cover, so the acquisition dialogs use it as the
     * maximum of their Z range. It does not include the per-insert sample-side limit
     * ({@link #getInsertZLimitUm}), which depends on where focus lands.
     */
    public Double getStageZTravelUm() {
        Double zLow = getDouble("stage", "limits", "z_um", "low");
        Double zHigh = getDouble("stage", "limits", "z_um", "high");
        if (zLow == null || zHigh == null) {
            return null;
        }
        return Math.abs(zHigh - zLow);
    }

    /**
     * Check if Z coordinate is within stage bounds.
     *
     * @param z Z coordinate in microns
     * @return true if Z is within bounds
     */
    public boolean isWithinStageBounds(double z) {
        Double zLow = getDouble("stage", "limits", "z_um", "low");
        Double zHigh = getDouble("stage", "limits", "z_um", "high");

        if (zLow == null || zHigh == null) {
            logger.warn("Stage Z limits not configured properly");
            return true; // Allow movement if not configured
        }

        // low/high are numeric labels, not direction-relative -- tolerate a
        // config that lists them in either order (see isWithinStageBounds(x, y)).
        double zMin = Math.min(zLow, zHigh);
        double zMax = Math.max(zLow, zHigh);
        boolean valid = z >= zMin && z <= zMax;
        if (!valid) {
            logger.warn("Z position {} outside stage bounds [{}, {}]", z, zMin, zMax);
        }
        return valid;
    }

    /**
     * Check if XY coordinates are within stage bounds.
     *
     * @param x X coordinate in microns
     * @param y Y coordinate in microns
     * @return true if both X and Y are within bounds
     */
    public boolean isWithinStageBounds(double x, double y) {
        Double xLow = getDouble("stage", "limits", "x_um", "low");
        Double xHigh = getDouble("stage", "limits", "x_um", "high");
        Double yLow = getDouble("stage", "limits", "y_um", "low");
        Double yHigh = getDouble("stage", "limits", "y_um", "high");

        if (xLow == null || xHigh == null || yLow == null || yHigh == null) {
            logger.warn("Stage XY limits not configured properly");
            return true; // Allow movement if not configured
        }

        // stage.limits low/high are numeric labels, not direction-relative
        // bounds. On an inverted-axis scope a user may naturally list them in
        // descending order (matching the stage's own readout); the limits are
        // MicroManager coordinates and only the numeric span matters, so
        // normalize with min/max instead of assuming low <= high. This keeps
        // the bounds check consistent with the Stage Map's synthesized insert,
        // which already tolerates either ordering.
        double xMin = Math.min(xLow, xHigh);
        double xMax = Math.max(xLow, xHigh);
        double yMin = Math.min(yLow, yHigh);
        double yMax = Math.max(yLow, yHigh);
        boolean valid = x >= xMin && x <= xMax && y >= yMin && y <= yMax;
        if (!valid) {
            logger.warn("Position ({}, {}) outside stage bounds: X[{}, {}], Y[{}, {}]", x, y, xMin, xMax, yMin, yMax);
        }
        return valid;
    }

    /**
     * Which travel limit a target XY breaks, in words, or null when it is inside (or the limits
     * are not configured).
     */
    public String describeStageBoundsViolation(double x, double y) {
        return stageBoundsViolation(
                x,
                y,
                getDouble("stage", "limits", "x_um", "low"),
                getDouble("stage", "limits", "x_um", "high"),
                getDouble("stage", "limits", "y_um", "low"),
                getDouble("stage", "limits", "y_um", "high"));
    }

    /** {@link #describeStageBoundsViolation} for given limits (pure; tested). */
    static String stageBoundsViolation(double x, double y, Double xLow, Double xHigh, Double yLow, Double yHigh) {
        if (xLow == null || xHigh == null || yLow == null || yHigh == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        double xMin = Math.min(xLow, xHigh);
        double xMax = Math.max(xLow, xHigh);
        double yMin = Math.min(yLow, yHigh);
        double yMax = Math.max(yLow, yHigh);
        if (x < xMin) {
            parts.add(String.format(Locale.ROOT, "X %.1f is below the X low limit %.1f", x, xMin));
        } else if (x > xMax) {
            parts.add(String.format(Locale.ROOT, "X %.1f is above the X high limit %.1f", x, xMax));
        }
        if (y < yMin) {
            parts.add(String.format(Locale.ROOT, "Y %.1f is below the Y low limit %.1f", y, yMin));
        } else if (y > yMax) {
            parts.add(String.format(Locale.ROOT, "Y %.1f is above the Y high limit %.1f", y, yMax));
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    /**
     * Check if XYZ coordinates are within stage bounds.
     *
     * @param x X coordinate in microns
     * @param y Y coordinate in microns
     * @param z Z coordinate in microns
     * @return true if all coordinates are within bounds
     */
    public boolean isWithinStageBounds(double x, double y, double z) {
        // Check XY bounds
        boolean xyValid = isWithinStageBounds(x, y);

        // Check Z bounds
        boolean zValid = isWithinStageBounds(z);

        return xyValid && zValid;
    }

    /**
     * Get specific stage limit for more complex checks.
     *
     * @param axis Stage axis ('x', 'y', or 'z')
     * @param limitType Limit type ('low' or 'high')
     * @return Stage limit value in microns
     */
    public double getStageLimit(String axis, String limitType) {
        Double limit = getDouble("stage", "limits", axis + "_um", limitType);

        if (limit == null) {
            String msg = String.format(
                    "Stage %s %s limit not found in configuration. "
                            + "Check that your config file has stage.limits.%s_um.%s defined. "
                            + "The config data may be empty -- verify the config file path in Preferences.",
                    axis, limitType, axis, limitType);
            logger.error(msg);
            throw new IllegalStateException(msg);
        }

        return limit;
    }

    /**
     * Check if a scanner is configured
     */
    public boolean isScannerConfigured(String scannerName) {
        return getAvailableScanners().contains(scannerName);
    }

    /**
     * Get microscope name.
     *
     * @return Microscope name, or "Unknown" if not configured
     */
    public String getMicroscopeName() {
        String name = getString("microscope", "name");
        return name != null ? name : "Unknown";
    }

    /**
     * Get microscope type.
     *
     * @return Microscope type, or "Unknown" if not configured
     */
    public String getMicroscopeType() {
        String type = getString("microscope", "type");
        return type != null ? type : "Unknown";
    }

    /**
     * Get stage component IDs.
     *
     * @return Map with keys "xy", "z", "r" containing stage component IDs
     */
    public Map<String, String> getStageComponents() {
        Map<String, String> components = new HashMap<>();

        String stageId = getString("stage", "stage_id");
        components.put("xy", stageId);
        components.put("z", stageId); // Same stage handles Z for Prior

        // Get rotation stage from modality if available
        String rotationStage = getString("modalities", "ppm", "rotation_stage", "device");
        components.put("r", rotationStage);

        return components;
    }

    /**
     * Get slide dimensions.
     *
     * @param dimension "x" or "y"
     * @return Slide size in microns
     */
    public int getSlideDimension(String dimension) {
        Integer size = getInteger("slide_size_um", dimension);
        if (size == null) {
            logger.warn("Slide {} dimension not configured, using default", dimension);
            return dimension.equals("x") ? 40000 : 20000;
        }
        return size;
    }

    /**
     * Strip a trailing magnification suffix ({@code _10x}, {@code _20X}, etc.) from a
     * modality id to get the family form. Family names may contain underscores
     * (e.g. {@code BF_IF}), so we only strip a terminal {@code _<digits><x|X>} segment.
     * Delegates to {@link HardwareKey#stripMagnificationSuffix} so the rule lives
     * in one place across the codebase.
     */
    private static String modalityFamily(String modality) {
        return HardwareKey.stripMagnificationSuffix(modality);
    }

    /**
     * Resolves the background_correction entry for a modality, trying the exact
     * key first and falling back to the family form (e.g. "ppm_20x" -> "ppm",
     * "BF_IF_10x" -> "BF_IF"). Config keys under background_correction use family
     * names without magnification; callers often pass magnification-suffixed variants.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> getBackgroundCorrectionEntry(String modality) {
        if (imageprocessingData == null || !imageprocessingData.containsKey("background_correction")) {
            return null;
        }
        Map<String, Object> bgCorrection = (Map<String, Object>) imageprocessingData.get("background_correction");
        if (bgCorrection == null || modality == null) {
            return null;
        }
        if (bgCorrection.containsKey(modality)) {
            return (Map<String, Object>) bgCorrection.get(modality);
        }
        String family = modalityFamily(modality);
        if (!family.equals(modality) && bgCorrection.containsKey(family)) {
            logger.debug("Resolved background_correction modality '{}' -> family '{}'", modality, family);
            return (Map<String, Object>) bgCorrection.get(family);
        }
        return null;
    }

    /**
     * The scope-wide background base folder, {@code background_correction.base_folder} in
     * imageprocessing_{microscope}.yml. Background profiles live under it ({@code <base>/profiles/<id>}).
     * Null when absent or blank: the LC-PolScope image-processing YAML declares it that way, and the
     * first tiled acquisition on that scope once died on an NPE here before reaching the server.
     */
    @SuppressWarnings("unchecked")
    public String getBackgroundBaseFolder() {
        if (imageprocessingData == null || !(imageprocessingData.get("background_correction") instanceof Map)) {
            return null;
        }
        Object folderValue =
                ((Map<String, Object>) imageprocessingData.get("background_correction")).get("base_folder");
        if (folderValue != null && !folderValue.toString().isBlank()) {
            return folderValue.toString();
        }
        logger.debug("No background_correction.base_folder in the imageprocessing config");
        return null;
    }

    /**
     * The folder backgrounds are resolved under for every modality: the active background
     * profile's folder, {@code <base>/profiles/<active id>}. Null when no base folder is
     * configured, no profile is active, or the active one does not exist; every caller treats
     * that as "no backgrounds collected". See {@link BackgroundProfiles}.
     */
    public String getBackgroundProfileFolder() {
        return BackgroundProfiles.activeFolder(getBackgroundBaseFolder());
    }

    /**
     * The scope-wide {@code imaging_profiles.<modality>} block of the imageprocessing YAML
     * (objective -> detector -> settings), or an empty map. Read-only view for copying the
     * scope-wide white balance into a background profile.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getScopeWideImagingProfiles(String modality) {
        if (imageprocessingData == null || !(imageprocessingData.get("imaging_profiles") instanceof Map<?, ?> all)) {
            return Map.of();
        }
        Object block = ((Map<String, Object>) all).get(modality);
        return block instanceof Map<?, ?> m ? java.util.Collections.unmodifiableMap((Map<String, Object>) m) : Map.of();
    }

    /**
     * A white balance value from the active background profile for one white balance mode,
     * or null when the profile keeps none (see {@link ProfileWhiteBalance}).
     *
     * @param wbMode "per_angle" or "simple"
     * @param settingPath the same path as in the imageprocessing YAML, e.g. "exposures_ms", "positive"
     */
    public Object getProfileWhiteBalanceSetting(
            String wbMode, String modality, String objective, String detector, String... settingPath) {
        java.io.File file =
                ProfileWhiteBalance.file(getBackgroundProfileFolder(), modality, objective, detector, wbMode);
        return file == null ? null : ProfileWhiteBalance.value(file, settingPath);
    }

    /**
     * Whether the active background profile keeps its own white balance for this mode, or the
     * scope-wide one is used. Always true for a mode or modality that keeps none per profile.
     */
    public boolean hasProfileWhiteBalance(String wbMode, String modality, String objective, String detector) {
        if (!ProfileWhiteBalance.appliesTo(modality, wbMode)) {
            return true;
        }
        return ProfileWhiteBalance.exists(getBackgroundProfileFolder(), modality, objective, detector, wbMode);
    }

    /**
     * Check if background correction is enabled for a modality.
     * Reads from imageprocessing_{microscope}.yml -> background_correction -> modality -> enabled
     * Falls back to the family key (e.g. "ppm" for "ppm_20x") if the exact modality key is absent.
     */
    public boolean isBackgroundCorrectionEnabled(String modality) {
        Map<String, Object> modalityBg = getBackgroundCorrectionEntry(modality);
        if (modalityBg != null && modalityBg.get("enabled") instanceof Boolean enabled) {
            logger.debug("Found background_correction.enabled in imageprocessing config for {}: {}", modality, enabled);
            return enabled;
        }
        return false;
    }

    /**
     * Get background correction method for a modality.
     * Reads from imageprocessing_{microscope}.yml -> background_correction -> modality -> method
     * Falls back to the family key (e.g. "ppm" for "ppm_20x") if the exact modality key is absent.
     * Returns null if not configured.
     */
    public String getBackgroundCorrectionMethod(String modality) {
        Map<String, Object> modalityBg = getBackgroundCorrectionEntry(modality);
        Object methodValue = modalityBg == null ? null : modalityBg.get("method");
        if (methodValue != null && !methodValue.toString().isBlank()) {
            String method = methodValue.toString();
            logger.debug("Found background_correction.method in imageprocessing config for {}: {}", modality, method);
            return method;
        }
        return null;
    }

    /**
     * Get the timestamp of the most recent white balance calibration change.
     *
     * <p>Uses the global {@code wb_last_modified} field at the detector profile level,
     * which is updated by ANY WB operation (per-angle or simple). This means any WB
     * change invalidates all background images regardless of mode.
     *
     * @param wbMode The WB mode protocol name (ignored -- all modes use global timestamp)
     * @param modality The modality name (e.g., "ppm")
     * @param objective The objective ID
     * @param detector The detector ID
     * @return ISO timestamp string, or null if not found
     */
    public String getWbCalibrationTimestamp(String wbMode, String modality, String objective, String detector) {
        if (imageprocessingData == null) {
            return null;
        }

        try {
            // The background profile's own white balance for this mode, when it has one.
            Object profileTs = getProfileWhiteBalanceSetting(wbMode, modality, objective, detector, "wb_last_modified");
            if (profileTs != null) {
                return profileTs.toString();
            }
            // Primary: global wb_last_modified at detector profile level
            // Set by ANY WB calibration (per-angle or simple)
            Object globalTs = getProfileSetting(modality, objective, detector, "wb_last_modified");
            if (globalTs != null) {
                return globalTs.toString();
            }

            // Fallback for configs written before wb_last_modified was added:
            // check mode-specific timestamps
            if ("simple".equals(wbMode)) {
                Object result = getProfileSetting(modality, objective, detector, "simple_wb", "last_calibrated");
                if (result != null) {
                    return result.toString();
                }
            }
        } catch (Exception e) {
            logger.debug("Error reading WB calibration timestamp for mode '{}': {}", wbMode, e.getMessage());
        }

        return null;
    }

    /**
     * Get the Z pixel size for a given objective.
     *
     * <p>Reads {@code pixel_size_z_um} from the objective config in YAML.
     * Returns empty if not configured (2D-only mode).
     *
     * @param objective The objective ID
     * @return Z pixel size in micrometers, or empty if not configured
     */
    public java.util.OptionalDouble getPixelSizeZ(String objective) {
        List<Map<String, Object>> objectives = getHardwareObjectives();
        if (objectives == null || objectives.isEmpty()) {
            return java.util.OptionalDouble.empty();
        }
        for (Map<String, Object> obj : objectives) {
            if (objective.equals(obj.get("id"))) {
                Object zPixelSize = obj.get("pixel_size_z_um");
                if (zPixelSize instanceof Number && ((Number) zPixelSize).doubleValue() > 0) {
                    return java.util.OptionalDouble.of(((Number) zPixelSize).doubleValue());
                }
                return java.util.OptionalDouble.empty();
            }
        }
        return java.util.OptionalDouble.empty();
    }

    /**
     * Get all available modality names.
     */
    public Set<String> getAvailableModalities() {
        Map<String, Object> modalities = getSection("modalities");
        if (modalities != null) {
            logger.debug("Found {} modalities: {}", modalities.size(), modalities.keySet());
            return modalities.keySet();
        }

        logger.warn("No modalities section found in configuration");
        return new HashSet<>();
    }

    /**
     * Check if a modality exists and is valid.
     */
    public boolean isValidModality(String modality) {
        if (modality == null || modality.isEmpty()) {
            return false;
        }

        Map<String, Object> modalityConfig = getSection("modalities", modality);
        return modalityConfig != null && modalityConfig.containsKey("type");
    }

    /**
     * Checks whether any configured modality has a rotation stage.
     * Used to avoid polling rotation angle on microscopes without one.
     *
     * @return true if at least one modality defines a rotation_stage device
     */
    @SuppressWarnings("unchecked")
    public boolean hasRotationStage() {
        Map<String, Object> modalities = getSection("modalities");
        if (modalities == null) {
            return false;
        }
        for (Map.Entry<String, Object> entry : modalities.entrySet()) {
            if (entry.getValue() instanceof Map) {
                Map<String, Object> mod = (Map<String, Object>) entry.getValue();
                Object rotStage = mod.get("rotation_stage");
                if (rotStage instanceof Map) {
                    Object device = ((Map<String, Object>) rotStage).get("device");
                    if (device != null && !device.toString().isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ========== CHANNEL LIBRARY METHODS (multi-channel modalities, e.g. widefield IF) ==========

    /**
     * Returns the channel library defined under {@code modalities.<modality>.channels}
     * as immutable {@link Channel} records.
     *
     * <p>Each channel entry in YAML must provide {@code id} and {@code exposure_ms}, and
     * may provide {@code display_name}, {@code mm_setup_presets} (list of group/preset
     * maps), and {@code device_properties} (list of device/property/value maps).
     *
     * @param modality the modality name as keyed in the {@code modalities} block
     *                 (e.g. {@code "Fluorescence"})
     * @return ordered list of channels, or empty list if none declared
     */
    @SuppressWarnings("unchecked")
    public List<Channel> getModalityChannels(String modality) {
        Map<String, Object> modalityConfig = getSection("modalities", modality);
        if (modalityConfig == null) {
            return List.of();
        }
        Object channelsObj = modalityConfig.get("channels");
        if (!(channelsObj instanceof List<?> channelList)) {
            return List.of();
        }
        List<Channel> result = new ArrayList<>(channelList.size());
        for (Object entry : channelList) {
            if (!(entry instanceof Map<?, ?> channelMap)) {
                continue;
            }
            Channel channel = parseChannel((Map<String, Object>) channelMap, modality);
            if (channel != null) {
                result.add(channel);
            }
        }
        return List.copyOf(result);
    }

    // ========== ACQUISITION PROFILE LOOKUP METHODS ==========

    /**
     * Returns all acquisition profile keys declared under {@code acquisition_profiles}.
     *
     * @return ordered set of profile keys, or an empty set if the section is absent
     */
    public Set<String> getAcquisitionProfileKeys() {
        Map<String, Object> profiles = getSection("acquisition_profiles");
        return profiles != null ? new LinkedHashSet<>(profiles.keySet()) : Set.of();
    }

    /**
     * Returns the acquisition profile keys whose {@code modality} field matches
     * the given modality name (case-insensitive).
     *
     * @param modality the modality name (e.g. {@code "Brightfield"})
     * @return ordered set of matching profile keys; empty if none
     */
    public Set<String> getProfileKeysForModality(String modality) {
        if (modality == null) {
            return Set.of();
        }
        Map<String, Object> profiles = getSection("acquisition_profiles");
        if (profiles == null) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (Map.Entry<String, Object> e : profiles.entrySet()) {
            if (e.getValue() instanceof Map<?, ?> profile) {
                Object mod = profile.get("modality");
                if (mod != null && mod.toString().equalsIgnoreCase(modality)) {
                    result.add(e.getKey());
                }
            }
        }
        return result;
    }

    /**
     * Returns the {@code modality} field of an acquisition profile.
     *
     * @param profileKey the acquisition profile key
     * @return the modality name, or {@code null} if the profile or field is absent
     */
    public String getProfileModality(String profileKey) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return null;
        }
        Object mod = profile.get("modality");
        return mod != null ? mod.toString() : null;
    }

    /**
     * Returns the scalar {@code illumination_intensity} declared on an acquisition
     * profile. This is the lamp/LED level the profile applies; for profile-based
     * fluorescence it is an LED master and per-channel intensity lives in
     * {@code channel_overrides} instead.
     *
     * @param profileKey the acquisition profile key
     * @return the intensity, or {@code null} if the profile or field is absent
     */
    public Double getProfileIlluminationIntensity(String profileKey) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return null;
        }
        Object v = profile.get("illumination_intensity");
        return (v instanceof Number n) ? n.doubleValue() : null;
    }

    /**
     * Returns the {@code detector} field of an acquisition profile.
     *
     * @param profileKey the acquisition profile key
     * @return the detector id, or {@code null} if the profile or field is absent
     */
    public String getProfileDetector(String profileKey) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return null;
        }
        Object v = profile.get("detector");
        return v != null ? v.toString() : null;
    }

    /**
     * Returns the {@code objective} field of an acquisition profile, if present.
     * Not all profiles pin an objective explicitly; {@link #resolveProfileKey} is
     * what callers use to walk in the other direction (objective id -> profile).
     *
     * @param profileKey the acquisition profile key
     * @return the objective id, or {@code null} if the profile or field is absent
     */
    public String getProfileObjective(String profileKey) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return null;
        }
        Object v = profile.get("objective");
        return v != null ? v.toString() : null;
    }

    /**
     * Returns the parfocality offset (signed microns) for an acquisition profile.
     * <p>The parfocal offset is a relative Z delta from the per-objective
     * reference profile (see {@link #getReferenceProfileForObjective(String)}).
     * When switching from profile A to profile B on the same objective, the
     * stage Z is shifted by {@code offset(B) - offset(A)} to maintain focus.
     * <p>Resolution order: sidecar {@code parfocality_{microscope}.yml}
     * {@code offsets:} map (calibrated values) takes precedence over the inline
     * {@code parfocal_offset_um} field on the main YAML profile entry. Returns
     * {@code null} when neither source declares an offset.
     *
     * @param profileKey the acquisition profile key
     * @return the offset in microns, or {@code null} if not declared
     */
    @SuppressWarnings("unchecked")
    public Double getProfileParfocalOffset(String profileKey) {
        if (profileKey == null) {
            return null;
        }
        // Sidecar wins.
        if (parfocalityData != null && parfocalityData.get("offsets") instanceof Map<?, ?> offsets) {
            Object v = ((Map<String, Object>) offsets).get(profileKey);
            if (v instanceof Number n) {
                return n.doubleValue();
            }
        }
        // Fall back to the inline value on the profile.
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return null;
        }
        Object v = profile.get("parfocal_offset_um");
        return (v instanceof Number n) ? n.doubleValue() : null;
    }

    /**
     * Returns the profile key designated as the parfocality reference (offset 0)
     * for the given objective. Resolution: sidecar
     * {@code reference_profile_per_objective:} map first, then the inline
     * {@code parfocality.reference_profile_per_objective:} top-level block in
     * the main YAML, then -- as a deterministic fallback -- the first profile
     * (in iteration order) whose {@code objective:} matches.
     *
     * @param objectiveId the objective id
     * @return the reference profile key, or {@code null} if no profile matches
     */
    @SuppressWarnings("unchecked")
    public String getReferenceProfileForObjective(String objectiveId) {
        if (objectiveId == null || objectiveId.isEmpty()) {
            return null;
        }
        // Sidecar override.
        if (parfocalityData != null
                && parfocalityData.get("reference_profile_per_objective") instanceof Map<?, ?> refs) {
            Object v = ((Map<String, Object>) refs).get(objectiveId);
            if (v != null) {
                return v.toString();
            }
        }
        // Main YAML inline reference.
        Map<String, Object> parfocalitySection = getSection("parfocality");
        if (parfocalitySection != null
                && parfocalitySection.get("reference_profile_per_objective") instanceof Map<?, ?> refs) {
            Object v = ((Map<String, Object>) refs).get(objectiveId);
            if (v != null) {
                return v.toString();
            }
        }
        // Fallback: first profile whose objective field matches.
        Map<String, Object> profiles = getSection("acquisition_profiles");
        if (profiles == null) {
            return null;
        }
        for (Map.Entry<String, Object> e : profiles.entrySet()) {
            if (e.getValue() instanceof Map<?, ?> profile) {
                Object obj = profile.get("objective");
                if (obj != null && objectiveId.equals(obj.toString())) {
                    return e.getKey();
                }
            }
        }
        return null;
    }

    /**
     * Returns the full map of calibrated parfocal offsets read from the sidecar
     * ({@code offsets:} block). Inline {@code parfocal_offset_um} values on
     * acquisition profiles are NOT included -- callers wanting a merged view
     * should iterate {@link #getAcquisitionProfileKeys()} and call
     * {@link #getProfileParfocalOffset(String)} per key.
     *
     * @return a defensive copy of the offsets map; empty when no sidecar exists
     */
    @SuppressWarnings("unchecked")
    public Map<String, Double> getCalibratedParfocalOffsets() {
        if (parfocalityData == null || !(parfocalityData.get("offsets") instanceof Map<?, ?> offsets)) {
            return Map.of();
        }
        Map<String, Double> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : ((Map<String, Object>) offsets).entrySet()) {
            if (e.getValue() instanceof Number n) {
                result.put(e.getKey(), n.doubleValue());
            }
        }
        return result;
    }

    /**
     * Returns the full reference-profile-per-objective map from the sidecar.
     * Empty when no sidecar exists or no references are recorded.
     */
    @SuppressWarnings("unchecked")
    public Map<String, String> getCalibratedReferenceProfilesPerObjective() {
        if (parfocalityData == null
                || !(parfocalityData.get("reference_profile_per_objective") instanceof Map<?, ?> refs)) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : ((Map<String, Object>) refs).entrySet()) {
            if (e.getValue() != null) {
                result.put(e.getKey(), e.getValue().toString());
            }
        }
        return result;
    }

    /**
     * Writes (or overwrites) the parfocality calibration sidecar
     * {@code parfocality_{microscope}.yml} next to the main config and reloads
     * the in-memory sidecar copy so subsequent reads see the new values without
     * a full {@link #reload()}.
     *
     * @param offsets per-profile signed Z offsets (microns). Null entries removed.
     * @param referenceProfilesPerObjective map of objective id -> reference
     *     profile key. May be empty.
     * @throws java.io.IOException if the sidecar cannot be written
     */
    public synchronized void saveParfocalityCalibration(
            Map<String, Double> offsets, Map<String, String> referenceProfilesPerObjective) throws IOException {
        if (configPath == null || configPath.isBlank()) {
            throw new IOException("No microscope config path set; cannot save parfocality sidecar");
        }
        File configFile = new File(configPath);
        File configDir = configFile.getParentFile();
        String microscopeName = extractMicroscopeName(configFile.getName());
        File sidecar = new File(configDir, "parfocality_" + microscopeName + ".yml");

        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("generated", java.time.LocalDateTime.now().toString());
        metadata.put("version", "1.0");
        metadata.put(
                "description",
                "Parfocality calibration offsets (relative Z deltas) per acquisition profile."
                        + " Switching from profile A to profile B on the same objective shifts"
                        + " stage Z by offsets[B] - offsets[A]. Reference profile per objective"
                        + " has offset 0 by convention.");
        data.put("metadata", metadata);
        if (referenceProfilesPerObjective != null && !referenceProfilesPerObjective.isEmpty()) {
            data.put("reference_profile_per_objective", new LinkedHashMap<>(referenceProfilesPerObjective));
        }
        if (offsets != null && !offsets.isEmpty()) {
            Map<String, Object> ordered = new LinkedHashMap<>();
            for (Map.Entry<String, Double> e : offsets.entrySet()) {
                if (e.getValue() != null) {
                    ordered.put(e.getKey(), e.getValue());
                }
            }
            data.put("offsets", ordered);
        }

        org.yaml.snakeyaml.DumperOptions opts = new org.yaml.snakeyaml.DumperOptions();
        opts.setDefaultFlowStyle(org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK);
        opts.setPrettyFlow(true);
        Yaml yaml = new Yaml(opts);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(sidecar), StandardCharsets.UTF_8)) {
            yaml.dump(data, w);
        }
        this.parfocalityData = data;
        logger.info("Saved parfocality calibration sidecar to: {}", sidecar.getAbsolutePath());
    }

    /**
     * Returns the {@code illumination} block declared on a modality, or {@code null}
     * if the modality declares no adjustable lamp. Presence of this block is the
     * config-level "there if it is there" signal -- a modality without it (e.g. PPM
     * brightfield) has no lamp control and lamp checks are skipped for it.
     *
     * @param modality the modality name as keyed in the {@code modalities} block
     * @return the illumination sub-map (device/label/intensity_property/...), or null
     */
    public Map<String, Object> getModalityIllumination(String modality) {
        if (modality == null) {
            return null;
        }
        return getSection("modalities", modality, "illumination");
    }

    /**
     * Resolves a (modality, objective) pair to a full {@code acquisition_profiles}
     * key. This is a deliberate Java mirror of the Python server's
     * {@code _resolve_background_profile_key} in
     * {@code microscope_command_server/acquisition/workflow.py} -- the two MUST
     * stay algorithmically identical so the {@code --profile} arg Java sends and
     * the fallback Python derives agree.
     *
     * <p>Java passes the bare modality name and the full objective id. The candidates are
     * the profiles for the camera in use (its {@code detector} field) plus those that name
     * no camera; all profiles when the camera is not known. Among them the first whose
     * {@code modality} field equals the modality (ignoring case) and whose {@code objective}
     * field equals the objective wins. Otherwise the key decides: an exact modality-only
     * key, then the longest {@code <modality>_<suffix>} whose suffix is a substring of the
     * objective id (case-insensitive), then a case-insensitive prefix match.
     *
     * @param modality  the bare modality name (e.g. {@code "Brightfield"})
     * @param objective the full objective id
     * @return the matched profile key, or {@code null} if none matches
     */
    public String resolveProfileKey(String modality, String objective) {
        String key = matchProfileKey(modality, objective);
        if (key == null && modality != null && !modality.isEmpty()) {
            Map<String, Object> profiles = getSection("acquisition_profiles");
            if (profiles != null && !profiles.isEmpty()) {
                logger.warn(
                        "Could not resolve acquisition profile for modality='{}' objective='{}'. Available: {}",
                        modality,
                        objective,
                        profiles.keySet());
            }
        }
        return key;
    }

    /** {@link #resolveProfileKey} without the warning, for callers that only ask. */
    private String matchProfileKey(String modality, String objective) {
        return matchProfileKey(getSection("acquisition_profiles"), modality, objective, activeDetectorQuietly());
    }

    /**
     * The camera in use for config writers, or null when no config is loaded or the camera is
     * not known (a writer then edits the shared values). Never warns.
     */
    public static String activeDetectorForWriting() {
        MicroscopeConfigManager m = instance;
        return m == null ? null : m.activeDetectorQuietly();
    }

    /** The camera in use as {@link #getActiveDetector} resolves it, without its warning. */
    private String activeDetectorQuietly() {
        Set<String> detectors = getHardwareDetectors();
        if (detectors.size() == 1) {
            return detectors.iterator().next();
        }
        String last = qupath.ext.qpsc.preferences.PersistentPreferences.getLastDetector();
        return last != null && detectors.contains(last) ? last : null;
    }

    /** True when a profile is for {@code detector}, names no camera, or the camera is not known. */
    private static boolean profileFitsDetector(Object profile, String detector) {
        if (detector == null || !(profile instanceof Map<?, ?> p)) {
            return true;
        }
        Object declared = p.get("detector");
        return declared == null || detector.equals(declared.toString());
    }

    /** The resolution rule of {@link #resolveProfileKey}, on given profiles and camera (pure; tested). */
    static String matchProfileKey(Map<String, Object> allProfiles, String modality, String objective, String detector) {
        if (modality == null || modality.isEmpty() || allProfiles == null || allProfiles.isEmpty()) {
            return null;
        }
        Map<String, Object> profiles = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : allProfiles.entrySet()) {
            if (profileFitsDetector(e.getValue(), detector)) {
                profiles.put(e.getKey(), e.getValue());
            }
        }
        // Strategy 0: the profile's own modality and objective fields.
        for (Map.Entry<String, Object> e : profiles.entrySet()) {
            if (e.getValue() instanceof Map<?, ?> p
                    && p.get("modality") != null
                    && p.get("objective") != null
                    && modality.equalsIgnoreCase(p.get("modality").toString())
                    && p.get("objective").toString().equals(objective)) {
                return e.getKey();
            }
        }
        // Strategy 1: exact match on modality alone.
        if (profiles.containsKey(modality)) {
            return modality;
        }
        String modalityPrefix = modality + "_";
        String objLower = (objective == null ? "" : objective).toLowerCase(Locale.ROOT);

        // Strategy 2: "<modality>_<suffix>" where suffix is a substring of the
        // objective id; prefer the longest matching suffix.
        int bestLen = -1;
        String bestKey = null;
        for (String key : profiles.keySet()) {
            if (!key.startsWith(modalityPrefix)) {
                continue;
            }
            String suffix = key.substring(modalityPrefix.length());
            if (!suffix.isEmpty() && objLower.contains(suffix.toLowerCase(Locale.ROOT)) && suffix.length() > bestLen) {
                bestLen = suffix.length();
                bestKey = key;
            }
        }
        if (bestKey != null) {
            return bestKey;
        }

        // Strategy 3: case-insensitive prefix fallback.
        String modalityPrefixLower = modalityPrefix.toLowerCase(Locale.ROOT);
        for (String key : profiles.keySet()) {
            if (!key.toLowerCase(Locale.ROOT).startsWith(modalityPrefixLower)) {
                continue;
            }
            String suffix = key.substring(modalityPrefix.length());
            if (!suffix.isEmpty() && objLower.contains(suffix.toLowerCase(Locale.ROOT))) {
                return key;
            }
        }
        return null;
    }

    /**
     * True when two cameras have the same configured pixel size on this objective, so a
     * camera identified from Micro-Manager's pixel size could be either of them.
     */
    private boolean samePixelSize(String objectiveId, String detectorA, String detectorB) {
        if (objectiveId == null) {
            return false;
        }
        Double a = getHardwarePixelSize(objectiveId, detectorA);
        Double b = getHardwarePixelSize(objectiveId, detectorB);
        return a != null && b != null && Math.abs(a - b) < DEFAULT_PIXEL_SIZE_TOLERANCE_UM;
    }

    /**
     * Says how an acquisition profile disagrees with the mounted hardware, or null when it
     * fits or the hardware is not known. A profile names its objective with an
     * {@code objective} field or, by convention, with the suffix after its modality
     * ({@code Brightfield_20x}); it is wrong for the mounted objective when that names another
     * objective, or when {@link #resolveProfileKey} picks a different profile of the same
     * modality for it (a {@code _60x} profile on the water 60x objective that has its own).
     * A profile's {@code detector} field must equal the mounted camera, unless the two cameras
     * have the same pixel size on that objective (the pixel size cannot tell them apart).
     *
     * @param profileKey  the {@code acquisition_profiles} key
     * @param objectiveId the mounted objective, e.g. from {@link #findHardwareByPixelSize}; null if unknown
     * @param detectorId  the active camera; null if unknown
     */
    public String profileHardwareMismatch(String profileKey, String objectiveId, String detectorId) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return null;
        }
        List<String> problems = new ArrayList<>();
        if (objectiveId != null && !objectiveId.isBlank()) {
            Object declared = profile.get("objective");
            Object profModality = profile.get("modality");
            if (declared != null) {
                if (!declared.toString().equals(objectiveId)) {
                    problems.add("is for objective " + declared);
                }
            } else if (profModality != null) {
                String modality = profModality.toString();
                String suffix = profileKey.toLowerCase(Locale.ROOT).startsWith(modality.toLowerCase(Locale.ROOT) + "_")
                        ? profileKey.substring(modality.length() + 1)
                        : "";
                String fit = matchProfileKey(modality, objectiveId);
                if (!suffix.isEmpty()
                        && !objectiveId.toLowerCase(Locale.ROOT).contains(suffix.toLowerCase(Locale.ROOT))) {
                    problems.add("is for a " + suffix + " objective");
                } else if (fit != null && !fit.equals(profileKey)) {
                    problems.add("is not the profile for this objective (" + fit + " is)");
                }
            }
        }
        Object declaredDetector = profile.get("detector");
        if (detectorId != null
                && !detectorId.isBlank()
                && declaredDetector != null
                && !declaredDetector.toString().equals(detectorId)
                && !samePixelSize(objectiveId, declaredDetector.toString(), detectorId)) {
            problems.add("uses camera " + declaredDetector);
        }
        if (problems.isEmpty()) {
            return null;
        }
        return "Profile " + profileKey + " " + String.join(" and ", problems) + "; the microscope reports objective "
                + objectiveId + (detectorId != null ? " and camera " + detectorId : "");
    }

    /**
     * Returns the list of channel ids declared under
     * {@code acquisition_profiles.<profile>.channels} (optional filter list).
     * If absent, the caller should use all channels from the modality library.
     */
    @SuppressWarnings("unchecked")
    public List<String> getProfileChannelIds(String profileKey) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return List.of();
        }
        Object idsObj = profile.get("channels");
        if (!(idsObj instanceof List<?> idList)) {
            return List.of();
        }
        List<String> result = new ArrayList<>(idList.size());
        for (Object id : idList) {
            if (id != null) {
                result.add(id.toString());
            }
        }
        return List.copyOf(result);
    }

    /**
     * Returns per-channel overrides declared under
     * {@code acquisition_profiles.<profile>.channel_overrides} as a map keyed by
     * channel id. Values are the raw sub-maps so callers can pull whichever keys
     * (exposure_ms, etc.) they support.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Map<String, Object>> getProfileChannelOverrides(String profileKey) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return Map.of();
        }
        Object overridesObj = profile.get("channel_overrides");
        if (!(overridesObj instanceof Map<?, ?> overridesMap)) {
            return Map.of();
        }
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : overridesMap.entrySet()) {
            if (e.getKey() != null && e.getValue() instanceof Map<?, ?> sub) {
                result.put(e.getKey().toString(), (Map<String, Object>) sub);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Resolves the effective channel list for an acquisition profile.
     *
     * <p>Looks up the profile's modality, pulls the modality-level channel library,
     * filters it by the profile's optional {@code channels:} list (if present), and
     * applies per-channel {@code channel_overrides} (currently {@code exposure_ms}).
     * Returns an empty list if the profile is not channel-based (no library or no
     * effective channels after filtering).
     *
     * @param profileKey acquisition profile key (e.g. {@code "Fluorescence_20x"})
     * @return ordered, resolved channel list ready for the workflow to use
     */
    public List<Channel> getChannelsForProfile(String profileKey) {
        Map<String, Object> profile = getSection("acquisition_profiles", profileKey);
        if (profile == null) {
            return List.of();
        }
        Object modalityObj = profile.get("modality");
        if (modalityObj == null) {
            return List.of();
        }
        String modalityName = modalityObj.toString();
        List<Channel> library = getModalityChannels(modalityName);
        if (library.isEmpty()) {
            return List.of();
        }

        List<String> profileIds = getProfileChannelIds(profileKey);
        Map<String, Map<String, Object>> overrides = getProfileChannelOverrides(profileKey);

        // Filter by profile subset if declared; otherwise use full library order.
        List<Channel> selected;
        if (profileIds.isEmpty()) {
            selected = library;
        } else {
            Map<String, Channel> byId = new LinkedHashMap<>();
            for (Channel c : library) {
                byId.put(c.id(), c);
            }
            selected = new ArrayList<>(profileIds.size());
            for (String id : profileIds) {
                Channel c = byId.get(id);
                if (c == null) {
                    logger.warn(
                            "Profile '{}' references unknown channel id '{}' (not in modalities.{}.channels); skipping",
                            profileKey,
                            id,
                            modalityName);
                    continue;
                }
                selected.add(c);
            }
        }

        if (overrides.isEmpty()) {
            return List.copyOf(selected);
        }

        // Apply overrides (exposure_ms and device_properties). Each override yields a new Channel.
        List<Channel> result = new ArrayList<>(selected.size());
        for (Channel c : selected) {
            Map<String, Object> override = overrides.get(c.id());
            if (override == null) {
                result.add(c);
                continue;
            }
            double exposure = c.defaultExposureMs();
            Object expObj = override.get("exposure_ms");
            if (expObj instanceof Number n) {
                exposure = n.doubleValue();
            }
            // A 0 (or negative) exposure override marks the channel as unused
            // for this profile. Skip it -- the Channel constructor rejects a
            // non-positive exposure, and downstream callers treat an absent
            // channel as "not in use" (the unused-channel rule).
            if (exposure <= 0) {
                logger.info(
                        "Profile '{}' channel '{}' has exposure_ms={}; treating as unused and skipping",
                        profileKey,
                        c.id(),
                        exposure);
                continue;
            }
            List<PropertyWrite> mergedProperties =
                    mergeDevicePropertyOverrides(c.properties(), override.get("device_properties"), c.id(), profileKey);
            // Preserve intensityProperty so currentIntensityValue() still works
            // on overridden channels (the unused-channel rule depends on it).
            result.add(new Channel(
                    c.id(),
                    c.displayName(),
                    exposure,
                    c.presets(),
                    mergedProperties,
                    c.intensityProperty(),
                    c.settleMs()));
        }
        return List.copyOf(result);
    }

    /**
     * Merges profile-level {@code device_properties} overrides into a channel's
     * library-level device property list. Matching semantics (by (device, property)):
     *
     * <ul>
     *   <li>If the override matches an existing library entry, replace its value
     *       in place (preserving list order).</li>
     *   <li>If the override does not match any existing entry, append it at the
     *       end of the list.</li>
     * </ul>
     *
     * <p>This lets a profile like {@code BF_IF_10x} tune the BF channel's
     * transmitted-lamp intensity without having to redeclare the entire channel.
     *
     * @param libraryProperties immutable list of PropertyWrites from the modality channel library
     * @param overrideObj       raw YAML object from {@code channel_overrides.<id>.device_properties}
     *                          (expected to be a List of Maps); may be null / absent
     * @param channelIdForLog   channel id, for warning messages
     * @param profileKeyForLog  profile key, for warning messages
     * @return merged list (a new mutable ArrayList if overrides were applied, otherwise the original)
     */
    @SuppressWarnings("unchecked")
    private List<PropertyWrite> mergeDevicePropertyOverrides(
            List<PropertyWrite> libraryProperties,
            Object overrideObj,
            String channelIdForLog,
            String profileKeyForLog) {
        if (!(overrideObj instanceof List<?> overrideList) || overrideList.isEmpty()) {
            return libraryProperties;
        }
        List<PropertyWrite> merged = new ArrayList<>(libraryProperties);
        for (Object entry : overrideList) {
            if (!(entry instanceof Map<?, ?> pm)) {
                continue;
            }
            Object device = pm.get("device");
            Object property = pm.get("property");
            Object value = pm.get("value");
            if (device == null || property == null || value == null) {
                logger.warn(
                        "Profile '{}' channel '{}' device_properties override has missing "
                                + "device/property/value; skipping: {}",
                        profileKeyForLog,
                        channelIdForLog,
                        pm);
                continue;
            }
            String deviceStr = device.toString();
            String propertyStr = property.toString();
            String valueStr = value.toString();
            int matchIdx = -1;
            for (int i = 0; i < merged.size(); i++) {
                PropertyWrite existing = merged.get(i);
                if (existing.device().equals(deviceStr) && existing.property().equals(propertyStr)) {
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx >= 0) {
                merged.set(matchIdx, new PropertyWrite(deviceStr, propertyStr, valueStr));
            } else {
                merged.add(new PropertyWrite(deviceStr, propertyStr, valueStr));
            }
        }
        return merged;
    }

    @SuppressWarnings("unchecked")
    private Channel parseChannel(Map<String, Object> channelMap, String modalityForLog) {
        Object idObj = channelMap.get("id");
        if (idObj == null || idObj.toString().isBlank()) {
            logger.warn("Skipping channel in modalities.{}.channels with missing 'id'", modalityForLog);
            return null;
        }
        String id = idObj.toString();
        String displayName =
                channelMap.containsKey("display_name") ? String.valueOf(channelMap.get("display_name")) : id;

        Object exposureObj = channelMap.get("exposure_ms");
        if (!(exposureObj instanceof Number)) {
            logger.warn(
                    "Skipping channel '{}' in modalities.{}.channels: missing or non-numeric 'exposure_ms'",
                    id,
                    modalityForLog);
            return null;
        }
        double exposureMs = ((Number) exposureObj).doubleValue();

        List<PresetRef> presets = new ArrayList<>();
        Object presetsObj = channelMap.get("mm_setup_presets");
        if (presetsObj instanceof List<?> presetList) {
            for (Object p : presetList) {
                if (p instanceof Map<?, ?> pm) {
                    Object group = pm.get("group");
                    Object preset = pm.get("preset");
                    if (group != null && preset != null) {
                        presets.add(new PresetRef(group.toString(), preset.toString()));
                    }
                }
            }
        }

        List<PropertyWrite> properties = new ArrayList<>();
        Object propsObj = channelMap.get("device_properties");
        if (propsObj instanceof List<?> propList) {
            for (Object p : propList) {
                if (p instanceof Map<?, ?> pm) {
                    Object device = pm.get("device");
                    Object property = pm.get("property");
                    Object value = pm.get("value");
                    if (device != null && property != null && value != null) {
                        properties.add(new PropertyWrite(device.toString(), property.toString(), value.toString()));
                    }
                }
            }
        }

        double settleMs = 0;
        Object settleObj = channelMap.get("settle_ms");
        if (settleObj instanceof Number) {
            settleMs = ((Number) settleObj).doubleValue();
        }

        // Optional pointer into `device_properties` marking the primary intensity knob.
        // When present, the channel-picker UI exposes that entry as a per-channel
        // intensity spinner. Missing or malformed => no intensity control (null).
        PropertyRef intensityProperty = null;
        Object intensityObj = channelMap.get("intensity_property");
        if (intensityObj instanceof Map<?, ?> intensityMap) {
            Object dev = intensityMap.get("device");
            Object prop = intensityMap.get("property");
            if (dev != null && prop != null) {
                try {
                    intensityProperty = new PropertyRef(dev.toString(), prop.toString());
                } catch (IllegalArgumentException e) {
                    logger.warn(
                            "Ignoring malformed intensity_property on channel '{}' in modalities.{}: {}",
                            id,
                            modalityForLog,
                            e.getMessage());
                }
            }
        }

        try {
            return new Channel(id, displayName, exposureMs, presets, properties, intensityProperty, settleMs);
        } catch (IllegalArgumentException e) {
            logger.warn(
                    "Skipping invalid channel '{}' in modalities.{}.channels: {}", id, modalityForLog, e.getMessage());
            return null;
        }
    }

    /**
     * Get slide dimensions.
     * Returns null array if not configured.
     */
    public int[] getSlideSize() {
        Integer width = getInteger("slide_size_um", "x");
        Integer height = getInteger("slide_size_um", "y");

        if (width == null || height == null) {
            logger.error("Slide size not configured");
            return null;
        }

        return new int[] {width, height};
    }

    /**
     * Load scanner-specific configuration.
     * This loads a separate YAML file for scanner configurations.
     */
    public Map<String, Object> loadScannerConfig(String scannerName) {
        logger.debug("Loading scanner config for: {}", scannerName);

        if (this.configPath == null) {
            logger.error("Cannot determine scanner config path - configPath not set");
            return new HashMap<>();
        }

        java.io.File configDir = new java.io.File(this.configPath).getParentFile();
        java.io.File scannerFile = new java.io.File(configDir, "config_" + scannerName + ".yml");

        if (!scannerFile.exists()) {
            logger.error("Scanner config not found: {}", scannerFile.getAbsolutePath());
            return new HashMap<>();
        }

        return YamlMaps.loadYamlFile(scannerFile.getAbsolutePath());
    }

    /**
     * Get macro pixel size for a scanner.
     * Returns -1 if not found.
     */
    public double getScannerMacroPixelSize(String scannerName) {
        Map<String, Object> scannerConfig = loadScannerConfig(scannerName);
        Double pixelSize = YamlMaps.getYamlDouble(scannerConfig, "macro", "pixel_size_um");

        if (pixelSize == null || pixelSize <= 0) {
            logger.error("No valid macro pixel size for scanner: {}", scannerName);
            return -1;
        }

        return pixelSize;
    }

    /**
     * Get scanner crop bounds if cropping is required.
     * Returns null if no cropping needed or bounds incomplete.
     */
    public Map<String, Integer> getScannerCropBounds(String scannerName) {
        Map<String, Object> scannerConfig = loadScannerConfig(scannerName);

        Boolean requiresCropping = YamlMaps.getYamlBoolean(scannerConfig, "macro", "requires_cropping");
        if (requiresCropping == null || !requiresCropping) {
            return null;
        }

        Map<String, Integer> bounds = new HashMap<>();
        bounds.put("x_min", YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "x_min_px"));
        bounds.put("x_max", YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "x_max_px"));
        bounds.put("y_min", YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "y_min_px"));
        bounds.put("y_max", YamlMaps.getYamlInteger(scannerConfig, "macro", "slide_bounds", "y_max_px"));

        if (bounds.values().stream().anyMatch(Objects::isNull)) {
            logger.error("Incomplete crop bounds for scanner: {} - some values are null", scannerName);
            return null;
        }

        return bounds;
    }

    /**
     * Get all stage limits as a convenient structure.
     */
    public Map<String, Double> getAllStageLimits() {
        Map<String, Double> limits = new HashMap<>();

        for (String axis : Arrays.asList("x", "y", "z")) {
            for (String type : Arrays.asList("low", "high")) {
                String key = axis + "_" + type;
                Double limit = getDouble("stage", "limits", axis + "_um", type);
                if (limit == null) {
                    logger.error("Stage limit {} not found", key);
                    return null;
                }
                limits.put(key, limit);
            }
        }

        logger.debug("Retrieved all stage limits: {}", limits);
        return limits;
    }

    /**
     * Validate that all required configuration sections exist.
     * Returns list of missing sections.
     *
     * <p>SYNC: The required keys checked here must match the structure defined in
     * {@link qupath.ext.qpsc.config.ConfigSchema}. When adding new required
     * keys, also update ConfigSchema, the Setup Wizard steps, and the bundled
     * YAML templates in resources/qupath/ext/qpsc/templates/.
     */
    public List<String> validateConfiguration() {
        List<String> errors = new ArrayList<>();

        // Check detailed required configuration keys
        Set<String[]> required = Set.of(
                // Basic microscope info
                new String[] {"microscope", "name"},
                new String[] {"microscope", "type"},

                // Stage configuration - used for bounds checking
                new String[] {"stage", "limits", "x_um", "low"},
                new String[] {"stage", "limits", "x_um", "high"},
                new String[] {"stage", "limits", "y_um", "low"},
                new String[] {"stage", "limits", "y_um", "high"},
                new String[] {"stage", "limits", "z_um", "low"},
                new String[] {"stage", "limits", "z_um", "high"},

                // Core sections
                new String[] {"modalities"},
                new String[] {"hardware"},
                new String[] {"slide_size_um"});

        // First check the basic required keys
        var missing = validateRequiredKeys(required);
        if (!missing.isEmpty()) {
            errors.addAll(missing.stream().map(arr -> String.join(".", arr)).toList());
        }

        // Check modalities section
        Set<String> availableModalities = getAvailableModalities();
        if (availableModalities.isEmpty()) {
            errors.add("No modalities defined in configuration");
        }

        // Check hardware section
        errors.addAll(validateHardwareSection(availableModalities));

        // Check PPM-specific requirements if PPM modality is present
        if (availableModalities.contains("ppm")) {
            errors.addAll(validatePPMConfiguration());
        }

        if (!errors.isEmpty()) {
            logger.error("Configuration validation failed. Errors: {}", errors);
        } else {
            logger.info("Configuration validation passed");
        }

        return errors;
    }

    /**
     * Validates the hardware section for completeness and consistency.
     */
    private List<String> validateHardwareSection(Set<String> availableModalities) {
        List<String> errors = new ArrayList<>();

        // Check hardware.objectives
        List<Map<String, Object>> objectives = getHardwareObjectives();
        if (objectives.isEmpty()) {
            errors.add("No objectives defined in hardware configuration");
            return errors;
        }

        // Check hardware.detectors
        Set<String> detectors = getHardwareDetectors();
        if (detectors.isEmpty()) {
            errors.add("No detectors defined in hardware configuration");
            return errors;
        }

        // Validate each objective has required fields
        for (Map<String, Object> objective : objectives) {
            String objectiveId = (String) objective.get("id");
            if (objectiveId == null || objectiveId.isBlank()) {
                errors.add("Objective missing required 'id' field");
                continue;
            }

            // Check pixel_size_xy_um exists
            Object pixelSizeMap = objective.get("pixel_size_xy_um");
            if (!(pixelSizeMap instanceof Map)) {
                errors.add(String.format("Objective %s missing pixel_size_xy_um mapping", objectiveId));
                continue;
            }

            // Check pixel sizes exist for all detectors
            @SuppressWarnings("unchecked")
            Map<String, Object> pixelSizes = (Map<String, Object>) pixelSizeMap;
            for (String detectorId : detectors) {
                Object pixelSize = pixelSizes.get(detectorId);
                if (!(pixelSize instanceof Number) || ((Number) pixelSize).doubleValue() <= 0) {
                    errors.add(String.format(
                            "Objective %s missing valid pixel size for detector %s", objectiveId, detectorId));
                }
            }
        }

        // Validate each detector exists in resources
        Map<String, Object> detectorSection = getMergedDetectorSection();
        for (String detectorId : detectors) {
            if (detectorSection == null || !detectorSection.containsKey(detectorId)) {
                errors.add(
                        String.format("Detector %s not found in config id_detector or resources_LOCI.yml", detectorId));
                continue;
            }

            // Validate detector dimensions
            @SuppressWarnings("unchecked")
            Map<String, Object> detectorData = (Map<String, Object>) detectorSection.get(detectorId);
            Integer width = detectorData != null && detectorData.get("width_px") instanceof Number
                    ? ((Number) detectorData.get("width_px")).intValue()
                    : null;
            Integer height = detectorData != null && detectorData.get("height_px") instanceof Number
                    ? ((Number) detectorData.get("height_px")).intValue()
                    : null;

            if (width == null || height == null || width <= 0 || height <= 0) {
                errors.add(String.format(
                        "Detector %s has invalid dimensions: width=%s, height=%s", detectorId, width, height));
            }
        }

        // Validate exposure settings exist for at least one modality/objective/detector combo
        boolean hasValidExposures = false;
        for (String modality : availableModalities) {
            for (Map<String, Object> objective : objectives) {
                String objectiveId = (String) objective.get("id");
                if (objectiveId == null) continue;

                for (String detectorId : detectors) {
                    Map<String, Object> exposures = getModalityExposures(modality, objectiveId, detectorId);
                    if (exposures != null && !exposures.isEmpty()) {
                        hasValidExposures = true;
                        logger.debug("Valid exposure settings found for {}/{}/{}", modality, objectiveId, detectorId);
                        break;
                    }
                }
                if (hasValidExposures) break;
            }
            if (hasValidExposures) break;
        }

        if (!hasValidExposures) {
            errors.add(
                    "No valid exposure settings found in imageprocessing config for any modality/objective/detector combination");
        }

        // Validate autofocus settings exist for each objective (from external autofocus file)
        for (Map<String, Object> objective : objectives) {
            String objectiveId = (String) objective.get("id");
            if (objectiveId == null) continue;

            Map<String, Object> autofocus = getAutofocusParams(objectiveId);
            if (autofocus != null) {
                Integer nSteps = getAutofocusIntParam(objectiveId, "n_steps");
                Integer searchRange = getAutofocusIntParam(objectiveId, "search_range_um");

                if (nSteps == null || nSteps <= 0 || searchRange == null || searchRange <= 0) {
                    logger.warn(
                            "Incomplete autofocus configuration for objective {}: n_steps={}, search_range_um={}",
                            objectiveId,
                            nSteps,
                            searchRange);
                    // Not an error - autofocus is optional
                }
            }
        }

        return errors;
    }

    /**
     * Validates PPM-specific configuration requirements.
     */
    private List<String> validatePPMConfiguration() {
        List<String> errors = new ArrayList<>();

        // Check rotation stage
        String rotationDevice = getString("modalities", "ppm", "rotation_stage", "device");
        if (rotationDevice == null) {
            errors.add("PPM modality missing rotation stage configuration");
        }

        // Check rotation angles
        List<Object> rotationAngles = getList("modalities", "ppm", "rotation_angles");
        if (rotationAngles == null || rotationAngles.isEmpty()) {
            errors.add("PPM modality missing rotation angles");
        }

        return errors;
    }

    /**
     * Gets the camera_type field from the detector's resource entry.
     * Known values today: "jai" (3-CCD prism RGB), "generic" (typically mono
     * sCMOS or debayered Bayer), "laser_scanning" (PMT).
     *
     * @param detectorId The detector identifier (e.g., "LOCI_DETECTOR_JAI_001")
     * @return the lowercase camera_type string, or null if unset/unknown
     */
    @SuppressWarnings("unchecked")
    public String getDetectorCameraType(String detectorId) {
        if (detectorId == null || detectorId.isEmpty()) {
            return null;
        }
        Map<String, Object> detectorSection = getMergedDetectorSection();
        if (detectorSection == null || !detectorSection.containsKey(detectorId)) {
            return null;
        }
        Map<String, Object> detectorData = (Map<String, Object>) detectorSection.get(detectorId);
        if (detectorData == null) {
            return null;
        }
        Object type = detectorData.get("camera_type");
        return (type instanceof String) ? ((String) type).toLowerCase(Locale.ROOT) : null;
    }

    /**
     * Determines if a detector requires debayering based on configuration or detector properties.
     *
     * @param detectorId The detector identifier (e.g., "LOCI_DETECTOR_JAI_001")
     * @return true if debayering is required, false otherwise
     */
    public boolean detectorRequiresDebayering(String detectorId) {
        logger.debug("Checking debayering requirement for detector: {}", detectorId);

        Map<String, Object> detectorSection = getMergedDetectorSection();
        if (detectorSection == null || !detectorSection.containsKey(detectorId)) {
            logger.warn("Detector {} not found in resources, defaulting to requires debayering", detectorId);
            return true;
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> detectorData = (Map<String, Object>) detectorSection.get(detectorId);

        // First check for explicit configuration
        Object debayerFlag = detectorData.get("requires_debayering");
        if (debayerFlag instanceof Boolean) {
            boolean requires = (Boolean) debayerFlag;
            logger.debug("Detector {} has explicit debayering flag: {}", detectorId, requires);
            return requires;
        }

        // Default to requiring debayering for standard Bayer pattern sensors
        logger.debug(
                "Detector {} defaulting to no deBayering as there is no indication for this in the config file",
                detectorId);
        return false;
    }

    // --- Per-detector optical flip ---

    /**
     * Gets a boolean property from a detector's resource configuration.
     *
     * @param detectorId  The detector identifier (e.g., "LOCI_DETECTOR_JAI_001")
     * @param property    The property name (e.g., "flip_x", "requires_debayering")
     * @param defaultValue Value to return if property is missing
     * @return The property value, or defaultValue if not found
     */
    @SuppressWarnings("unchecked")
    private boolean getDetectorBooleanProperty(String detectorId, String property, boolean defaultValue) {
        Map<String, Object> detectorSection = getMergedDetectorSection();
        if (detectorSection == null || !detectorSection.containsKey(detectorId)) {
            return defaultValue;
        }
        Map<String, Object> detectorData = (Map<String, Object>) detectorSection.get(detectorId);
        Object flag = detectorData != null ? detectorData.get(property) : null;
        return (flag instanceof Boolean) ? (Boolean) flag : defaultValue;
    }

    /**
     * Gets the optical flip-X setting for a detector.
     * <p>
     * Optical flip is a property of the light path between the sample and this
     * specific detector. Different detectors on the same microscope may have
     * different flip states (e.g., a brightfield camera may be flipped relative
     * to a laser scanning detector because they use different optical paths).
     * <p>
     * This is NOT stage axis inversion (stageInvertedX/Y), which is a separate
     * hardware property.
     *
     * @param detectorId The detector identifier (e.g., "LOCI_DETECTOR_JAI_001")
     * @return true if detector requires X flip, false otherwise (default false)
     */
    public boolean getDetectorFlipX(String detectorId) {
        return getDetectorBooleanProperty(detectorId, "flip_x", false);
    }

    /**
     * Gets the optical flip-Y setting for a detector.
     *
     * @param detectorId The detector identifier (e.g., "LOCI_DETECTOR_JAI_001")
     * @return true if detector requires Y flip, false otherwise (default false)
     * @see #getDetectorFlipX(String)
     */
    public boolean getDetectorFlipY(String detectorId) {
        return getDetectorBooleanProperty(detectorId, "flip_y", false);
    }

    /**
     * Check if the specified detector is a JAI 3-CCD camera.
     * JAI cameras support per-channel exposure control for white balance calibration.
     *
     * @param detectorId The detector identifier (e.g., "LOCI_DETECTOR_JAI_001")
     * @return true if this is a JAI camera, false otherwise
     */
    public boolean isJAICamera(String detectorId) {
        if (detectorId == null || detectorId.isEmpty()) {
            return false;
        }

        // Check by ID convention first (fast path)
        if (detectorId.toUpperCase(Locale.ROOT).contains("JAI")) {
            logger.debug("Detector {} identified as JAI camera by ID convention", detectorId);
            return true;
        }

        // Alternative: check manufacturer field in resources_LOCI.yml
        try {
            Map<String, Object> detectorSection = getMergedDetectorSection();
            if (detectorSection != null && detectorSection.containsKey(detectorId)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> detectorData = (Map<String, Object>) detectorSection.get(detectorId);
                if (detectorData != null) {
                    String manufacturer = (String) detectorData.get("manufacturer");
                    if ("JAI".equalsIgnoreCase(manufacturer)) {
                        logger.debug("Detector {} identified as JAI camera by manufacturer field", detectorId);
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("Could not check manufacturer for detector: {}", detectorId);
        }

        return false;
    }

    /**
     * Determines whether a detector produces color output.
     *
     * <p>A detector is "color" if it is a JAI 3-CCD prism camera, or a Bayer
     * sensor that gets debayered. A "laser_scanning" (PMT) detector and a plain
     * monochrome sCMOS are NOT color. This mirrors the inference in
     * {@code AcquisitionSpaceCheck} and is the shared gate for features that are
     * only meaningful on a color camera (e.g. white-balance calibration/presets).
     *
     * <p>Resolves entirely from config -- no live frame or socket connection is
     * required, so it is safe to call during UI construction.
     *
     * @param detectorId The detector identifier
     * @return true if the detector produces color output, false for monochrome
     *         (or when the detector is unknown/unset)
     */
    public boolean isColorDetector(String detectorId) {
        if (detectorId == null || detectorId.isEmpty()) {
            return false;
        }
        if (isJAICamera(detectorId)) {
            return true;
        }
        String type = getDetectorCameraType(detectorId);
        if ("laser_scanning".equals(type)) {
            return false;
        }
        // "generic" and unset fall through to the debayer flag: a debayered Bayer
        // sensor is color, a plain monochrome sCMOS (no requires_debayering) is not.
        return detectorRequiresDebayering(detectorId);
    }

    // ========== HARDWARE SECTION ACCESS METHODS ==========

    /**
     * Get the list of available objectives from the hardware section.
     *
     * @return List of objective configuration maps, or empty list if not found
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> getHardwareObjectives() {
        List<Object> objectives = getList("hardware", "objectives");
        if (objectives == null) {
            logger.warn("No objectives found in hardware section");
            return Collections.emptyList();
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Object obj : objectives) {
            if (obj instanceof Map) {
                result.add((Map<String, Object>) obj);
            }
        }
        return result;
    }

    /**
     * Get the list of available detector IDs from the hardware section.
     *
     * @return Set of detector IDs, or empty set if not found
     */
    public Set<String> getHardwareDetectors() {
        List<Object> detectors = getList("hardware", "detectors");
        if (detectors == null) {
            logger.warn("No detectors found in hardware section");
            return Collections.emptySet();
        }

        Set<String> result = new LinkedHashSet<>();
        for (Object obj : detectors) {
            if (obj instanceof String) {
                result.add((String) obj);
            }
        }
        return result;
    }

    /**
     * Get pixel size for a specific objective/detector combination from the hardware section.
     *
     * @param objectiveId The objective ID
     * @param detectorId The detector ID
     * @return Pixel size in microns, or null if not found
     */
    @SuppressWarnings("unchecked")
    public Double getHardwarePixelSize(String objectiveId, String detectorId) {
        List<Map<String, Object>> objectives = getHardwareObjectives();

        for (Map<String, Object> objective : objectives) {
            String id = (String) objective.get("id");
            if (objectiveId.equals(id)) {
                Object pixelSizeMap = objective.get("pixel_size_xy_um");
                if (pixelSizeMap instanceof Map) {
                    Object pixelSize = ((Map<String, Object>) pixelSizeMap).get(detectorId);
                    if (pixelSize instanceof Number) {
                        return ((Number) pixelSize).doubleValue();
                    }
                }
            }
        }

        logger.debug(
                "No pixel size found in hardware section for objective {} with detector {}", objectiveId, detectorId);
        return null;
    }

    /**
     * Result of a live pixel-size lookup: which (objective, detector) the configured
     * pixel-size table matched against a measured value.
     */
    public record HardwareSelection(String objectiveId, String detectorId) {}

    /**
     * Default tolerance (in um) for matching a measured MicroManager pixel size against
     * the per-(objective,detector) pixel-size table.
     */
    public static final double DEFAULT_PIXEL_SIZE_TOLERANCE_UM = 0.001;

    /**
     * Match a measured pixel size against the configured per-(objective, detector) pixel-size
     * table. Returns the first hardware combination whose YAML pixel size is within
     * {@code tolerance} um of the measured value.
     *
     * <p>This is the single source of truth for "which objective/detector is currently
     * mounted" -- it is more reliable than {@link PersistentPreferences#getLastObjective()},
     * which only reflects the last-saved user choice (often stale when the user swaps
     * objectives without going through the Acquisition Wizard).
     *
     * @param measuredPixelSizeUm The pixel size reported by MicroManager (um/px). Must be > 0.
     * @param tolerance Match tolerance in um. Use {@link #DEFAULT_PIXEL_SIZE_TOLERANCE_UM}
     *                  unless you have a reason to relax it.
     * @return The matched (objective, detector) pair, or empty if nothing matches.
     */
    public Optional<HardwareSelection> findHardwareByPixelSize(double measuredPixelSizeUm, double tolerance) {
        if (measuredPixelSizeUm <= 0) {
            return Optional.empty();
        }
        Set<String> objectives = getAvailableObjectives();
        Set<String> detectors = getHardwareDetectors();
        if (objectives.isEmpty() || detectors.isEmpty()) {
            return Optional.empty();
        }
        for (String obj : objectives) {
            for (String det : detectors) {
                Double cfgPx = getHardwarePixelSize(obj, det);
                if (cfgPx != null && Math.abs(cfgPx - measuredPixelSizeUm) < tolerance) {
                    return Optional.of(new HardwareSelection(obj, det));
                }
            }
        }
        return Optional.empty();
    }

    // ========== METHODS FOR UI DROPDOWNS ==========

    /**
     * Get available objectives on this microscope.
     * With the simplified hardware configuration, all objectives are available for all modalities.
     *
     * @return Set of objective IDs available on this microscope
     */
    /**
     * The Micro-Manager preset that selects an objective, from the optional
     * {@code hardware.objectives[].mm_preset: {group, preset, motorized}} entry.
     *
     * @param group the Micro-Manager ConfigGroup, exactly as named in that lab's configuration
     * @param preset the preset within it
     * @param motorized true when applying the preset moves hardware (a motorized turret), which
     *     QPSC confirms first; false for a labeling device that moves nothing. An entry that
     *     does not say is treated as motorized.
     */
    public record ObjectiveMmPreset(String group, String preset, boolean motorized) {}

    /**
     * The objective's {@code mm_preset} entry, or null when it has none (the default: QPSC
     * then never touches Micro-Manager's objective selection). Group and preset names are not
     * standard across labs, so nothing is assumed when the entry is missing or incomplete.
     */
    public ObjectiveMmPreset getObjectiveMmPreset(String objectiveId) {
        if (objectiveId == null) {
            return null;
        }
        for (Map<String, Object> objective : getHardwareObjectives()) {
            if (!objectiveId.equals(objective.get("id"))) {
                continue;
            }
            if (!(objective.get("mm_preset") instanceof Map<?, ?> entry)) {
                return null;
            }
            Object group = entry.get("group");
            Object preset = entry.get("preset");
            if (group == null
                    || preset == null
                    || group.toString().isBlank()
                    || preset.toString().isBlank()) {
                logger.warn("Objective {}: mm_preset needs both group and preset; ignoring it", objectiveId);
                return null;
            }
            boolean motorized = !(entry.get("motorized") instanceof Boolean b) || b;
            return new ObjectiveMmPreset(group.toString(), preset.toString(), motorized);
        }
        return null;
    }

    public Set<String> getAvailableObjectives() {
        logger.debug("Finding available objectives");

        Set<String> objectives = new LinkedHashSet<>();
        List<Map<String, Object>> hardwareObjectives = getHardwareObjectives();

        if (hardwareObjectives.isEmpty()) {
            logger.warn("No objectives found in hardware configuration");
            return objectives;
        }

        // With simplified hardware config, all objectives are available for all modalities
        for (Map<String, Object> objectiveConfig : hardwareObjectives) {
            String id = (String) objectiveConfig.get("id");
            if (id != null) {
                objectives.add(id);
            }
        }

        logger.debug("Found {} objectives: {}", objectives.size(), objectives);
        return objectives;
    }

    /**
     * Get available detectors on this microscope.
     * With the simplified hardware configuration, all detectors are available for all
     * modality+objective combinations.
     *
     * @return Set of detector IDs available on this microscope
     */
    public Set<String> getAvailableDetectors() {
        logger.debug("Finding available detectors");

        // With simplified hardware config, all detectors are available for all combinations
        Set<String> detectors = getHardwareDetectors();

        logger.debug("Found {} detectors: {}", detectors.size(), detectors);
        return detectors;
    }

    /**
     * Resolve the "active" detector for code paths that historically picked
     * {@code getAvailableDetectors().iterator().next()} as a stand-in for user
     * intent. That pattern is unsafe: the iteration order tracks hash bucket layout, so adding a
     * second detector silently retargets writes (WB calibration, background
     * collection paths) to the wrong YAML profile.
     *
     * <p>Resolution order:
     * <ol>
     *   <li>If {@code getHardwareDetectors()} declares exactly one detector,
     *       return it (no ambiguity to resolve).</li>
     *   <li>If {@code PersistentPreferences.getLastDetector()} matches a
     *       known detector, return it (the user picked it most recently in
     *       a dialog).</li>
     *   <li>Otherwise return {@code null} -- callers MUST handle this by
     *       prompting the user or refusing to proceed. Returning the first
     *       hash-iterated entry is exactly the bug we are escaping.</li>
     * </ol>
     *
     * <p>Read-only diagnostic / logging sites that just need <em>some</em>
     * detector for a debug message can keep using the iterator-first pattern;
     * this helper exists for code that will write to a detector-keyed YAML
     * section, build a detector-keyed file path, persist a preset under a
     * detector-keyed key, or otherwise commit user intent.
     *
     * @return the active detector ID, or {@code null} if it cannot be
     *         resolved unambiguously
     */
    public String getActiveDetector() {
        Set<String> detectors = getHardwareDetectors();
        if (detectors == null || detectors.isEmpty()) {
            logger.warn("getActiveDetector: no hardware detectors declared in config");
            return null;
        }
        if (detectors.size() == 1) {
            return detectors.iterator().next();
        }
        try {
            String last = qupath.ext.qpsc.preferences.PersistentPreferences.getLastDetector();
            if (last != null && !last.isEmpty() && detectors.contains(last)) {
                return last;
            }
        } catch (Exception e) {
            logger.debug("getActiveDetector: PersistentPreferences lookup failed: {}", e.getMessage());
        }
        logger.warn(
                "getActiveDetector: {} detectors available {} but none recorded in "
                        + "PersistentPreferences.getLastDetector(); refusing to guess",
                detectors.size(),
                detectors);
        return null;
    }
    /**
     * Check if white balance is enabled for a specific modality/objective/detector combination.
     *
     * @param modality The modality name
     * @param objective The objective ID
     * @param detector The detector ID
     * @return true if white balance is enabled, false otherwise
     */
    public boolean isWhiteBalanceEnabled(String modality, String objective, String detector) {
        Object wbSetting = getProfileSetting(modality, objective, detector, "white_balance", "enabled");

        if (wbSetting instanceof Boolean) {
            return (Boolean) wbSetting;
        }

        // Default to true if not specified
        logger.debug(
                "No white balance setting found for {}/{}/{}, defaulting to enabled", modality, objective, detector);
        return true;
    }

    /**
     * Get white balance gains for a specific modality/objective/detector combination.
     *
     * @param modality The modality name
     * @param objective The objective ID
     * @param detector The detector ID
     * @return Map of angle to RGB gains, or null if not found
     */
    @SuppressWarnings("unchecked")
    public Map<String, Map<String, Double>> getWhiteBalanceGains(String modality, String objective, String detector) {
        Object wbGains = getProfileSetting(modality, objective, detector, "white_balance", "gains");

        if (wbGains instanceof Map<?, ?>) {
            return (Map<String, Map<String, Double>>) wbGains;
        }

        return null;
    }
    /**
     * Get friendly names for objectives from the resources file.
     *
     * @param objectiveIds Set of objective IDs to get names for
     * @return Map of objective ID to friendly name
     */
    public Map<String, String> getObjectiveFriendlyNames(Set<String> objectiveIds) {
        Map<String, String> friendlyNames = new HashMap<>();
        Map<String, Object> objectiveSection = getResourceSection("id_objective_lens");

        if (objectiveSection != null) {
            for (String objectiveId : objectiveIds) {
                if (objectiveSection.containsKey(objectiveId)) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> objData = (Map<String, Object>) objectiveSection.get(objectiveId);
                    String name = (String) objData.get("name");
                    if (name != null) {
                        friendlyNames.put(objectiveId, name);
                    } else {
                        friendlyNames.put(objectiveId, objectiveId); // fallback
                    }
                }
            }
        }

        return friendlyNames;
    }

    /**
     * Get friendly names for detectors from the resources file.
     *
     * @param detectorIds Set of detector IDs to get names for
     * @return Map of detector ID to friendly name
     */
    public Map<String, String> getDetectorFriendlyNames(Set<String> detectorIds) {
        Map<String, String> friendlyNames = new HashMap<>();
        Map<String, Object> detectorSection = getMergedDetectorSection();

        if (detectorSection != null) {
            for (String detectorId : detectorIds) {
                if (detectorSection.containsKey(detectorId)) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> detData = (Map<String, Object>) detectorSection.get(detectorId);
                    String name = (String) detData.get("name");
                    if (name != null) {
                        friendlyNames.put(detectorId, name);
                    } else {
                        friendlyNames.put(detectorId, detectorId); // fallback
                    }
                }
            }
        }

        return friendlyNames;
    }

    /**
     * Validate that a modality+objective+detector combination exists in the configuration.
     *
     * @param modalityName The base modality name
     * @param objectiveId The objective ID
     * @param detectorId The detector ID
     * @return true if this combination is valid (all components exist in config)
     */
    public boolean isValidModalityObjectiveDetectorCombination(
            String modalityName, String objectiveId, String detectorId) {
        return isValidHardwareCombination(modalityName, objectiveId, detectorId);
    }

    /**
     * Returns the filesystem path to the currently loaded microscope YAML config.
     *
     * @return the config path string
     */
    public String getConfigPath() {
        return configPath;
    }

    /**
     * Returns the autofocus strategy bound to a given modality in the v2
     * {@code autofocus_<scope>.yml} schema, or {@code null} if the YAML is v1,
     * the file is missing, or the modality has no binding. Used by the
     * acquisition dialog's Advanced panel to pre-select the AF strategy
     * dropdown to whatever the YAML says for the selected modality.
     *
     * <p>Modality lookup uses the same longest-prefix-wins, case-insensitive
     * matching as the Python-side v2 loader, so {@code Fluorescence_10x} maps
     * to the {@code fluorescence} binding (or {@code fl} if that prefix is
     * the longer match).
     *
     * @param modality the modality key (profile name or base modality name)
     * @return strategy name from the binding (e.g. {@code sparse_signal}),
     *         or {@code null} when unavailable
     */
    @SuppressWarnings("unchecked")
    public String getAutofocusStrategyForModality(String modality) {
        if (modality == null || modality.isBlank() || configPath == null) return null;
        File configFile = new File(configPath);
        if (!configFile.exists()) return null;
        File configDir = configFile.getParentFile();
        String microscopeName = extractMicroscopeName(configFile.getName());
        File autofocusFile = new File(configDir, "autofocus_" + microscopeName + ".yml");
        if (!autofocusFile.exists()) return null;
        try {
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(Files.newInputStream(autofocusFile.toPath()));
            if (data == null) return null;
            Object schemaVersionObj = data.get("schema_version");
            int schemaVersion = (schemaVersionObj instanceof Number) ? ((Number) schemaVersionObj).intValue() : 1;
            if (schemaVersion < 2) return null;
            Object modalitiesObj = data.get("modalities");
            if (!(modalitiesObj instanceof Map)) return null;
            Map<String, Object> modalityBindings = (Map<String, Object>) modalitiesObj;
            String modalityLower = modality.toLowerCase(Locale.ROOT);
            String bestMatchKey = null;
            int bestLen = 0;
            for (String key : modalityBindings.keySet()) {
                String keyLower = key.toLowerCase(Locale.ROOT);
                if (modalityLower.startsWith(keyLower) && keyLower.length() > bestLen) {
                    bestMatchKey = key;
                    bestLen = keyLower.length();
                }
            }
            if (bestMatchKey == null) return null;
            Object bindingObj = modalityBindings.get(bestMatchKey);
            if (!(bindingObj instanceof Map)) return null;
            Map<String, Object> binding = (Map<String, Object>) bindingObj;
            Object strategy = binding.get("strategy");
            return strategy == null ? null : strategy.toString();
        } catch (Exception e) {
            logger.debug("Could not read AF strategy binding for modality '{}': {}", modality, e.getMessage());
            return null;
        }
    }

    /**
     * Copies all loaded microscope configuration files into a
     * {@code microscope_configurations/} subdirectory of the given project directory.
     * <p>
     * Files copied (if they exist):
     * <ul>
     *   <li>Main microscope config (e.g. config_PPM.yml)</li>
     *   <li>Shared LOCI resources (resources_LOCI.yml)</li>
     *   <li>External autofocus config (autofocus_{microscope}.yml)</li>
     *   <li>External imageprocessing config (imageprocessing_{microscope}.yml)</li>
     * </ul>
     *
     * @param projectDir the QuPath project directory (parent of .qpproj file)
     */
    public void copyConfigsToProject(Path projectDir) {
        Path destDir = projectDir.resolve("microscope_configurations");
        try {
            Files.createDirectories(destDir);
        } catch (IOException e) {
            logger.warn("Failed to create microscope_configurations directory: {}", e.getMessage());
            return;
        }

        File configFile = new File(configPath);
        if (!configFile.exists()) {
            logger.warn("Config file does not exist, cannot copy: {}", configPath);
            return;
        }

        // Collect all config files that should be copied
        List<File> filesToCopy = new ArrayList<>();
        filesToCopy.add(configFile);

        // Shared LOCI resources
        String resPath = computeResourcePath(configPath);
        File resFile = new File(resPath);
        if (resFile.exists()) {
            filesToCopy.add(resFile);
        }

        // External autofocus and imageprocessing configs
        String microscopeName = extractMicroscopeName(configFile.getName());
        File configDir = configFile.getParentFile();
        File autofocusFile = new File(configDir, "autofocus_" + microscopeName + ".yml");
        if (autofocusFile.exists()) {
            filesToCopy.add(autofocusFile);
        }
        File imgprocFile = new File(configDir, "imageprocessing_" + microscopeName + ".yml");
        if (imgprocFile.exists()) {
            filesToCopy.add(imgprocFile);
        }

        // Copy each file
        int copied = 0;
        for (File src : filesToCopy) {
            try {
                Path dest = destDir.resolve(src.getName());
                Files.copy(src.toPath(), dest, StandardCopyOption.REPLACE_EXISTING);
                copied++;
            } catch (IOException e) {
                logger.warn("Failed to copy config file {}: {}", src.getName(), e.getMessage());
            }
        }

        logger.info("Copied {} microscope config files to {}", copied, destDir);
    }
}
