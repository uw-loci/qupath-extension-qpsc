package qupath.ext.qpsc.ui.stagemap;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.TextAlignment;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.ConfigYamlEditor;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.ext.qpsc.ui.ThemeColors;
import qupath.ext.qpsc.ui.UserErrors;

/**
 * Sets the stage's travel limits ({@code stage.limits.x_um/y_um/z_um}), which apply to every
 * insert and which the microscope server enforces on every move; the single-slide insert is drawn from them, with
 * the slide in the middle. A sketch shows the stage as
 * seen from the front of the microscope, which edge is which limit, and which way round the slide
 * goes in (placement A, as scanned). Each limit is taken from the stage position with a button,
 * or typed where the stage cannot be driven there safely (the objective could touch the holder at
 * an end of travel). Non-modal, so the Live Viewer can drive the stage while it is open.
 */
public final class SingleSlideCalibrationDialog {

    private static final Logger logger = LoggerFactory.getLogger(SingleSlideCalibrationDialog.class);
    private static Stage open;

    /** The four XY travel limits in stage um (Micro-Manager's coordinates). */
    public record Limits(double xLow, double xHigh, double yLow, double yHigh) {}

    /** The Z (focus) travel limits in stage um. */
    public record ZRange(double low, double high) {}

    /** What the Stage Map knows when the window opens. */
    public record Context(
            Path configPath,
            Limits current,
            ZRange currentZ,
            java.util.Map<String, Double> otherZValues,
            double slideWidthUm,
            double slideHeightUm,
            boolean xInverted,
            boolean yInverted,
            String placementACaption,
            Runnable onSaved) {}

    /** The result of checking new limits: problems that block a save, and warnings to confirm. */
    record Check(List<String> errors, List<String> warnings) {}

    private SingleSlideCalibrationDialog() {}

    /**
     * Checks new limits before they are saved (pure; tested).
     *
     * @param old the saved limits
     * @param nw the new limits
     * @param stage the stage position now, or null when unknown
     * @param slideW slide width in um (0 = unknown)
     * @param slideH slide height in um (0 = unknown)
     */
    static Check check(Limits old, Limits nw, double[] stage, double slideW, double slideH) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        // Low and high name the two ends of travel, in either order: on a stage whose numbers fall
        // toward the right edge the low (left) end is the larger number. Every reader uses the range.
        if (nw.xLow() == nw.xHigh()) {
            errors.add(String.format(
                    Locale.ROOT, "X low and X high are both %.0f: they must be the two ends of travel.", nw.xLow()));
        }
        if (nw.yLow() == nw.yHigh()) {
            errors.add(String.format(
                    Locale.ROOT, "Y low and Y high are both %.0f: they must be the two ends of travel.", nw.yLow()));
        }
        if (!errors.isEmpty()) {
            return new Check(errors, warnings);
        }
        double xMin = Math.min(nw.xLow(), nw.xHigh());
        double xMax = Math.max(nw.xLow(), nw.xHigh());
        double yMin = Math.min(nw.yLow(), nw.yHigh());
        double yMax = Math.max(nw.yLow(), nw.yHigh());
        if (stage != null && (stage[0] < xMin || stage[0] > xMax || stage[1] < yMin || stage[1] > yMax)) {
            warnings.add(String.format(
                    Locale.ROOT,
                    "The stage is at (%.0f, %.0f) um, outside the new limits: the server would refuse to move"
                            + " anywhere near here.",
                    stage[0],
                    stage[1]));
        }
        if (slideW > 0 && slideH > 0 && (xMax - xMin < slideW || yMax - yMin < slideH)) {
            warnings.add(String.format(
                    Locale.ROOT,
                    "The new travel (%.1f x %.1f mm) is smaller than a slide (%.1f x %.1f mm), so not all of a"
                            + " slide can be reached.",
                    (xMax - xMin) / 1000.0,
                    (yMax - yMin) / 1000.0,
                    slideW / 1000.0,
                    slideH / 1000.0));
        }
        if (old != null
                && (signFlip(old.xLow(), old.xHigh(), nw.xLow(), nw.xHigh())
                        || signFlip(old.yLow(), old.yHigh(), nw.yLow(), nw.yHigh()))) {
            warnings.add("An axis's range has changed sign. That is right when the old limits were copied from a"
                    + " controller display that shows the opposite sign; otherwise check the captures.");
        }
        return new Check(errors, warnings);
    }

    /**
     * Checks new Z limits before they are saved (pure; tested).
     *
     * @param nw the new Z limits
     * @param stageZ the stage Z now, or null when unknown
     * @param safeZ the configured safe (retract) Z, or null when there is none
     */
    static Check checkZ(ZRange nw, Double stageZ, java.util.Map<String, Double> otherZValues) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (nw.low() >= nw.high()) {
            errors.add(
                    String.format(Locale.ROOT, "Z low (%.1f) must be less than Z high (%.1f).", nw.low(), nw.high()));
            return new Check(errors, warnings);
        }
        if (stageZ != null && (stageZ < nw.low() || stageZ > nw.high())) {
            warnings.add(String.format(
                    Locale.ROOT,
                    "The stage is at Z = %.1f um, outside the new Z limits: an acquisition focused here would be"
                            + " refused.",
                    stageZ));
        }
        List<String> outside = new ArrayList<>();
        if (otherZValues != null) {
            otherZValues.forEach((name, z) -> {
                if (z != null && (z < nw.low() || z > nw.high())) {
                    outside.add(String.format(Locale.ROOT, "%s = %.1f", name, z));
                }
            });
        }
        if (!outside.isEmpty()) {
            warnings.add("These Z values in the configuration are outside the new Z limits, so a move to them"
                    + " (the retract after a run, or an insert's sample-side limit) would be refused: "
                    + String.join("; ", outside)
                    + ". They are absolute stage Z too: if the stage's zero moved, change them in the"
                    + " configuration file or with the insert's Calibrate... window.");
        }
        return new Check(errors, warnings);
    }

    /** True when the new range sits on the other side of zero from the old one. */
    private static boolean signFlip(double oldLow, double oldHigh, double newLow, double newHigh) {
        double oldMid = (oldLow + oldHigh) / 2;
        double newMid = (newLow + newHigh) / 2;
        return Math.abs(oldMid) > 1000 && Math.abs(newMid) > 1000 && Math.signum(oldMid) != Math.signum(newMid);
    }

    /** Opens the window, or brings an open one to the front. FX thread. */
    public static void show(Stage owner, Context ctx) {
        if (open != null && open.isShowing()) {
            open.toFront();
            return;
        }
        Stage stage = new Stage();
        QpscWindows.track(stage);
        qupath.ext.qpsc.ui.style.QpscStyle.markNeutral(stage);
        open = stage;
        stage.setTitle("Stage Travel Limits");
        stage.initModality(Modality.NONE);
        if (owner != null) {
            stage.initOwner(owner);
        }

        TextField xLow = field(ctx.current().xLow());
        TextField xHigh = field(ctx.current().xHigh());
        TextField yLow = field(ctx.current().yLow());
        TextField yHigh = field(ctx.current().yHigh());
        TextField zLow = ctx.currentZ() != null ? field(ctx.currentZ().low()) : new TextField();
        TextField zHigh = ctx.currentZ() != null ? field(ctx.currentZ().high()) : new TextField();
        zLow.setPrefColumnCount(8);
        zHigh.setPrefColumnCount(8);

        Sketch sketch = new Sketch(ctx);
        Runnable redraw = () -> sketch.draw(parse(xLow), parse(xHigh), parse(yLow), parse(yHigh));
        for (TextField f : List.of(xLow, xHigh, yLow, yHigh)) {
            f.textProperty().addListener((o, a, b) -> redraw.run());
        }

        Label orientation = new Label(orientationText(ctx));
        orientation.setWrapText(true);
        orientation.setMinHeight(Region.USE_PREF_SIZE);
        Label position = new Label("Stage: reading...");
        position.setStyle("-fx-font-family: monospace;");

        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(6);
        grid.add(bold("Limit"), 0, 0);
        grid.add(bold("Saved"), 1, 0);
        grid.add(bold("New (um)"), 2, 0);
        addRow(grid, 1, "X low", ctx.current().xLow(), xLow, 0, position);
        addRow(grid, 2, "X high", ctx.current().xHigh(), xHigh, 0, position);
        addRow(grid, 3, "Y low", ctx.current().yLow(), yLow, 1, position);
        addRow(grid, 4, "Y high", ctx.current().yHigh(), yHigh, 1, position);
        Label zHeading = bold("Z (focus)");
        zHeading.setPadding(new Insets(6, 0, 0, 0));
        grid.add(zHeading, 0, 5, 4, 1);
        addRow(grid, 6, "Z low", ctx.currentZ() != null ? ctx.currentZ().low() : null, zLow, 2, position);
        addRow(grid, 7, "Z high", ctx.currentZ() != null ? ctx.currentZ().high() : null, zHigh, 2, position);
        Label zNote = new Label(zNote(ctx));
        zNote.setWrapText(true);
        zNote.setMinHeight(Region.USE_PREF_SIZE);
        zNote.setStyle("-fx-font-size: 11px; -fx-text-fill: " + ThemeColors.MUTED + ";");
        grid.add(zNote, 0, 8, 4, 1);

        Label how = new Label("For X and Y, drive the stage to each end of travel you can reach safely, then"
                + " press its Use current button. QPSC does not drive past the saved limits, so to move a limit outward use"
                + " the stage controller's joystick or Micro-Manager. Where the objective could touch the"
                + " stage, the holder or the slide clips, do not drive there: keep the saved value or type"
                + " one. The values are Micro-Manager's, the numbers QPSC shows; some stage controllers'"
                + " own displays show X or Y with the opposite sign, so do not copy them from there.");
        how.setWrapText(true);
        how.setMinHeight(Region.USE_PREF_SIZE);
        how.setStyle("-fx-font-size: 11px; -fx-text-fill: " + ThemeColors.MUTED + ";");

        Label status = new Label();
        status.setWrapText(true);
        status.setMinHeight(Region.USE_PREF_SIZE);
        Button save = new Button("Save to config");
        Button close = new Button("Close");
        HBox buttons = new HBox(8, save, close);
        buttons.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(10, sketch.canvas, orientation, position, grid, how, buttons, status);
        root.setPadding(new Insets(12));
        root.setPrefWidth(Sketch.W + 24);
        stage.setScene(new Scene(root));

        // Keep the stage readout current while the window is open.
        Timeline poll = new Timeline(new KeyFrame(Duration.seconds(1), e -> readStage(position, null)));
        poll.setCycleCount(Timeline.INDEFINITE);
        poll.play();
        stage.setOnHidden(e -> {
            poll.stop();
            open = null;
        });
        close.setOnAction(e -> stage.close());
        save.setOnAction(e -> {
            Double[] v = {parse(xLow), parse(xHigh), parse(yLow), parse(yHigh)};
            for (Double d : v) {
                if (d == null) {
                    status.setText("Every limit needs a number.");
                    status.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
                    return;
                }
            }
            Limits nw = new Limits(v[0], v[1], v[2], v[3]);
            Double zl = parse(zLow);
            Double zh = parse(zHigh);
            if ((zl == null) != (zh == null)) {
                status.setText("Give both Z limits, or leave both empty.");
                status.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
                return;
            }
            ZRange nz = zl == null ? null : new ZRange(zl, zh);
            readStage(position, stagePos -> save(stage, ctx, nw, nz, stagePos, status));
        });

        redraw.run();
        readStage(position, null);
        stage.show();
        Platform.runLater(() -> {
            stage.sizeToScene();
            stage.setMinWidth(stage.getWidth());
            stage.setMinHeight(stage.getHeight());
        });
    }

    private static void save(Stage stage, Context ctx, Limits nw, ZRange nz, double[] stagePos, Label status) {
        Check xy = check(ctx.current(), nw, stagePos, ctx.slideWidthUm(), ctx.slideHeightUm());
        Check z = nz == null
                ? new Check(List.of(), List.of())
                : checkZ(
                        nz,
                        stagePos != null && stagePos.length > 2 && !Double.isNaN(stagePos[2]) ? stagePos[2] : null,
                        ctx.otherZValues());
        List<String> errs = new ArrayList<>(xy.errors());
        errs.addAll(z.errors());
        List<String> warns = new ArrayList<>(xy.warnings());
        warns.addAll(z.warnings());
        Check c = new Check(errs, warns);
        if (!c.errors().isEmpty()) {
            status.setText("Not saved: " + String.join(" ", c.errors()));
            status.setStyle("-fx-text-fill: " + ThemeColors.ERROR + ";");
            return;
        }
        if (!c.warnings().isEmpty()) {
            Alert confirm = new Alert(
                    Alert.AlertType.WARNING,
                    String.join("\n\n", c.warnings()) + "\n\nSave these limits anyway?",
                    ButtonType.CANCEL,
                    ButtonType.OK);
            confirm.setTitle("Stage Travel Limits - Check");
            confirm.setHeaderText(null);
            confirm.initOwner(stage);
            Optional<ButtonType> answer = confirm.showAndWait();
            if (answer.isEmpty() || answer.get() != ButtonType.OK) {
                status.setText("Not saved.");
                status.setStyle("-fx-text-fill: " + ThemeColors.MUTED + ";");
                return;
            }
        }
        try {
            write(ctx.configPath(), "x_um", "low", nw.xLow());
            write(ctx.configPath(), "x_um", "high", nw.xHigh());
            write(ctx.configPath(), "y_um", "low", nw.yLow());
            write(ctx.configPath(), "y_um", "high", nw.yHigh());
            if (nz != null) {
                write(ctx.configPath(), "z_um", "low", nz.low());
                write(ctx.configPath(), "z_um", "high", nz.high());
            }
        } catch (Exception ex) {
            UserErrors.show(
                    logger, "Stage Travel Limits - Error", "The stage limits were not saved: " + ex.getMessage());
            return;
        }
        logger.info(
                "Stage limits saved: X [{} .. {}] (was [{} .. {}]), Y [{} .. {}] (was [{} .. {}]) um",
                fmt(nw.xLow()),
                fmt(nw.xHigh()),
                fmt(ctx.current().xLow()),
                fmt(ctx.current().xHigh()),
                fmt(nw.yLow()),
                fmt(nw.yHigh()),
                fmt(ctx.current().yLow()),
                fmt(ctx.current().yHigh()));
        if (nz != null) {
            logger.info(
                    "Stage Z limits saved: [{} .. {}] (was {})",
                    fmt(nz.low()),
                    fmt(nz.high()),
                    ctx.currentZ() == null
                            ? "not set"
                            : "[" + fmt(ctx.currentZ().low()) + " .. "
                                    + fmt(ctx.currentZ().high()) + "]");
        }
        status.setText("Saved. The Stage Map and the server now use the new limits.");
        status.setStyle("-fx-text-fill: " + ThemeColors.SUCCESS + ";");
        if (ctx.onSaved() != null) {
            ctx.onSaved().run();
        }
        stage.close();
    }

    private static void write(Path config, String axis, String end, double value) throws java.io.IOException {
        ConfigYamlEditor.Result r = ConfigYamlEditor.setNestedChildScalar(
                config, new String[] {"stage", "limits", axis}, end, String.format(Locale.ROOT, "%.1f", value));
        if (!r.changed && r.message != null && r.message.contains("not found")) {
            throw new java.io.IOException("stage.limits." + axis + " is not in " + config.getFileName());
        }
    }

    private static void addRow(
            GridPane grid, int row, String name, Double saved, TextField field, int axis, Label position) {
        String axisName = axis == 0 ? "X" : axis == 1 ? "Y" : "Z";
        Button use = new Button("Use current " + axisName);
        use.setOnAction(e -> {
            use.setDisable(true);
            readStage(position, p -> {
                use.setDisable(false);
                if (p != null && p.length > axis && !Double.isNaN(p[axis])) {
                    field.setText(String.format(Locale.ROOT, "%.1f", p[axis]));
                }
            });
        });
        grid.add(new Label(name), 0, row);
        grid.add(new Label(saved == null ? "not set" : fmt(saved)), 1, row);
        grid.add(field, 2, row);
        grid.add(use, 3, row);
    }

    /** The line under the Z rows: what the Z limits do and where the stage is against them (pure; tested). */
    static String zNote(Context ctx) {
        StringBuilder text = new StringBuilder("These limits apply with every insert. The server refuses any move"
                + " to a Z outside them, including the focus planes of a Z-stack. They are in the stage's own"
                + " numbers, so they move with its zero: after the stage controller is switched off or"
                + " re-zeroed, focus on the sample and set them again.");
        if (ctx.currentZ() == null) {
            text.append(" The configuration has no Z limits yet; Z moves are not checked.");
        }
        java.util.Map<String, Double> other = ctx.otherZValues();
        if (other != null && !other.isEmpty()) {
            List<String> parts = new ArrayList<>();
            other.forEach((name, z) -> parts.add(String.format(Locale.ROOT, "%s %.1f", name, z)));
            text.append(" Other Z values in this configuration, also absolute and set elsewhere (the insert's"
                            + " Calibrate... window or the file): ")
                    .append(String.join("; ", parts))
                    .append('.');
        }
        return text.toString();
    }

    /**
     * Reads the stage off the FX thread, shows it in {@code position}, and hands it (or null when
     * it could not be read) to {@code then} on the FX thread.
     */
    private static void readStage(Label position, java.util.function.Consumer<double[]> then) {
        Thread t = new Thread(
                () -> {
                    double[] xyz = null;
                    String text;
                    try {
                        MicroscopeController mc = MicroscopeController.getInstance();
                        if (mc == null || !mc.isConnected()) {
                            text = "Stage: not connected";
                        } else {
                            double[] xy = mc.getStagePositionXY();
                            double z = Double.NaN;
                            try {
                                z = mc.getStagePositionZ();
                            } catch (Exception zEx) {
                                logger.debug("Could not read the stage Z: {}", zEx.getMessage());
                            }
                            xyz = new double[] {xy[0], xy[1], z};
                            text = Double.isNaN(z)
                                    ? String.format(Locale.ROOT, "Stage: X = %.1f   Y = %.1f um", xy[0], xy[1])
                                    : String.format(
                                            Locale.ROOT, "Stage: X = %.1f   Y = %.1f   Z = %.1f um", xy[0], xy[1], z);
                        }
                    } catch (Exception ex) {
                        text = "Stage: unavailable (" + ex.getMessage() + ")";
                    }
                    double[] result = xyz;
                    String shown = text;
                    Platform.runLater(() -> {
                        position.setText(shown);
                        if (then != null) {
                            then.accept(result);
                        }
                    });
                },
                "qpsc-single-slide-calibration");
        t.setDaemon(true);
        t.start();
    }

    /** What the sketch shows, in words (pure; tested). */
    static String orientationText(Context ctx) {
        String placement =
                ctx.placementACaption() == null || ctx.placementACaption().isBlank()
                        ? "Placement A (as scanned)"
                        : ctx.placementACaption();
        return "The stage's travel limits, used for every insert and by the microscope server: no move outside"
                + " them is made. Seen from the front of the microscope (Stage View), with a slide in the middle"
                + " as the single-slide insert draws it; put a slide in as it was scanned: " + placement
                + ". Left and right edges: X "
                + (ctx.xInverted() ? "high, low" : "low, high")
                + "; top and bottom: Y " + (ctx.yInverted() ? "high, low" : "low, high") + ".";
    }

    /** Which side the label is on for placement A, from the caption: "right", "left" or null. */
    static String labelSide(String caption) {
        if (caption == null) {
            return null;
        }
        String c = caption.toLowerCase(Locale.ROOT);
        if (c.contains("right")) {
            return "right";
        }
        if (c.contains("left")) {
            return "left";
        }
        return null;
    }

    private static TextField field(double value) {
        TextField f = new TextField(String.format(Locale.ROOT, "%.1f", value));
        f.setPrefColumnCount(9);
        return f;
    }

    private static Double parse(TextField f) {
        try {
            return Double.parseDouble(f.getText().trim());
        } catch (NumberFormatException | NullPointerException e) {
            return null;
        }
    }

    private static Label bold(String s) {
        Label l = new Label(s);
        l.setStyle("-fx-font-weight: bold;");
        return l;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    /** The stage travel as a box, the slide in its middle, the label end and the edge names. */
    private static final class Sketch {
        static final double W = 460;
        static final double H = 230;
        final Canvas canvas = new Canvas(W, H);
        final Context ctx;

        Sketch(Context ctx) {
            this.ctx = ctx;
        }

        void draw(Double xLow, Double xHigh, Double yLow, Double yHigh) {
            GraphicsContext g = canvas.getGraphicsContext2D();
            g.clearRect(0, 0, W, H);
            double margin = 40;
            double boxW = W - 2 * margin;
            double boxH = H - 2 * margin;
            double travelW = xLow != null && xHigh != null ? Math.abs(xHigh - xLow) : 0;
            double travelH = yLow != null && yHigh != null ? Math.abs(yHigh - yLow) : 0;
            // Keep the travel's aspect ratio when it is known.
            if (travelW > 0 && travelH > 0) {
                double s = Math.min(boxW / travelW, boxH / travelH);
                boxW = travelW * s;
                boxH = travelH * s;
            }
            double bx = (W - boxW) / 2;
            double by = (H - boxH) / 2;
            g.setStroke(Color.GRAY);
            g.setLineWidth(1.5);
            g.strokeRect(bx, by, boxW, boxH);

            // The slide, centered, at its size relative to the travel when both are known.
            double sw = boxW * 0.8;
            double sh = boxH * 0.35;
            if (travelW > 0 && travelH > 0 && ctx.slideWidthUm() > 0 && ctx.slideHeightUm() > 0) {
                sw = Math.min(boxW, boxW * ctx.slideWidthUm() / travelW);
                sh = Math.min(boxH, boxH * ctx.slideHeightUm() / travelH);
            }
            double sx = bx + (boxW - sw) / 2;
            double sy = by + (boxH - sh) / 2;
            g.setFill(Color.web("#dfe9f5"));
            g.fillRect(sx, sy, sw, sh);
            g.setStroke(Color.web("#3a6ea5"));
            g.strokeRect(sx, sy, sw, sh);
            String side = labelSide(ctx.placementACaption());
            if (side != null) {
                double lw = sw * 0.28;
                double lx = "right".equals(side) ? sx + sw - lw : sx;
                g.setFill(Color.web("#c9b27c"));
                g.fillRect(lx, sy, lw, sh);
                g.setFill(Color.BLACK);
                g.setTextAlign(TextAlignment.CENTER);
                g.setTextBaseline(VPos.CENTER);
                g.fillText("label", lx + lw / 2, sy + sh / 2);
            }

            // Edge names with the values they will get.
            g.setFill(Color.BLACK);
            g.setTextBaseline(VPos.CENTER);
            String left = ctx.xInverted() ? edge("X high", xHigh) : edge("X low", xLow);
            String right = ctx.xInverted() ? edge("X low", xLow) : edge("X high", xHigh);
            String top = ctx.yInverted() ? edge("Y high", yHigh) : edge("Y low", yLow);
            String bottom = ctx.yInverted() ? edge("Y low", yLow) : edge("Y high", yHigh);
            g.setTextAlign(TextAlignment.CENTER);
            g.fillText(top, W / 2, by - 12);
            g.fillText(bottom, W / 2, by + boxH + 12);
            g.save();
            g.translate(bx - 12, H / 2);
            g.rotate(-90);
            g.fillText(left, 0, 0);
            g.restore();
            g.save();
            g.translate(bx + boxW + 12, H / 2);
            g.rotate(90);
            g.fillText(right, 0, 0);
            g.restore();
        }

        private static String edge(String name, Double v) {
            return v == null ? name + " ?" : String.format(Locale.ROOT, "%s %.0f", name, v);
        }
    }
}
