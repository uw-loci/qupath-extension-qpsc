package qupath.ext.qpsc.testhelper;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.stage.Modality;

/**
 * Stands in for a helper shared between extensions (PPM's ApposeEnvLocation) that builds and shows
 * its own Alert, so no caller can mark the window.
 */
public final class SharedPrompt {

    private SharedPrompt() {}

    public static Alert show(String title) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, "Build the environment here?", ButtonType.OK);
        a.setTitle(title);
        a.initModality(Modality.NONE);
        a.show();
        return a;
    }
}
