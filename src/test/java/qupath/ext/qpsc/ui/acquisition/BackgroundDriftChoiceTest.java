package qupath.ext.qpsc.ui.acquisition;

import static org.junit.jupiter.api.Assertions.*;

import javafx.collections.FXCollections;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.layout.GridPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.service.mda.MdaExportContext;
import qupath.ext.qpsc.ui.style.FxSupport;

/**
 * The saved "Background drift correction" setting changes only when a run is started from the
 * dialog that changed it. A tick in a dialog that is then canceled is not kept.
 */
class BackgroundDriftChoiceTest {

    @BeforeAll
    static void startToolkit() {
        FxSupport.startToolkit();
    }

    /** The smallest dialog builder: only the background drift row is used. */
    private static final class Stub extends AcquisitionDialogBuilder<Void> {
        Stub(String... modalities) {
            modalityBox = new ComboBox<>(FXCollections.observableArrayList(modalities));
            modalityBox.setValue(modalities[0]);
        }

        @Override
        protected String initialSampleName() {
            return "";
        }

        @Override
        protected void addProjectRows(GridPane grid, int row) {}

        @Override
        protected Node[] previewContentNodes() {
            return new Node[0];
        }

        @Override
        protected void updatePreviewPanel() {}

        @Override
        protected void validateWorkflowFields() {}

        @Override
        protected MdaExportContext prepareMdaExport() {
            return null;
        }
    }

    private static CheckBox driftBox(GridPane grid) {
        return grid.lookupAll(".check-box").stream()
                .map(CheckBox.class::cast)
                .filter(c -> "Background drift correction".equals(c.getText()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aTickInACanceledDialogLeavesTheSavedSettingAlone() throws Exception {
        PersistentPreferences.setBackgroundDriftCorrection(false, 10.0, "test");
        boolean saved = FxSupport.fx(() -> {
            Stub dialog = new Stub("lcpolscope");
            GridPane grid = new GridPane();
            dialog.addBackgroundDriftRow(grid, 1);
            CheckBox box = driftBox(grid);
            box.fire();
            assertTrue(box.isSelected());
            // The operator cancels: nothing is committed.
            return PersistentPreferences.isBackgroundDriftCorrection();
        });
        assertFalse(saved, "ticking the box in a dialog that is then canceled changed the saved setting");
    }

    @Test
    void startingARunSavesTheChoiceAndTheLineUnderTheSectionsShowsIt() throws Exception {
        PersistentPreferences.setBackgroundDriftCorrection(false, 10.0, "test");
        String status = FxSupport.fx(() -> {
            Stub dialog = new Stub("lcpolscope");
            GridPane grid = new GridPane();
            dialog.addBackgroundDriftRow(grid, 1);
            assertEquals("Background drift correction: OFF", dialog.backgroundDriftStatus.getText());
            assertTrue(dialog.backgroundDriftStatus.isVisible());
            driftBox(grid).fire();
            dialog.commitBackgroundDriftChoice("test");
            return dialog.backgroundDriftStatus.getText();
        });
        assertEquals("Background drift correction: ON, background spot every 10 min", status);
        assertTrue(PersistentPreferences.isBackgroundDriftCorrection());
        PersistentPreferences.setBackgroundDriftCorrection(false, 10.0, "test");
    }

    @Test
    void aModalityWithoutTheCorrectionNeitherShowsNorSavesIt() throws Exception {
        PersistentPreferences.setBackgroundDriftCorrection(true, 10.0, "test");
        boolean saved = FxSupport.fx(() -> {
            Stub dialog = new Stub("lcpolscope", "ppm");
            GridPane grid = new GridPane();
            dialog.addBackgroundDriftRow(grid, 1);
            dialog.modalityBox.setValue("ppm");
            dialog.updateBackgroundDriftForModality("ppm");
            assertFalse(dialog.backgroundDriftStatus.isVisible());
            dialog.commitBackgroundDriftChoice("test");
            boolean afterPpm = PersistentPreferences.isBackgroundDriftCorrection();
            // Back to LC-PolScope: the dialog's choice is still there.
            dialog.modalityBox.setValue("lcpolscope");
            dialog.updateBackgroundDriftForModality("lcpolscope");
            assertTrue(driftBox(grid).isSelected());
            return afterPpm;
        });
        assertTrue(saved, "starting a PPM run changed the LC-PolScope drift setting");
        PersistentPreferences.setBackgroundDriftCorrection(false, 10.0, "test");
    }

    @Test
    void theSettingIsDescribedTheSameWayEverywhere() {
        assertEquals("OFF", PersistentPreferences.describeBackgroundDrift(false, 10.0));
        assertEquals("ON, background spot every 7.5 min", PersistentPreferences.describeBackgroundDrift(true, 7.5));
        assertEquals("ON, tile glass only", PersistentPreferences.describeBackgroundDrift(true, 0.0));
    }
}
