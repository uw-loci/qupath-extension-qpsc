package qupath.ext.qpsc.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import qupath.ext.qpsc.config.BundledScopeInstaller.Bundle;

/**
 * Verifies the microscope configs that ship inside the JAR: the "Offline / Analysis"
 * placeholder and the demo microscope.
 *
 * <p>This is the authoritative correctness check for the shipped YAML: it copies the actual
 * classpath resources (the same ones {@link BundledScopeInstaller} extracts) into a temp
 * directory, loads them through {@link MicroscopeConfigManager}, and asserts that
 * {@link MicroscopeConfigManager#validateConfiguration()} returns no errors and the right
 * flag is set. If a bundled config ever drifts out of sync with the validation rules, this
 * fails on the build machine instead of on a fresh install.
 */
class BundledScopeConfigTest {

    @TempDir
    Path tempDir;

    private void copyResource(String resource, Path dest) throws IOException {
        try (InputStream is = BundledScopeConfigTest.class.getResourceAsStream(resource)) {
            assertNotNull(is, "Bundled resource missing from classpath: " + resource);
            Files.copy(is, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private MicroscopeConfigManager extractAndLoad(Bundle bundle) throws IOException {
        Path config = tempDir.resolve(bundle.configFileName());
        copyResource(bundle.resourceBase() + bundle.configFileName(), config);
        for (String sidecar : bundle.sidecars()) {
            copyResource(bundle.resourceBase() + sidecar, tempDir.resolve(sidecar));
        }
        Path resourcesDir = tempDir.resolve("resources");
        Files.createDirectories(resourcesDir);
        // Exactly what the installer does: the bundle's own resources file if it ships one,
        // else the shared LOCI template.
        String own = bundle.ownResources();
        String resources = BundledScopeConfigTest.class.getResource(own) != null
                ? own
                : "/qupath/ext/qpsc/templates/" + BundledScopeInstaller.RESOURCES_FILENAME;
        copyResource(resources, resourcesDir.resolve(BundledScopeInstaller.RESOURCES_FILENAME));

        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(config.toString());
        mgr.reload(config.toString());
        return mgr;
    }

    @ParameterizedTest
    @EnumSource(Bundle.class)
    void everyBundledConfigValidatesClean(Bundle bundle) throws IOException {
        MicroscopeConfigManager mgr = extractAndLoad(bundle);
        List<String> errors = mgr.validateConfiguration();
        assertTrue(errors.isEmpty(), bundle + " config should validate clean but had errors: " + errors);

        // Both ship a complete stage.streaming_af block so a fresh extract is NOT
        // auto-migrated (and rewritten) on first load.
        assertEquals(
                Boolean.FALSE,
                mgr.getBoolean("stage", "streaming_af", "enabled"),
                bundle + " should ship streaming_af.enabled: false to avoid first-load migration");
    }

    @Test
    void offlineIsThePlaceholderAndNotTheDemo() throws IOException {
        MicroscopeConfigManager mgr = extractAndLoad(Bundle.OFFLINE);
        assertTrue(mgr.isOfflineScope(), "Offline config should report isOfflineScope() == true");
        assertFalse(mgr.isDemoScope(), "Offline config must not read as the demo scope");
    }

    @Test
    void demoIsAcquisitionCapableAndNotThePlaceholder() throws IOException {
        MicroscopeConfigManager mgr = extractAndLoad(Bundle.DEMO);
        assertTrue(mgr.isDemoScope(), "Demo config should report isDemoScope() == true");
        assertFalse(mgr.isOfflineScope(), "Demo config must not be analysis-only: acquisition is the point");
        // The demo server's devices carry Micro-Manager Demo adapter names, and the config
        // must name the same ones or the server cannot build its camera and stage.
        @SuppressWarnings("unchecked")
        Map<String, Object> demoCamera =
                (Map<String, Object>) mgr.getMergedDetectorSection().get("DEMO_CAMERA");
        assertNotNull(demoCamera, "DEMO_CAMERA should arrive through the bundle's own resources file");
        assertEquals("DCam", demoCamera.get("device"));
        assertEquals("DStage", mgr.getString("stage", "z_stage"));
        assertTrue(mgr.getAvailableModalities().contains("Brightfield"), "demo should offer Brightfield");
        // The demo ships its own resources file and defines its hardware ONLY there: the
        // server replaces the config's id_* sections with that file's, so an inline copy
        // would be the one that silently disagrees.
        assertNotNull(BundledScopeConfigTest.class.getResource(Bundle.DEMO.ownResources()), "demo resources file");
        String configText = Files.readString(tempDir.resolve(Bundle.DEMO.configFileName()));
        assertFalse(configText.contains("\nid_detector:"), "no inline id_detector in config_Demo.yml");
        assertFalse(configText.contains("\nid_objective_lens:"), "no inline id_objective_lens in config_Demo.yml");
    }

    @Test
    @SuppressWarnings("unchecked")
    void demoOffersBrightfieldFluorescenceAndLcPolScopeOnTwoCameras() throws IOException {
        MicroscopeConfigManager mgr = extractAndLoad(Bundle.DEMO);
        assertTrue(mgr.getAvailableModalities().containsAll(List.of("Brightfield", "Fluorescence", "lcpolscope")));
        Map<String, Object> mono =
                (Map<String, Object>) mgr.getMergedDetectorSection().get("DEMO_MONO_CAMERA");
        assertNotNull(mono, "the mono camera arrives through the bundle's resources file");
        assertEquals("DMonoCam", mono.get("device"));
        assertEquals("DEMO_MONO_CAMERA", mgr.getString("acquisition_profiles", "Fluorescence_10x", "detector"));
        assertEquals("DEMO_MONO_CAMERA", mgr.getString("acquisition_profiles", "lcpolscope_10x", "detector"));
        assertEquals("DEMO_CAMERA", mgr.getString("acquisition_profiles", "Brightfield_10x", "detector"));
        assertTrue(
                qupath.ext.qpsc.modality.lcpolscope.LCPolScopeModalityHandler.isLcPolScope("lcpolscope"),
                "the demo's lcpolscope modality must reach the LC-PolScope handler");
    }

    /**
     * The shipped LC palette has the structure a calibration produces (polscope_library's
     * compensator model): the swing states repeat the extinction LC-A on three states and the
     * extinction LC-B on three, and each swing is the configured swing.
     */
    @Test
    @SuppressWarnings("unchecked")
    void demoLcPaletteLooksLikeACalibration() throws IOException {
        MicroscopeConfigManager mgr = extractAndLoad(Bundle.DEMO);
        List<Map<String, Object>> states = (List<Map<String, Object>>)
                mgr.getSection("modalities", "lcpolscope").get("channels");
        assertEquals(5, states.size());
        double[][] ab = new double[5][2];
        for (int i = 0; i < 5; i++) {
            for (Map<String, Object> p :
                    (List<Map<String, Object>>) states.get(i).get("device_properties")) {
                if ("MeadowlarkLC".equals(p.get("device"))) {
                    int k = String.valueOf(p.get("property")).contains("LC-A") ? 0 : 1;
                    ab[i][k] = ((Number) p.get("value")).doubleValue();
                }
            }
        }
        double swing = ((Number) mgr.getSection("modalities", "lcpolscope", "reconstruction")
                        .get("swing_waves"))
                .doubleValue();
        int sameA = 0;
        int sameB = 0;
        for (int i = 1; i < 5; i++) {
            if (ab[i][0] == ab[0][0]) {
                sameA++;
                assertEquals(swing, Math.abs(ab[i][1] - ab[0][1]), 1e-9, "State" + i + " swings LC-B");
            }
            if (ab[i][1] == ab[0][1]) {
                sameB++;
                assertEquals(swing, Math.abs(ab[i][0] - ab[0][0]), 1e-9, "State" + i + " swings LC-A");
            }
        }
        assertEquals(2, sameA, "two swing states keep the extinction LC-A");
        assertEquals(2, sameB, "two swing states keep the extinction LC-B");
    }

    @Test
    void anObjectiveWithoutMmPresetIsLeftAlone() throws IOException {
        MicroscopeConfigManager mgr = extractAndLoad(Bundle.DEMO);
        assertNull(mgr.getObjectiveMmPreset("DEMO_OBJECTIVE_10X"), "opt-in: no entry, no preset");
        assertNull(mgr.getObjectiveMmPreset(null));
    }

    @Test
    void mmPresetIsReadAndAMissingMotorizedKeyMeansAsk() throws IOException {
        Path cfg = tempDir.resolve("config_T.yml");
        Files.writeString(cfg, """
                microscope: {name: T}
                hardware:
                  objectives:
                  - id: LABEL
                    mm_preset: {group: Objective Lens, preset: 20x, motorized: false}
                  - id: TURRET
                    mm_preset: {group: Objective, preset: 20X}
                  - id: BROKEN
                    mm_preset: {group: Objective}
                """);
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(cfg.toString());
        mgr.reload(cfg.toString());
        var label = mgr.getObjectiveMmPreset("LABEL");
        assertEquals("Objective Lens", label.group());
        assertEquals("20x", label.preset());
        assertFalse(label.motorized());
        assertTrue(mgr.getObjectiveMmPreset("TURRET").motorized(), "unstated means motorized: ask first");
        assertNull(mgr.getObjectiveMmPreset("BROKEN"), "incomplete entries are ignored");
    }

    @Test
    void bundleVersionDefaultsToOne() {
        assertEquals(1, BundledScopeInstaller.bundleVersion("microscope:\n  name: Demo\n"));
        assertEquals(1, BundledScopeInstaller.bundleVersion(null));
        assertEquals(7, BundledScopeInstaller.bundleVersion("microscope:\n  bundle_version: 7  # note\n"));
    }

    @Test
    void aCurrentDemoBundleKeepsItsEdits() throws IOException {
        Path config = BundledScopeInstaller.installIn(Bundle.DEMO, tempDir).config();
        Files.writeString(config, Files.readString(config) + "\n# edited\n");
        BundledScopeInstaller.Installation again = BundledScopeInstaller.installIn(Bundle.DEMO, tempDir);
        assertNull(again.setAside(), "nothing to replace");
        assertEquals(config, again.config());
        Path againPath = again.config();
        assertTrue(Files.readString(againPath).contains("# edited"), "a current bundle is never overwritten");
        try (var listing = Files.list(config.getParent())) {
            assertTrue(listing.noneMatch(p -> p.getFileName().toString().startsWith("previous-")));
        }
    }

    @Test
    void anOutdatedDemoBundleIsSetAsideAndReplaced() throws IOException {
        Path dir = tempDir.resolve(Bundle.DEMO.dirName());
        Files.createDirectories(dir.resolve("resources"));
        // A version-1 bundle: no bundle_version key, one modality.
        Files.writeString(dir.resolve(Bundle.DEMO.configFileName()), "microscope:\n  name: Demo\n  demo: true\n");
        Files.writeString(dir.resolve("imageprocessing_Demo.yml"), "imaging_profiles: {}\n");
        Files.writeString(
                dir.resolve("resources").resolve(BundledScopeInstaller.RESOURCES_FILENAME), "id_detector: {}\n");
        Files.writeString(dir.resolve("notes.txt"), "mine");

        BundledScopeInstaller.Installation installed = BundledScopeInstaller.installIn(Bundle.DEMO, tempDir);
        Path config = installed.config();
        assertNotNull(installed.setAside(), "the caller is told to reload");

        assertTrue(BundledScopeInstaller.bundleVersion(Files.readString(config)) >= 2, "the new bundle is written");
        assertTrue(Files.readString(config).contains("lcpolscope"));
        Path previous = installed.setAside();
        assertTrue(previous.getFileName().toString().startsWith("previous-"));
        assertTrue(
                Files.readString(previous.resolve(Bundle.DEMO.configFileName())).contains("name: Demo"));
        assertTrue(Files.exists(previous.resolve("imageprocessing_Demo.yml")));
        assertTrue(Files.exists(previous.resolve("resources").resolve(BundledScopeInstaller.RESOURCES_FILENAME)));
        assertEquals("mine", Files.readString(dir.resolve("notes.txt")), "other files stay where they are");
    }

    @Test
    void bundlePathsAreRecognisedOnlyAtTheirOwnLocation() {
        assertTrue(BundledScopeInstaller.isBundleConfigPath(
                Bundle.OFFLINE, "/x/qpsc-offline-microscope/config_Offline.yml"));
        assertTrue(BundledScopeInstaller.isBundleConfigPath(Bundle.DEMO, "/x/qpsc-demo-microscope/config_Demo.yml"));
        // Each bundle recognizes only its own folder and filename.
        assertFalse(
                BundledScopeInstaller.isBundleConfigPath(Bundle.DEMO, "/x/qpsc-offline-microscope/config_Offline.yml"));
        assertFalse(
                BundledScopeInstaller.isBundleConfigPath(Bundle.OFFLINE, "/x/qpsc-demo-microscope/config_Demo.yml"));
        // A real scope at a normal location must not be mistaken for either.
        assertFalse(BundledScopeInstaller.isBundleConfigPath(Bundle.OFFLINE, "/configs/config_OWS3.yml"));
        assertFalse(BundledScopeInstaller.isBundleConfigPath(Bundle.OFFLINE, "/somewhere/else/config_Offline.yml"));
        assertFalse(BundledScopeInstaller.isBundleConfigPath(Bundle.OFFLINE, ""));
        assertFalse(BundledScopeInstaller.isBundleConfigPath(Bundle.OFFLINE, null));
    }

    @Test
    void bundleNamesDriveSidecarResolution() {
        assertEquals("config_Demo.yml", Bundle.DEMO.configFileName());
        assertEquals("/qupath/ext/qpsc/templates/demo/", Bundle.DEMO.resourceBase());
        assertTrue(Bundle.DEMO.sidecars().contains("autofocus_Demo.yml"), "the demo ships an autofocus sidecar");
        assertEquals("/qupath/ext/qpsc/templates/offline/", Bundle.OFFLINE.resourceBase());
    }

    /**
     * The demo's Stage Map overview must cover exactly the virtual slide: its top-left corner at
     * (-x/2, -y/2) of slide_size_um and its pixel count times pixel_size_um equal to the slide
     * size. A re-render at another pixel size or slide size that forgets the config shows the
     * map in the wrong place.
     */
    @Test
    void theDemoOverviewImageCoversTheVirtualSlide() throws IOException {
        MicroscopeConfigManager mgr = extractAndLoad(Bundle.DEMO);
        String file = mgr.getString("stage_map", "overview_image", "file");
        double px = mgr.getDouble("stage_map", "overview_image", "pixel_size_um");
        double xMin = mgr.getDouble("stage_map", "overview_image", "x_min_um");
        double yMin = mgr.getDouble("stage_map", "overview_image", "y_min_um");
        double slideX = mgr.getDouble("slide_size_um", "x");
        double slideY = mgr.getDouble("slide_size_um", "y");
        assertTrue(Bundle.DEMO.sidecars().contains(file), "the overview image ships with the bundle");

        java.awt.image.BufferedImage image =
                javax.imageio.ImageIO.read(tempDir.resolve(file).toFile());
        assertNotNull(image, file + " is a readable image");
        assertEquals(-slideX / 2, xMin, 1e-6);
        assertEquals(-slideY / 2, yMin, 1e-6);
        assertEquals(slideX, image.getWidth() * px, 1e-6);
        assertEquals(slideY, image.getHeight() * px, 1e-6);
    }
}
