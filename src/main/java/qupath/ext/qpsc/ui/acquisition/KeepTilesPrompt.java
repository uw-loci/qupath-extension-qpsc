package qupath.ext.qpsc.ui.acquisition;

import java.io.File;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.ui.WindowPlacement;

/**
 * Asks the operator whether to keep a run's tiles when the server left a note that its derived
 * images were not computed, before tile cleanup deletes the only data they can be computed from.
 */
public final class KeepTilesPrompt {

    private static final Logger logger = LoggerFactory.getLogger(KeepTilesPrompt.class);

    private KeepTilesPrompt() {}

    /**
     * Shows the question (modal, always on top, clear of other always-on-top windows) and waits
     * for the answer. Callable from any thread.
     *
     * @param tileDir the run's tile folder
     * @param reasons the server's reasons, one per region that has a note
     * @return true to keep the tiles; also true when the question cannot be shown
     */
    public static boolean askKeep(File tileDir, List<String> reasons) {
        if (Platform.isFxApplicationThread()) {
            return show(tileDir, reasons);
        }
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        try {
            Platform.runLater(() -> {
                try {
                    answer.complete(show(tileDir, reasons));
                } catch (RuntimeException e) {
                    answer.completeExceptionally(e);
                }
            });
            return answer.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        } catch (Exception e) {
            logger.warn("Could not ask whether to keep the tiles in {}; keeping them: {}", tileDir, e.getMessage());
            return true;
        }
    }

    private static boolean show(File tileDir, List<String> reasons) {
        ButtonType keep = new ButtonType("Keep tiles", ButtonBar.ButtonData.OK_DONE);
        ButtonType delete = new ButtonType("Delete tiles", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "", keep, delete);
        alert.setTitle("Keep Tiles? - Derived Images Were Not Computed");
        alert.setHeaderText("Retardance and orientation were not computed for this run.");
        alert.setContentText("The tiles are the raw data they can still be computed from, and your tile"
                + " handling setting would delete them now.\n\nReason: " + String.join("\n", reasons)
                + "\n\nFolder: " + tileDir.getPath());
        alert.initModality(Modality.APPLICATION_MODAL);
        alert.getDialogPane().setMinWidth(520);
        alert.setOnShown(e -> {
            if (alert.getDialogPane().getScene().getWindow() instanceof Stage stage) {
                stage.setAlwaysOnTop(true);
                WindowPlacement.placeClearOfAlwaysOnTop(stage);
            }
        });
        boolean keepThem = alert.showAndWait().orElse(keep) != delete;
        logger.info("Operator chose to {} the tiles in {}", keepThem ? "keep" : "delete", tileDir);
        return keepThem;
    }
}
