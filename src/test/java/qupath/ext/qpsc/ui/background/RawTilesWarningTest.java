package qupath.ext.qpsc.ui.background;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.qpsc.acquisition.AcquisitionConfigurationBuilder;
import qupath.ext.qpsc.background.BackgroundProfiles;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.model.FlatfieldMethod;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.ui.style.FxSupport;

/**
 * Background correction method "none" saves raw tiles: the operator confirms first, Cancel is the
 * default and starts nothing, and a run with nobody present proceeds with a log line.
 */
class RawTilesWarningTest {

    @TempDir
    Path tempDir;

    private FlatfieldMethod savedMethod;
    private String savedActiveProfile;
    private final List<String> asked = new ArrayList<>();

    @BeforeEach
    void savePrefs() {
        savedMethod = PersistentPreferences.getFlatfieldMethod();
        savedActiveProfile = PersistentPreferences.getActiveBackgroundProfile();
    }

    @AfterEach
    void restorePrefs() {
        PersistentPreferences.setFlatfieldMethod(savedMethod);
        PersistentPreferences.setActiveBackgroundProfile(savedActiveProfile);
    }

    private boolean confirm(boolean rawTiles, boolean unattended, boolean answer) {
        return RawTilesWarning.confirm(rawTiles, "brightfield", () -> unattended, modality -> {
            asked.add(modality);
            return answer;
        });
    }

    @Test
    void aCorrectedRunIsNotAsked() {
        assertTrue(confirm(false, false, false));
        assertEquals(List.of(), asked);
    }

    @Test
    void aRawRunIsAskedAndCancelStartsNothing() {
        assertFalse(confirm(true, false, false));
        assertEquals(List.of("brightfield"), asked);
    }

    @Test
    void aConfirmedRawRunGoesOn() {
        assertTrue(confirm(true, false, true));
        assertEquals(List.of("brightfield"), asked);
    }

    @Test
    void anUnattendedRawRunGoesOnWithoutADialog() {
        assertTrue(confirm(true, true, false));
        assertEquals(List.of(), asked);
    }

    @Test
    void cancelIsTheDefaultButtonAndTheTitleIsItsOwn() throws Exception {
        FxSupport.startToolkit();
        fx(() -> {
            Dialog<ButtonType> dialog = RawTilesWarning.buildDialog("brightfield", false);
            Button proceed = (Button) dialog.getDialogPane().lookupButton(RawTilesWarning.PROCEED);
            Button cancel = (Button) dialog.getDialogPane().lookupButton(RawTilesWarning.CANCEL);
            assertTrue(cancel.isDefaultButton(), "Enter cancels");
            assertTrue(cancel.isCancelButton(), "Escape cancels");
            assertFalse(proceed.isDefaultButton(), "Enter does not start the raw run");
            assertEquals("Raw Tiles - No Flat-Field Correction", dialog.getTitle());
            assertEquals(2, dialog.getDialogPane().getButtonTypes().size());
            return null;
        });
    }

    @Test
    void theRuleReadsTheConfiguredMethodAndTheModality() throws IOException {
        MicroscopeConfigManager mgr = load(FlatfieldMethod.BACKGROUND);
        assertTrue(AcquisitionConfigurationBuilder.savesRawTiles(mgr, "brightfield", "DET_DUMMY", false));
        assertFalse(
                AcquisitionConfigurationBuilder.savesRawTiles(mgr, "ppm", "DET_DUMMY", false),
                "'divide' is a corrected run");
        assertFalse(
                AcquisitionConfigurationBuilder.savesRawTiles(mgr, "lcpolscope", "DET_DUMMY", false),
                "LC-PolScope builds its images from the background whatever the method says");

        MicroscopeConfigManager off = load(FlatfieldMethod.NONE);
        assertFalse(
                AcquisitionConfigurationBuilder.savesRawTiles(off, "brightfield", "DET_DUMMY", false),
                "with background correction switched off in the dialog there is no method to warn about");
    }

    /**
     * The server ignores a flat-field profile sent with method "none" (raw wins), so QPSC must
     * never send the two together, and a raw run names no background either.
     */
    @Test
    void aBuiltCommandNeverCarriesNoneTogetherWithABackgroundOrAFlatFieldProfile() throws IOException {
        boolean savedAfOff = QPPreferenceDialog.getDisableAllAutofocus();
        String savedProfiles = PersistentPreferences.getFlatfieldProfileFolder();
        QPPreferenceDialog.setDisableAllAutofocus(true);
        PersistentPreferences.setFlatfieldProfileFolder(
                tempDir.resolve("basic_profiles").toString().replace('\\', '/'));
        try {
            int rawRuns = 0;
            int profileRuns = 0;
            for (boolean ticked : new boolean[] {false, true}) {
                for (FlatfieldMethod chosen : FlatfieldMethod.values()) {
                    for (String modality : List.of("brightfield", "fluorescence", "ppm", "lcpolscope")) {
                        MicroscopeConfigManager mgr = load(chosen);
                        String command = command(modality, ticked);
                        String where = (ticked ? "ticked / " : "") + chosen + " / " + modality + ": " + command;
                        boolean raw = AcquisitionConfigurationBuilder.savesRawTiles(mgr, modality, "DET_DUMMY", ticked);
                        if (ticked) {
                            assertEquals(!"lcpolscope".equals(modality), raw, where);
                        }
                        if (!"lcpolscope".equals(modality)) {
                            assertEquals(raw, command.contains("--bg-method none"), where);
                        }
                        if (raw) {
                            rawRuns++;
                            assertTrue(command.contains("--bg-correction true"), where);
                            assertFalse(command.contains("--bg-folder"), where);
                            assertFalse(command.contains("--bg-profile"), where);
                            assertFalse(command.contains("background_correction"), where);
                            assertFalse(command.contains("--flatfield-folder"), where);
                        }
                        if (command.contains("--flatfield-folder")) {
                            profileRuns++;
                        }
                        if (command.contains("--bg-method none")) {
                            assertFalse(command.contains("--flatfield-folder"), where);
                        }
                    }
                }
            }
            assertTrue(rawRuns >= 2, "brightfield and fluorescence are raw with background correction chosen");
            assertTrue(profileRuns >= 1, "fluorescence with a BaSiC profile chosen sends its folder");
        } finally {
            QPPreferenceDialog.setDisableAllAutofocus(savedAfOff);
            PersistentPreferences.setFlatfieldProfileFolder(savedProfiles);
        }
    }

    /** The command a run of {@code modality} sends, with the dialog's raw tiles box as given. */
    private String command(String modality, boolean saveRawTiles) {
        return AcquisitionConfigurationBuilder.buildConfiguration(
                        new SampleSetupResult("s", tempDir.toFile(), modality, "OBJ_DUMMY", "DET_DUMMY"),
                        tempDir.resolve("config_Test.yml").toString(),
                        modality + "_1",
                        "region",
                        List.of(),
                        null,
                        tempDir.toString(),
                        "s",
                        0.5,
                        "off",
                        saveRawTiles)
                .commandBuilder()
                .wbMode("off")
                .buildSocketMessage();
    }

    @Test
    void tickingSaveRawTilesMakesACorrectedModalityARawRunAndUntickedLeavesItAlone() throws IOException {
        boolean savedAfOff = QPPreferenceDialog.getDisableAllAutofocus();
        QPPreferenceDialog.setDisableAllAutofocus(true);
        try {
            load(FlatfieldMethod.BACKGROUND);

            String ticked = command("ppm", true);
            assertTrue(ticked.contains("--bg-correction true --bg-method none"), ticked);
            assertFalse(ticked.contains("--bg-folder"), ticked);
            assertFalse(ticked.contains("--bg-profile"), ticked);

            String unticked = command("ppm", false);
            assertFalse(unticked.contains("--bg-method none"), unticked);

            String lcPolScope = command("lcpolscope", true);
            assertEquals(command("lcpolscope", false), lcPolScope, "the box changes nothing for LC-PolScope");
        } finally {
            QPPreferenceDialog.setDisableAllAutofocus(savedAfOff);
        }
    }

    @Test
    void theWarningSaysWhereTheRawRunCameFrom() {
        assertTrue(RawTilesWarning.message("ppm", true)
                .contains("\"Save raw tiles (no flat-field correction)\" is ticked"));
        assertTrue(RawTilesWarning.message("ppm", true).contains("untick the box"));
        assertTrue(RawTilesWarning.message("ppm", false).contains("background_correction.ppm.method"));
        assertTrue(RawTilesWarning.message("ppm", true).contains("NOT recommended"));
    }

    private MicroscopeConfigManager load(FlatfieldMethod chosen) throws IOException {
        String base = tempDir.resolve("backgrounds").toString().replace('\\', '/');
        if (!Files.isDirectory(Path.of(base))) {
            BackgroundProfiles.create(base, "p", "P", null, null, null, null);
        }
        BackgroundProfiles.setActiveId("p");
        PersistentPreferences.setFlatfieldMethod(chosen);
        Path main = tempDir.resolve("config_Test.yml");
        Path resources = tempDir.resolve("resources");
        Files.createDirectories(resources);
        Files.writeString(resources.resolve("resources_LOCI.yml"), "id_detector: {}\n");
        Files.writeString(main, """
                microscope:
                  name: 'Test'
                  type: 'TestSystem'
                modalities:
                  lcpolscope:
                    type: 'polarized'
                  brightfield:
                    type: 'brightfield'
                  ppm:
                    type: 'polarized'
                  fluorescence:
                    type: 'fluorescence'
                hardware:
                  objectives:
                    - id: 'OBJ_DUMMY'
                  detectors:
                    - 'DET_DUMMY'
                stage:
                  stage_id: 'S'
                  limits:
                    x_um: { low: -1, high: 1 }
                    y_um: { low: -1, high: 1 }
                    z_um: { low: -1, high: 1 }
                slide_size_um: { x: 1, y: 1 }
                """);
        Files.writeString(tempDir.resolve("imageprocessing_Test.yml"), """
                background_correction:
                  base_folder: '%s'
                  lcpolscope:
                    enabled: true
                    method: none
                  brightfield:
                    enabled: true
                    method: none
                  ppm:
                    enabled: true
                    method: divide
                  fluorescence:
                    enabled: true
                    method: none
                """.formatted(base));
        MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstance(main.toString());
        mgr.reload(main.toString());
        return mgr;
    }
}
