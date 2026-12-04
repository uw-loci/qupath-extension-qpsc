package qupath.ext.qpsc.ui.stagemap;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.QpscWindows;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.projects.Project;

/**
 * Corrects the scanner alignment (the preset the Stage Map draws the macro with, for the selected
 * Source on this microscope) from one click: the operator centers the stage on something they can
 * find on the slide overview, then Shift+clicks it there. The difference between where the map
 * draws that spot and where the stage is moves the preset, so every slide from that scanner lands
 * right again, as after the stage's zero moved (a power cycle or re-home). Rotation and scale are
 * kept. The open slide's own alignment, which the map draws from when it has one, can be moved by
 * the same amount.
 */
public final class StageMapAlignmentCorrection {

    private static final Logger logger = LoggerFactory.getLogger(StageMapAlignmentCorrection.class);
    private static Stage open;

    /** What the Stage Map knows when the window opens. */
    public record Context(
            String presetName,
            String pairLabel,
            String configDir,
            Project<BufferedImage> project,
            String sampleName,
            boolean slideHasOwnAlignment,
            Runnable onApplied) {}

    private StageMapAlignmentCorrection() {}

    /** The shift that moves the drawn point onto the stage position, in um (pure; tested). */
    static double[] shift(double[] drawnStagePoint, double[] stagePosition) {
        return new double[] {stagePosition[0] - drawnStagePoint[0], stagePosition[1] - drawnStagePoint[1]};
    }

    /** Opens the window, or brings an open one to the front. FX thread. */
    public static void show(Context ctx) {
        if (open != null && open.isShowing()) {
            open.toFront();
            return;
        }
        Stage stage = new Stage();
        QpscWindows.track(stage);
        open = stage;
        stage.setTitle("Correct Scanner Alignment");
        stage.initModality(Modality.NONE);
        QuPathGUI gui = QuPathGUI.getInstance();
        if (gui != null && gui.getStage() != null) {
            stage.initOwner(gui.getStage());
        }

        Label steps = new Label("Corrects the scanner alignment " + ctx.pairLabel() + " ('" + ctx.presetName()
                + "') for every slide, as after the stage's zero moved.\n\n"
                + "1. Move the stage until something you can find on the slide overview (a tissue corner, a"
                + " scratch, the label edge) is in the middle of the Live Viewer: double-click it there.\n"
                + "2. Shift+click that same spot on the slide overview in the Stage Map.\n"
                + "3. Check the shift below, then press Correct alignment. Shift+click again to try another"
                + " spot.\n\n"
                + "The slide must be in the holder as it was scanned (placement A). Rotation and scale stay"
                + " as aligned; only the position changes. A spot near the green box is most accurate.");
        steps.setWrapText(true);
        steps.setMaxWidth(480);
        steps.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        Label status = new Label("Waiting for a Shift+click on the slide overview...");
        status.setWrapText(true);
        status.setMaxWidth(480);
        status.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        CheckBox slideToo = new CheckBox("Also move this slide's own alignment (" + ctx.sampleName() + ")");
        slideToo.setMnemonicParsing(false);
        slideToo.setSelected(ctx.slideHasOwnAlignment());
        slideToo.setVisible(ctx.slideHasOwnAlignment());
        slideToo.setManaged(ctx.slideHasOwnAlignment());
        slideToo.setWrapText(true);
        slideToo.setMaxWidth(480);
        Button apply = new Button("Correct alignment");
        apply.setDisable(true);
        Button close = new Button("Close");
        VBox root = new VBox(10, steps, status, slideToo, new HBox(8, apply, close));
        root.setPadding(new Insets(12));
        root.setPrefWidth(510);
        stage.setScene(new Scene(root));

        AtomicBoolean done = new AtomicBoolean(false);
        AtomicReference<double[]> pending = new AtomicReference<>();

        Runnable finish = () -> {
            if (done.compareAndSet(false, true)) {
                StageMapWindow.disarmPositionPick();
                stage.close();
                open = null;
            }
        };
        close.setOnAction(e -> finish.run());
        stage.setOnHidden(e -> finish.run());

        apply.setOnAction(e -> {
            double[] d = pending.get();
            if (d == null) {
                return;
            }
            apply.setDisable(true);
            String note = String.format(
                    Locale.ROOT,
                    "Moved by (%.1f, %.1f) um from a Stage Map click on %s",
                    d[0],
                    d[1],
                    java.time.LocalDateTime.now().withNano(0));
            try {
                new AffineTransformManager(ctx.configDir()).shiftPreset(ctx.presetName(), d[0], d[1], note);
            } catch (Exception ex) {
                UserErrors.show(
                        logger,
                        "Correct Scanner Alignment - Error",
                        "The scanner alignment was not changed: " + ex.getMessage());
                apply.setDisable(false);
                return;
            }
            String slideText = "";
            if (slideToo.isVisible() && slideToo.isSelected() && ctx.project() != null) {
                boolean moved = AffineTransformManager.shiftSlideAlignment(ctx.project(), ctx.sampleName(), d[0], d[1]);
                slideText = moved
                        ? " This slide's own alignment moved too."
                        : " This slide's own alignment could not be moved (see the log).";
            }
            String msg = String.format(
                    Locale.ROOT,
                    "Scanner alignment '%s' moved by %.0f um in X and %.0f um in Y.%s The previous one is kept"
                            + " in saved_transforms.json.before-shift-<time>.",
                    ctx.presetName(),
                    d[0],
                    d[1],
                    slideText);
            Dialogs.showInfoNotification("Correct Scanner Alignment", msg);
            if (ctx.onApplied() != null) {
                ctx.onApplied().run();
            }
            finish.run();
        });

        arm(status, apply, pending, done);
        stage.show();
        // The wrapped labels know their height only once laid out at the window's width. The
        // minimum keeps a remembered smaller size (window position managers restore one by title)
        // from hiding the buttons.
        Platform.runLater(() -> {
            stage.sizeToScene();
            stage.setMinWidth(stage.getWidth());
            stage.setMinHeight(stage.getHeight());
        });
    }

    /** Arms the Stage Map's one-shot Shift+click pick, again after each pick, until the window closes. */
    private static void arm(Label status, Button apply, AtomicReference<double[]> pending, AtomicBoolean done) {
        if (done.get()) {
            return;
        }
        StageMapWindow.armPositionPick(drawn -> Platform.runLater(() -> {
            if (done.get()) {
                return;
            }
            onPick(drawn, status, apply, pending);
            arm(status, apply, pending, done);
        }));
    }

    private static void onPick(double[] drawn, Label status, Button apply, AtomicReference<double[]> pending) {
        apply.setDisable(true);
        pending.set(null);
        status.setText("Reading the stage position...");
        Thread t = new Thread(
                () -> {
                    double[] stage;
                    try {
                        stage = MicroscopeController.getInstance().getStagePositionXY();
                    } catch (Exception ex) {
                        logger.warn("Correct scanner alignment: could not read the stage: {}", ex.getMessage());
                        Platform.runLater(() -> status.setText(
                                "Could not read the stage position (" + ex.getMessage() + "); Shift+click again."));
                        return;
                    }
                    double[] d = shift(drawn, stage);
                    logger.info(
                            "Correct scanner alignment: the map draws the clicked spot at ({}, {}), the stage is at"
                                    + " ({}, {}): a shift of ({}, {}) um",
                            fmt(drawn[0]),
                            fmt(drawn[1]),
                            fmt(stage[0]),
                            fmt(stage[1]),
                            fmt(d[0]),
                            fmt(d[1]));
                    Platform.runLater(() -> {
                        pending.set(d);
                        apply.setDisable(false);
                        status.setText(String.format(
                                Locale.ROOT,
                                "The map draws that spot at (%.0f, %.0f) um; the stage is at (%.0f, %.0f) um. Correct"
                                        + " alignment moves the scanner alignment, and with it the slide overview and"
                                        + " every later slide alignment made from it, by %.0f um in X and %.0f um in Y"
                                        + " (%.1f mm). Shift+click again to try another spot.",
                                drawn[0],
                                drawn[1],
                                stage[0],
                                stage[1],
                                d[0],
                                d[1],
                                Math.hypot(d[0], d[1]) / 1000.0));
                        if (status.getScene() != null && status.getScene().getWindow() != null) {
                            status.getScene().getWindow().sizeToScene();
                        }
                    });
                },
                "qpsc-correct-scanner-alignment");
        t.setDaemon(true);
        t.start();
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    /** The config folder of the active microscope, or null. */
    static String configDir(String configPath) {
        if (configPath == null || configPath.isBlank()) {
            return null;
        }
        File parent = new File(configPath).getParentFile();
        return parent == null ? null : parent.getPath();
    }
}
