package other.extension;

import javafx.scene.control.ContextMenu;
import javafx.stage.Window;

/**
 * Stands in for code that is not QPSC's (QuPath itself, another extension): windows shown from
 * here must not be styled by the QPSC window styler, even when QPSC code called this.
 */
public final class ForeignWindows {

    private ForeignWindows() {}

    public static void show(javafx.stage.Stage stage) {
        stage.show();
    }

    public static void showMenu(ContextMenu menu, Window owner) {
        menu.show(owner);
    }
}
