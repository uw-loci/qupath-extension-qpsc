package qupath.ext.qpsc.modality.lcpolscope.workflow;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.UserErrors;

/**
 * Takes a dark frame on a microscope with no lamp or shutter the software can switch: the
 * operator blocks the light, then the server averages frames at the acquisition exposure and
 * saves the mean frame and its statistics. Nothing in the configuration changes.
 */
public final class LCDarkFrameWorkflow {

    private static final Logger logger = LoggerFactory.getLogger(LCDarkFrameWorkflow.class);

    static final String LAMP_OFF = "lamp_off";
    static final String COVERED = "covered";

    private LCDarkFrameWorkflow() {}

    /** What the operator chose. */
    record Plan(String folder, double exposureMs, int frames, String label, String note) {}

    /** Opens the dialog, then takes the dark frame in the background. */
    public static void run() {
        Platform.runLater(() -> prompt().ifPresent(LCDarkFrameWorkflow::take));
    }

    private static Optional<Plan> prompt() {
        Alert dialog = new Alert(Alert.AlertType.CONFIRMATION);
        dialog.setTitle("Take Dark Frame");
        dialog.setHeaderText("Block the light, then take the dark frame");

        Label intro = new Label("This microscope has no lamp or shutter the software can switch, so block the\n"
                + "light yourself before pressing Take dark frame, and unblock it afterwards.\n"
                + "The frames are averaged and saved with their statistics; nothing is applied.");
        intro.setStyle("-fx-font-size: 11px;");

        ToggleGroup how = new ToggleGroup();
        RadioButton lampOff =
                new RadioButton("Lamp off: removes the lamp's light; room light that reaches the camera stays");
        lampOff.setToggleGroup(how);
        RadioButton covered = new RadioButton(
                "Light path covered (camera port capped, or an opaque card in the path): no light at all");
        covered.setToggleGroup(how);
        covered.setSelected(true);

        Double acquisitionExposure = LCCalibrationWorkflow.acquisitionExposureMs();
        Spinner<Double> exposure =
                new Spinner<>(0.0, 10_000.0, acquisitionExposure == null ? 0.0 : acquisitionExposure, 10.0);
        exposure.setEditable(true);
        exposure.setPrefWidth(110);
        Spinner<Integer> frames = new Spinner<>(1, 200, 20, 5);
        frames.setEditable(true);
        frames.setPrefWidth(110);
        TextField folder = new TextField(
                Path.of(LCCalibrationWorkflow.defaultOutputFolder(), "dark").toString());
        folder.setPrefColumnCount(40);
        TextField note = new TextField();
        note.setPromptText("for example: lamp off since 18:00, room lights on");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.addRow(0, new Label("Exposure (ms):"), exposure);
        grid.add(new Label("0 = the camera's current exposure. Default: the acquisition's."), 1, 1);
        grid.addRow(2, new Label("Frames:"), frames);
        grid.addRow(3, new Label("Folder:"), folder);
        grid.addRow(4, new Label("Note:"), note);

        VBox content = new VBox(10, intro, lampOff, covered, grid);
        content.setPadding(new Insets(10));
        dialog.getDialogPane().setContent(content);
        dialog.getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        ((Button) dialog.getDialogPane().lookupButton(ButtonType.OK)).setText("Take dark frame");
        DialogOwner.own(dialog);

        Optional<ButtonType> answer = dialog.showAndWait();
        if (answer.isEmpty() || answer.get() != ButtonType.OK) {
            return Optional.empty();
        }
        String out = folder.getText() == null ? "" : folder.getText().trim();
        if (out.isEmpty()) {
            UserErrors.show(logger, "Take Dark Frame", "Choose a folder for the dark frame.");
            return Optional.empty();
        }
        return Optional.of(new Plan(
                out,
                exposure.getValue(),
                frames.getValue(),
                lampOff.isSelected() ? LAMP_OFF : COVERED,
                note.getText() == null ? "" : note.getText().trim()));
    }

    private static void take(Plan plan) {
        CompletableFuture.runAsync(() -> {
            try {
                MicroscopeController controller = MicroscopeController.getInstance();
                if (!controller.isConnected()) {
                    controller.userTriggeredConnect();
                }
                @SuppressWarnings("unchecked")
                Optional<JsonObject>[] reply = new Optional[1];
                controller.withLiveModeHandling(() -> reply[0] = controller
                        .getSocketClient()
                        .darkFrame(plan.folder(), plan.exposureMs(), plan.frames(), plan.label(), plan.note()));
                if (reply[0] == null || reply[0].isEmpty()) {
                    throw new java.io.IOException(
                            "The microscope server did not answer. It needs the command server from 2026-12-11 or later.");
                }
                JsonObject result = reply[0].get();
                if (result.has("error")) {
                    throw new java.io.IOException(result.get("error").getAsString());
                }
                String text = describe(result, plan.label(), LCCalibrationWorkflow.configuredBlackLevel());
                logger.info("Dark frame taken:\n{}", text);
                Platform.runLater(() -> showResult(text));
            } catch (Exception e) {
                Platform.runLater(
                        () -> UserErrors.show(logger, "Take Dark Frame", "No dark frame was taken: " + e.getMessage()));
            }
        });
    }

    private static void showResult(String text) {
        Alert done = new Alert(Alert.AlertType.INFORMATION);
        done.setTitle("Dark Frame Taken");
        done.setHeaderText("Dark frame saved. Unblock the light.");
        TextArea body = new TextArea(text);
        body.setEditable(false);
        body.setWrapText(true);
        body.setPrefRowCount(10);
        body.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");
        done.getDialogPane().setContent(body);
        DialogOwner.own(done);
        done.show();
    }

    /**
     * The result as text, with a comparison against the configured black level.
     *
     * @param result the server's statistics
     * @param label how the light was blocked
     * @param blackLevel {@code reconstruction.black_level}, or null when unset
     */
    static String describe(JsonObject result, String label, Double blackLevel) {
        StringBuilder sb = new StringBuilder();
        double median = result.get("median").getAsDouble();
        sb.append(String.format(
                Locale.ROOT,
                "%s, %d frames at %.1f ms%n",
                LAMP_OFF.equals(label) ? "Lamp off" : "Light path covered",
                result.get("frames").getAsInt(),
                result.get("exposure_ms").getAsDouble()));
        sb.append(String.format(
                Locale.ROOT,
                "Mean %.2f, median %.2f, spread across the field (std) %.2f counts%n",
                result.get("mean").getAsDouble(),
                median,
                result.get("spatial_std").getAsDouble()));
        if (result.has("temporal_noise") && !result.get("temporal_noise").isJsonNull()) {
            sb.append(String.format(
                    Locale.ROOT,
                    "Frame-to-frame noise %.2f counts per pixel%n",
                    result.get("temporal_noise").getAsDouble()));
        }
        if (blackLevel != null) {
            sb.append(String.format(
                    Locale.ROOT,
                    "Configured black level %.1f; this frame's median is %.1f counts %s it%n",
                    blackLevel,
                    Math.abs(median - blackLevel),
                    median >= blackLevel ? "above" : "below"));
        }
        if (LAMP_OFF.equals(label)) {
            sb.append("With the lamp off, room light reaching the camera is part of this frame.\n");
        }
        sb.append("Image: ").append(result.get("image_path").getAsString()).append('\n');
        if (result.has("json_path")) {
            sb.append("Statistics: ")
                    .append(result.get("json_path").getAsString())
                    .append('\n');
        }
        return sb.toString();
    }
}
