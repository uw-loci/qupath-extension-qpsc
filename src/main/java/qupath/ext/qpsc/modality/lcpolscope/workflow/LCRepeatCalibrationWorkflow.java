package qupath.ext.qpsc.modality.lcpolscope.workflow;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.lib.gui.QuPathGUI;

/**
 * Runs the LC calibration again and again at one field and logs each result, to measure how the
 * liquid crystals drift over hours. Nothing is applied: the active calibration, the microscope
 * configuration and the backgrounds stay as they are. Each run writes its own
 * {@code lc_calibration_*.json} into the chosen folder, and one row goes to
 * {@code repeat_calibration.csv} there, with the extinction state's change since the first run.
 */
public final class LCRepeatCalibrationWorkflow {

    private static final Logger logger = LoggerFactory.getLogger(LCRepeatCalibrationWorkflow.class);

    static final String CSV_NAME = "repeat_calibration.csv";
    static final String SETTINGS_NAME = "repeat_calibration_settings.txt";
    static final List<String> STATES = List.of("State0", "State1", "State2", "State3", "State4");

    /** Two failed runs in a row stop the series: the camera or the server is not answering. */
    static final int MAX_FAILURES_IN_A_ROW = 2;

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private LCRepeatCalibrationWorkflow() {}

    /**
     * What the operator chose.
     *
     * @param outputFolder where the calibration files and the CSV go
     * @param intervalMin minutes from one run's start to the next one's
     * @param runs how many calibrations to run
     * @param blackLevel black level sent with each run, or null to let the server measure one
     * @param exposureMs exposure for the calibration frames, or null for the current one
     * @param fieldFraction central fraction of the field measured, or null for all of it
     * @param note free text kept in the settings file (lamp-on time, room temperature)
     */
    record Plan(
            String outputFolder,
            double intervalMin,
            int runs,
            Double blackLevel,
            Double exposureMs,
            Double fieldFraction,
            String note) {}

    /** Opens the settings dialog, then runs the series in the background. */
    public static void run() {
        Platform.runLater(() -> prompt().ifPresent(LCRepeatCalibrationWorkflow::start));
    }

    private static Optional<Plan> prompt() {
        Alert dialog = new Alert(Alert.AlertType.CONFIRMATION);
        dialog.setTitle("Repeat LC Calibration");
        dialog.setHeaderText("Calibrate the liquid crystals repeatedly at this field");

        Label intro = new Label("Runs Calibrate Liquid Crystals at the current stage position every interval and logs\n"
                + "each palette, to show how the liquid crystals drift. Nothing is applied: the active\n"
                + "calibration, the configuration and the backgrounds are not changed.\n\n"
                + "Use a clear, specimen-free field and leave the stage, lamp and slide alone. Each run\n"
                + "takes about 2.5 minutes and pauses Live. The Flash4 has failed just after 12:00 and\n"
                + "00:00; a run across those times may fail.");
        intro.setStyle("-fx-font-size: 11px;");

        Spinner<Double> intervalSpinner = new Spinner<>(3.0, 240.0, 20.0, 5.0);
        intervalSpinner.setEditable(true);
        intervalSpinner.setPrefWidth(100);
        Spinner<Integer> runsSpinner = new Spinner<>(2, 500, 18, 1);
        runsSpinner.setEditable(true);
        runsSpinner.setPrefWidth(100);
        Label span = new Label();
        Runnable updateSpan = () -> span.setText(String.format(
                Locale.ROOT,
                "Last run starts %.1f h after the first.",
                (runsSpinner.getValue() - 1) * intervalSpinner.getValue() / 60.0));
        intervalSpinner.valueProperty().addListener((o, a, b) -> updateSpan.run());
        runsSpinner.valueProperty().addListener((o, a, b) -> updateSpan.run());
        updateSpan.run();

        String folder = Path.of(
                        LCCalibrationWorkflow.defaultOutputFolder(),
                        "repeat_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")))
                .toString();
        TextField folderField = new TextField(folder);
        folderField.setPrefColumnCount(40);
        Double exposure = LCCalibrationWorkflow.acquisitionExposureMs();
        Double blackLevel = LCCalibrationWorkflow.configuredBlackLevel();
        Label fromConfig = new Label(String.format(
                Locale.ROOT,
                "Exposure %s, black level %s (from the microscope configuration, as Calibrate Liquid Crystals uses).",
                exposure == null ? "as Micro-Manager is set" : String.format(Locale.ROOT, "%.1f ms", exposure),
                blackLevel == null ? "measured by each run" : String.format(Locale.ROOT, "%.1f", blackLevel)));
        fromConfig.setStyle("-fx-font-size: 11px;");
        TextField noteField = new TextField();
        noteField.setPromptText("for example: lamp on since 08:10, room 21.5 C");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.addRow(0, new Label("Interval (min):"), intervalSpinner);
        grid.addRow(1, new Label("Runs:"), runsSpinner);
        grid.add(span, 1, 2);
        grid.addRow(3, new Label("Folder:"), folderField);
        grid.addRow(4, new Label("Note:"), noteField);

        VBox content = new VBox(10, intro, grid, fromConfig);
        content.setPadding(new Insets(10));
        dialog.getDialogPane().setContent(content);
        dialog.getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        ((Button) dialog.getDialogPane().lookupButton(ButtonType.OK)).setText("Start");
        DialogOwner.own(dialog);

        Optional<ButtonType> answer = dialog.showAndWait();
        if (answer.isEmpty() || answer.get() != ButtonType.OK) {
            return Optional.empty();
        }
        String out = folderField.getText() == null ? "" : folderField.getText().trim();
        if (out.isEmpty()) {
            UserErrors.show(logger, "Repeat LC Calibration", "Choose a folder for the calibration files.");
            return Optional.empty();
        }
        return Optional.of(new Plan(
                out,
                intervalSpinner.getValue(),
                runsSpinner.getValue(),
                blackLevel,
                exposure,
                LCCalibrationWorkflow.fieldFraction(LCCalibrationWorkflow.FIELD_PERCENT.get()),
                noteField.getText() == null ? "" : noteField.getText().trim()));
    }

    private static void start(Plan plan) {
        AtomicBoolean stop = new AtomicBoolean(false);
        Label status = new Label("Starting the first calibration...");
        status.setWrapText(true);
        TextArea log = new TextArea();
        log.setEditable(false);
        log.setPrefRowCount(16);
        log.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");
        Button stopButton = new Button("Stop after this run");
        stopButton.setOnAction(e -> {
            stop.set(true);
            stopButton.setDisable(true);
            status.setText("Stopping: no more runs start. A calibration that is running finishes first.");
        });
        Label where = new Label("Results: " + Path.of(plan.outputFolder(), CSV_NAME));
        where.setStyle("-fx-font-size: 11px;");

        VBox root = new VBox(10, status, log, where, new HBox(10, stopButton));
        root.setPadding(new Insets(12));
        Stage stage = new Stage();
        QpscWindows.track(stage);
        stage.setTitle("LC Calibration Repeats");
        stage.setScene(new Scene(root, 760, 420));
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && gui.getStage() != null) {
            stage.initOwner(gui.getStage());
        }
        stage.setOnHidden(e -> stop.set(true));
        stage.show();
        log.appendText(String.join("  ", "run", "start", "ER", "LC-A ext", "LC-B ext", "change A/B (nm)") + "\n");

        Thread worker = new Thread(() -> runSeries(plan, stop, status, log, stopButton), "LC-RepeatCalibration");
        worker.setDaemon(true);
        worker.start();
    }

    private static void runSeries(Plan plan, AtomicBoolean stop, Label status, TextArea log, Button stopButton) {
        Path folder = Path.of(plan.outputFolder());
        Path csv = folder.resolve(CSV_NAME);
        try {
            Files.createDirectories(folder);
            Files.writeString(folder.resolve(SETTINGS_NAME), settingsText(plan), StandardCharsets.UTF_8);
            Files.writeString(csv, csvLine(HEADER) + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            Platform.runLater(() -> UserErrors.show(
                    logger, "Repeat LC Calibration", "Could not write to " + folder + ": " + e.getMessage()));
            return;
        }
        logger.info("Repeat LC calibration: {} runs every {} min into {}", plan.runs(), plan.intervalMin(), folder);

        long firstStart = System.currentTimeMillis();
        JsonObject first = null;
        int failuresInARow = 0;
        int done = 0;
        for (int i = 0; i < plan.runs() && !stop.get(); i++) {
            long wait = millisUntilRun(firstStart, i, plan.intervalMin(), System.currentTimeMillis());
            if (wait > 0) {
                LocalDateTime next = LocalDateTime.now().plusNanos(wait * 1_000_000L);
                int number = i + 1;
                Platform.runLater(() -> status.setText(String.format(
                        Locale.ROOT, "Run %d of %d starts at %s.", number, plan.runs(), next.format(CLOCK))));
                if (!sleepUnlessStopped(wait, stop)) {
                    break;
                }
            }
            LocalDateTime started = LocalDateTime.now();
            double minutes = (System.currentTimeMillis() - firstStart) / 60000.0;
            int number = i + 1;
            Platform.runLater(() -> status.setText(String.format(
                    Locale.ROOT,
                    "Run %d of %d calibrating (started %s)...",
                    number,
                    plan.runs(),
                    started.format(CLOCK))));

            JsonObject result = null;
            String error = null;
            try {
                result = calibrateOnce(
                        plan,
                        msg -> Platform.runLater(() -> status.setText(
                                String.format(Locale.ROOT, "Run %d of %d: %s", number, plan.runs(), msg))));
                if (!result.has("success") || !result.get("success").getAsBoolean()) {
                    error = result.has("error") ? result.get("error").getAsString() : "no palette";
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                logger.error("Repeat LC calibration run {} failed", number, e);
            }
            if (error == null && first == null) {
                first = result;
            }
            List<String> row = row(number, started, minutes, result, first, error);
            try {
                Files.writeString(csv, csvLine(row) + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            } catch (IOException e) {
                logger.error("Repeat LC calibration: could not append to {}", csv, e);
            }
            String line = summaryLine(number, started, result, first, error);
            logger.info("Repeat LC calibration: {}", line);
            Platform.runLater(() -> log.appendText(line + "\n"));
            done++;

            failuresInARow = error == null ? 0 : failuresInARow + 1;
            if (failuresInARow >= MAX_FAILURES_IN_A_ROW) {
                String reason = String.format(
                        Locale.ROOT, "Stopped after %d failed runs in a row; the last said: %s", failuresInARow, error);
                logger.error("Repeat LC calibration: {}", reason);
                Platform.runLater(() -> UserErrors.notify(logger, "Repeat LC Calibration", reason));
                break;
            }
        }
        int finished = done;
        Platform.runLater(() -> {
            status.setText(String.format(
                    Locale.ROOT,
                    "Finished: %d of %d runs. The active calibration was not changed.",
                    finished,
                    plan.runs()));
            stopButton.setDisable(true);
        });
        logger.info("Repeat LC calibration finished: {} of {} runs", finished, plan.runs());
    }

    private static JsonObject calibrateOnce(Plan plan, java.util.function.Consumer<String> progress)
            throws IOException {
        MicroscopeController controller = MicroscopeController.getInstance();
        if (!controller.isConnected()) {
            controller.userTriggeredConnect();
        }
        String[] reply = new String[1];
        controller.withLiveModeHandling(() -> reply[0] = controller
                .getSocketClient()
                .runLcCalibration(
                        QPPreferenceDialog.getMicroscopeConfigFileProperty(),
                        plan.outputFolder(),
                        "lcpolscope",
                        null,
                        null,
                        null,
                        plan.blackLevel(),
                        plan.exposureMs(),
                        "single_pass",
                        plan.fieldFraction(),
                        progress));
        return JsonParser.parseString(reply[0]).getAsJsonObject();
    }

    /** Sleeps in short steps; false when a stop was asked for meanwhile. */
    private static boolean sleepUnlessStopped(long millis, AtomicBoolean stop) {
        long end = System.currentTimeMillis() + millis;
        while (!stop.get()) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) {
                return true;
            }
            try {
                Thread.sleep(Math.min(left, 500));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * Milliseconds to wait before run {@code index} (0-based). Runs start on a fixed schedule from
     * the first one; a run that is already late starts at once.
     */
    static long millisUntilRun(long firstStartMs, int index, double intervalMin, long nowMs) {
        long due = firstStartMs + Math.round(index * intervalMin * 60000.0);
        return Math.max(0, due - nowMs);
    }

    static String settingsText(Plan plan) {
        return String.join(
                        "\n",
                        "Repeat LC calibration",
                        "started: " + LocalDateTime.now().format(STAMP),
                        "microscope configuration: " + QPPreferenceDialog.getMicroscopeConfigFileProperty(),
                        String.format(Locale.ROOT, "interval_min: %s", plan.intervalMin()),
                        "runs: " + plan.runs(),
                        "exposure_ms: " + (plan.exposureMs() == null ? "as Micro-Manager was set" : plan.exposureMs()),
                        "black_level: " + (plan.blackLevel() == null ? "measured by each run" : plan.blackLevel()),
                        "field_fraction: " + (plan.fieldFraction() == null ? "whole field" : plan.fieldFraction()),
                        "applied: never (the active calibration is not changed)",
                        "note: " + plan.note())
                + "\n";
    }

    static final List<String> HEADER = header();

    private static List<String> header() {
        List<String> h = new ArrayList<>(List.of(
                "run", "started", "minutes_since_first", "result", "assessment", "extinction_ratio", "wavelength_nm"));
        for (String s : STATES) {
            h.add(s + "_lc_a_waves");
            h.add(s + "_lc_b_waves");
        }
        h.addAll(List.of(
                "extinction_lc_a_change_nm",
                "extinction_lc_b_change_nm",
                "black_level",
                "black_level_measured",
                "extinction_counts",
                "swing_contrast_counts",
                "calibration_seconds",
                "calibration_file",
                "error"));
        return List.copyOf(h);
    }

    /**
     * One CSV row. The change columns are the extinction state's (State0) retardance minus the
     * first successful run's, in nm at this run's wavelength.
     *
     * @param run 1-based run number
     * @param started when the run started
     * @param minutesSinceFirst minutes from the first run's start
     * @param result the server's reply, or null when the run failed before one came back
     * @param first the first successful run's reply, or null
     * @param error why the run failed, or null
     */
    static List<String> row(
            int run,
            LocalDateTime started,
            double minutesSinceFirst,
            JsonObject result,
            JsonObject first,
            String error) {
        List<String> r = new ArrayList<>();
        r.add(Integer.toString(run));
        r.add(started.format(STAMP));
        r.add(fmt(minutesSinceFirst, 2));
        r.add(error == null ? "ok" : "failed");
        r.add(string(result, "assessment"));
        r.add(number(result, "extinction_ratio", 2));
        r.add(number(result, "wavelength_nm", 1));
        for (String s : STATES) {
            double[] w = waves(result, s);
            r.add(w == null ? "" : fmt(w[0], 5));
            r.add(w == null ? "" : fmt(w[1], 5));
        }
        double[] change = extinctionChangeNm(result, first);
        r.add(change == null ? "" : fmt(change[0], 3));
        r.add(change == null ? "" : fmt(change[1], 3));
        r.add(number(result, "black_level", 2));
        JsonObject estimate = object(result, "black_level_estimate");
        r.add(number(estimate, "black_level", 2));
        JsonObject signal = object(result, "signal");
        r.add(number(signal, "extinction", 1));
        r.add(number(signal, "swing_contrast", 1));
        r.add(number(result, "elapsed_s", 1));
        r.add(string(result, "metadata_path"));
        r.add(error == null ? "" : error);
        return r;
    }

    /** The extinction state's (LC-A, LC-B) change since the first run in nm, or null. */
    static double[] extinctionChangeNm(JsonObject result, JsonObject first) {
        double[] now = waves(result, STATES.get(0));
        double[] then = waves(first, STATES.get(0));
        if (now == null || then == null || result == null || !isNumber(result, "wavelength_nm")) {
            return null;
        }
        double nm = result.get("wavelength_nm").getAsDouble();
        return new double[] {(now[0] - then[0]) * nm, (now[1] - then[1]) * nm};
    }

    /** The line shown in the window and the log for one run. */
    static String summaryLine(int run, LocalDateTime started, JsonObject result, JsonObject first, String error) {
        String head = String.format(Locale.ROOT, "%3d  %s", run, started.format(CLOCK));
        if (error != null) {
            return head + "  FAILED: " + error;
        }
        double[] ext = waves(result, STATES.get(0));
        double[] change = extinctionChangeNm(result, first);
        return String.format(
                Locale.ROOT,
                "%s  %s  %s  %s  %s",
                head,
                number(result, "extinction_ratio", 1),
                ext == null ? "-" : fmt(ext[0], 4),
                ext == null ? "-" : fmt(ext[1], 4),
                change == null ? "-" : fmt(change[0], 2) + " / " + fmt(change[1], 2));
    }

    private static double[] waves(JsonObject result, String state) {
        JsonObject palette = object(result, "palette_waves");
        if (palette == null || !palette.has(state) || !palette.get(state).isJsonArray()) {
            return null;
        }
        JsonArray pair = palette.getAsJsonArray(state);
        if (pair.size() < 2) {
            return null;
        }
        return new double[] {pair.get(0).getAsDouble(), pair.get(1).getAsDouble()};
    }

    private static JsonObject object(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonObject()) {
            return null;
        }
        return parent.getAsJsonObject(key);
    }

    private static boolean isNumber(JsonObject o, String key) {
        if (o == null || !o.has(key)) {
            return false;
        }
        JsonElement e = o.get(key);
        return e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber();
    }

    private static String number(JsonObject o, String key, int decimals) {
        return isNumber(o, key) ? fmt(o.get(key).getAsDouble(), decimals) : "";
    }

    private static String string(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return "";
        }
        JsonElement e = o.get(key);
        return e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }

    private static String fmt(double v, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", v);
    }

    /** Joins fields as one CSV line, quoting any that hold a comma, quote or line break. */
    static String csvLine(List<String> fields) {
        List<String> out = new ArrayList<>(fields.size());
        for (String f : fields) {
            String v = f == null ? "" : f;
            if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
                v = "\"" + v.replace("\"", "\"\"") + "\"";
            }
            out.add(v);
        }
        return String.join(",", out);
    }
}
