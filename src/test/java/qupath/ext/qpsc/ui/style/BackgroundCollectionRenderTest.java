package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import javafx.scene.Group;
import javafx.scene.Parent;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.background.BackgroundCollectionController;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Renders the Background Collection window the way it is built for the real dialog, with a long
 * background folder path, in QuPath's light and dark themes, at its default size (620 x 700) and
 * at 80 % width, and holds it to the style audit: nothing cut, short or overflowing, body text at
 * least 4.5:1, large text, icons and edges at least 3:1. PNGs go to build/qpsc-style-renders.
 *
 * <p>The settings content ({@code createDialogContent}) is rendered on its own as well as inside
 * the whole dialog pane: the content builder exists in the window before and after its
 * conversion, so the same test ran against both.
 */
class BackgroundCollectionRenderTest {

    static final double WIDTH = 620;
    static final double HEIGHT = 700;
    static final String LONG_FOLDER = "F:\\QPSC_Projects\\2026-12_JoVE_collagen_liver_L002\\backgrounds\\LOCI_PPM_OWS3";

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

    /** The settings content alone, in a scroll pane as in the dialog. FX thread. */
    static Region content(BackgroundCollectionController c) throws ReflectiveOperationException {
        Method m = BackgroundCollectionController.class.getDeclaredMethod("createDialogContent");
        m.setAccessible(true);
        Region content = (Region) m.invoke(c);
        longFolder(c);
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        return sp;
    }

    /** The whole dialog pane (band, cards, buttons, footer), taken out of its window. FX thread. */
    @SuppressWarnings("unchecked")
    static Region dialogPane(BackgroundCollectionController c) throws ReflectiveOperationException {
        Method m = BackgroundCollectionController.class.getDeclaredMethod("buildDialog", CompletableFuture.class);
        m.setAccessible(true);
        Dialog<Object> dialog = (Dialog<Object>) m.invoke(c, new CompletableFuture<>());
        longFolder(c);
        DialogPane pane = dialog.getDialogPane();
        Parent parent = pane.getParent();
        if (parent instanceof Pane p) {
            p.getChildren().remove(pane);
        } else if (pane.getScene() != null && pane.getScene().getRoot() == pane) {
            pane.getScene().setRoot(new Group());
        }
        return pane;
    }

    static void longFolder(BackgroundCollectionController c) throws ReflectiveOperationException {
        Field f = BackgroundCollectionController.class.getDeclaredField("outputPathField");
        f.setAccessible(true);
        ((TextField) f.get(c)).setText(LONG_FOLDER);
    }

    interface Builder {
        Region build(BackgroundCollectionController c) throws ReflectiveOperationException;
    }

    static QpscStyleRenderTest.Result renderSettled(String name, Builder builder, Theme theme) throws Exception {
        Region root = fx(() -> builder.build(new BackgroundCollectionController()));
        // The exposure controls and the validity panel fill in from a pool thread; let them land.
        Thread.sleep(1500);
        FxSupport.flush();
        return QpscStyleRenderTest.render(name, s -> root, theme, WIDTH, HEIGHT);
    }

    @Test
    void contentPassesTheAuditInBothThemes() throws Exception {
        audit(Map.of("bgc_content", BackgroundCollectionRenderTest::content));
    }

    @Test
    void dialogPassesTheAuditInBothThemes() throws Exception {
        audit(Map.of("bgc_dialog", BackgroundCollectionRenderTest::dialogPane));
    }

    static void audit(Map<String, Builder> builders) throws Exception {
        Map<String, QpscStyleRenderTest.Result> results = new LinkedHashMap<>();
        for (Theme t : Theme.values()) {
            for (ModalityIdentity id : List.of(QpscStyleRenderTest.PPM, QpscStyleRenderTest.HARD)) {
                fx(() -> {
                    QpscStyle.setCurrentModalityForRender(id);
                    return null;
                });
                for (var e : builders.entrySet()) {
                    String name = e.getKey() + "_" + id.key();
                    results.put(name + " " + t, renderSettled(name, e.getValue(), t));
                }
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
}
