package qupath.ext.qpsc.model;

import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.style.FxSupport;

/**
 * A white balance mode box shows its value in the mode's color. The box's own display cell counts
 * as selected, so a "selected row" text color meant for the open list turned it white on white.
 */
class WbModeComboTest {

    @BeforeAll
    static void toolkit() {
        FxSupport.startToolkit();
    }

    @Test
    void theChosenModeIsShownInItsColor() throws Exception {
        String shown = fx(() -> {
            ComboBox<String> box = new ComboBox<>();
            box.getItems().addAll("Off", "Camera AWB", "Simple (90deg)", "Per-angle (PPM)");
            box.setValue("Per-angle (PPM)");
            WbMode.applyColorCellFactory(box);
            var root = new StackPane(box);
            FxSupport.themedScene(root, qupath.ext.qpsc.ui.style.ModalityColors.Theme.LIGHT, 300, 80);
            FxSupport.settle(root, 300, 80);
            ListCell<String> cell = box.getButtonCell();
            return cell.getText() + " in " + cell.getTextFill();
        });
        // -q-purple on the light theme
        assertEquals("Per-angle (PPM) in 0x6a1b9aff", shown);
    }
}
