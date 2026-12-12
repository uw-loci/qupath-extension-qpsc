package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.acquisition.AcquisitionWizardDialog;
import qupath.ext.qpsc.ui.calibration.CalibrationChecker.ModeStatus;
import qupath.ext.qpsc.ui.calibration.CalibrationChecker.Status;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Renders the Acquisition Wizard (expanded, and collapsed to its pill) the way it is built for a
 * real window, with the longest status texts the checklist can show, in QuPath's light and dark
 * themes, and holds it to the style audit: nothing cut, short or overflowing at its 520 px width
 * and at 80 %, body text at least 4.5:1, large text, icons and edges at least 3:1. PNGs go to
 * build/qpsc-style-renders.
 *
 * <p>The wizard is built through its private builders (reflection), so the test needs no hook in
 * the production class and ran unchanged against the window before its conversion.
 */
class WizardRenderTest {

    static final double WIDTH = 520;

    @BeforeAll
    static void setUp() {
        FxSupport.startToolkit();
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory(QpscStyleRenderTest.PALETTE));
    }

    @AfterAll
    static void reset() throws Exception {
        fx(() -> {
            QpscTheme.set(Theme.LIGHT);
            QpscStyle.setCurrentModalityForRender(ModalityIdentity.NONE);
            return null;
        });
    }

    /** The wizard's two views, built but not shown. */
    record Built(AcquisitionWizardDialog dialog, Region expanded, Region pill) {}

    /** Builds the wizard's expanded view and its pill through the private builders. FX thread. */
    static Built build() throws ReflectiveOperationException {
        AcquisitionWizardDialog dialog = new AcquisitionWizardDialog();
        Field stageField = AcquisitionWizardDialog.class.getDeclaredField("wizardStage");
        stageField.setAccessible(true);
        stageField.set(null, new Stage());
        Region expanded = (Region) invoke(dialog, "buildExpandedContent");
        Region pill = (Region) invoke(dialog, "buildCollapsedContent");
        pill.setVisible(true);
        pill.setManaged(true);
        return new Built(dialog, expanded, pill);
    }

    /**
     * Posts the longest statuses each step can show, two of them with one line per white-balance
     * mode. The wizard applies them with runLater, like the real refresh. FX thread.
     */
    static void showLongStatuses(AcquisitionWizardDialog dialog) throws ReflectiveOperationException {
        Method update = AcquisitionWizardDialog.class.getDeclaredMethod("updateStepStatus", int.class, List.class);
        update.setAccessible(true);
        update.invoke(dialog, 0, List.of(new ModeStatus(null, Status.NOT_READY, "Not connected to microscope server")));
        update.invoke(
                dialog,
                1,
                List.of(
                        new ModeStatus("Per-angle", Status.READY, "4 angles"),
                        new ModeStatus("Simple", Status.WARNING, "not calibrated")));
        update.invoke(
                dialog,
                2,
                List.of(
                        new ModeStatus("Per-angle", Status.READY, "valid"),
                        new ModeStatus("Simple", Status.WARNING, "stale")));
        update.invoke(
                dialog,
                3,
                List.of(new ModeStatus(
                        null, Status.NOT_READY, "No alignment for LOCI_PPM_OWS3 - run Microscope Alignment first")));
    }

    static Object invoke(Object target, String name) throws ReflectiveOperationException {
        Method m = target.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(target);
    }

    @Test
    void wizardPassesTheAuditInBothThemes() throws Exception {
        Map<String, QpscStyleRenderTest.Result> results = new LinkedHashMap<>();
        for (Theme t : Theme.values()) {
            for (ModalityIdentity id : List.of(QpscStyleRenderTest.PPM, QpscStyleRenderTest.HARD)) {
                fx(() -> {
                    QpscStyle.setCurrentModalityForRender(id);
                    return null;
                });
                String name = "wizard_" + id.key();
                results.put(name + " " + t, renderSettled(name, false, t, WIDTH));
                // The pill is a window sized to its content and cannot be made narrower, so only
                // its default-width findings count.
                var pill = renderSettled(name + "_pill", true, t, 0);
                results.put(
                        name + "_pill " + t,
                        new QpscStyleRenderTest.Result(
                                pill.offenders().stream()
                                        .filter(o -> !o.startsWith("80%"))
                                        .toList(),
                                pill.under(),
                                pill.png()));
            }
        }
        StringBuilder report = new StringBuilder();
        results.forEach((k, r) -> {
            if (!r.offenders().isEmpty() || !r.under().isEmpty()) {
                report.append("\n").append(k).append(" (").append(r.png()).append(")");
                r.offenders().forEach(o -> report.append("\n  ").append(o));
                r.under().forEach(u -> report.append("\n  ").append(u));
            }
        });
        assertEquals("", report.toString(), "audit findings");
    }

    /**
     * Renders after the wizard's runLater status updates have run. The pill (width 0) is measured
     * at its own preferred width: it is a window that sizes to its content.
     */
    static QpscStyleRenderTest.Result renderSettled(String name, boolean pill, Theme theme, double width)
            throws Exception {
        Built b = fx(WizardRenderTest::build);
        // Building starts the wizard's own status refresh (config reads on a pool thread, posted
        // back with runLater); let it land first so the long statuses below are the ones drawn.
        Thread.sleep(1500);
        FxSupport.flush();
        fx(() -> {
            showLongStatuses(b.dialog());
            return null;
        });
        FxSupport.flush();
        // As in the real scene: the view sits in a see-through StackPane root.
        javafx.scene.layout.StackPane root = new javafx.scene.layout.StackPane(pill ? b.pill() : b.expanded());
        root.getStyleClass().add("q-wbg-transparent-root");
        double w = width;
        if (w <= 0) {
            w = fx(() -> {
                javafx.scene.Scene s = FxSupport.themedScene(root, theme, 2000, 400);
                root.applyCss();
                double pw = Math.ceil(root.prefWidth(-1)) + 1;
                s.setRoot(new javafx.scene.Group());
                return pw;
            });
        }
        return renderSizedToScene(name, root, theme, w);
    }

    /**
     * A snapshot of exactly the window's area. The frame's drop shadow reaches past the root's
     * bounds, and a plain snapshot would start at the shadow and put every pixel off by its size
     * (the real transparent stage is the size of its scene and shows none of it).
     */
    static javafx.scene.image.WritableImage snapshotAt(Region root, double w, double h) {
        javafx.scene.SnapshotParameters p = new javafx.scene.SnapshotParameters();
        p.setViewport(new javafx.geometry.Rectangle2D(0, 0, w, h));
        return root.snapshot(p, null);
    }

    /**
     * Like {@link QpscStyleRenderTest#render}, but the window is sized to its content at both
     * widths, as the wizard's stage is (sizeToScene): at 80 % width the height is measured again
     * instead of kept, so wrapped lines get the room the real window gives them.
     */
    static QpscStyleRenderTest.Result renderSizedToScene(String name, Region root, Theme theme, double w)
            throws Exception {
        return fx(() -> {
            javafx.scene.Scene scene = FxSupport.themedScene(root, theme, w, 3000);
            FxSupport.settle(root, w, 3000);
            double h = Math.ceil(root.prefHeight(w)) + 1;
            scene.setRoot(new javafx.scene.Group());
            FxSupport.themedScene(root, theme, w, h);
            FxSupport.settle(root, w, h);
            root.snapshot(null, null);
            FxSupport.settle(root, w, h);
            javafx.scene.image.WritableImage img = snapshotAt(root, w, h);
            String suffix = "_" + theme.name().toLowerCase(java.util.Locale.ROOT);
            java.nio.file.Path png = FxSupport.renderDir().resolve(name + suffix + ".png");
            FxSupport.writePng(img, png);
            List<String> offenders = new java.util.ArrayList<>();
            StyleAudit.scan(root, w).forEach(o -> offenders.add("default: " + o));
            List<StyleAudit.Finding> under = new java.util.ArrayList<>();
            for (StyleAudit.Finding f : StyleAudit.measure(root, img)) {
                if (f.under()) {
                    under.add(f);
                }
            }
            double w8 = Math.floor(w * 0.8);
            FxSupport.settle(root, w8, 3000);
            double h8 = Math.ceil(root.prefHeight(w8)) + 1;
            FxSupport.settle(root, w8, h8);
            FxSupport.writePng(snapshotAt(root, w8, h8), FxSupport.renderDir().resolve(name + "_80" + suffix + ".png"));
            StyleAudit.scan(root, w8).forEach(o -> offenders.add("80%: " + o));
            return new QpscStyleRenderTest.Result(offenders, under, png);
        });
    }
}
