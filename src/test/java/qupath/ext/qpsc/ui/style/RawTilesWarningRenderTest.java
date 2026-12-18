package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.util.List;
import javafx.geometry.Insets;
import javafx.scene.Group;
import javafx.scene.Parent;
import javafx.scene.control.DialogPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.background.RawTilesWarning;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Renders the raw tiles confirmation in QuPath light and dark, with the longest modality name in
 * use, and holds it to the kit's audit. PNGs in build/qpsc-style-renders.
 */
class RawTilesWarningRenderTest {

    @BeforeAll
    static void setUp() {
        FxSupport.startToolkit();
    }

    static Region pane(boolean fromDialog) {
        DialogPane pane =
                RawTilesWarning.buildDialog("Fluorescence_20x", fromDialog).getDialogPane();
        Parent parent = pane.getParent();
        if (parent instanceof Pane p) {
            p.getChildren().remove(pane);
        } else if (pane.getScene() != null && pane.getScene().getRoot() == pane) {
            pane.getScene().setRoot(new Group());
        }
        // The pane draws one pixel outside its bounds; a padded parent keeps the snapshot and the
        // audit's coordinates the same.
        StackPane holder = new StackPane(pane);
        holder.setPadding(new Insets(4));
        return holder;
    }

    @Test
    void theDialogPassesTheAuditInBothThemes() throws Exception {
        try {
            for (Theme t : Theme.values()) {
                for (boolean fromDialog : new boolean[] {false, true}) {
                    String name = fromDialog ? "raw_tiles_warning_ticked" : "raw_tiles_warning";
                    QpscStyleRenderTest.Result r = QpscStyleRenderTest.render(name, s -> pane(fromDialog), t, 568, 0);
                    assertEquals(List.of(), r.offenders(), name + ", " + t);
                    assertEquals(List.of(), r.under(), name + " contrast, " + t);
                }
            }
        } finally {
            fx(() -> {
                QpscTheme.set(Theme.LIGHT);
                return null;
            });
        }
    }
}
