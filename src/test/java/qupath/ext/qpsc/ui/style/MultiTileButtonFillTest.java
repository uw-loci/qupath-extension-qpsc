package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.nio.file.Files;
import java.nio.file.Path;
import javafx.scene.control.Button;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Multi-Tile Refinement fills "Select tile" blue and "Solve & Save" green, the colors of their
 * step lines. Inside a QPSC window the stylesheet sets every button's fill, so the inline
 * {@code -fx-base} those buttons used no longer colors them: white text on the card-white fill.
 * The q-wbg-fill classes do, with readable text, in both themes.
 */
class MultiTileButtonFillTest {

    static final String OLD_BLUE = "-fx-font-weight: bold; -fx-base: #1565C0; -fx-text-fill: white;";

    @BeforeAll
    static void setUp() {
        FxSupport.startToolkit();
    }

    @AfterAll
    static void reset() throws Exception {
        fx(() -> {
            QpscTheme.set(Theme.LIGHT);
            return null;
        });
    }

    /** The button's fill and text color, sampled from a render. */
    static Color[] render(Theme theme, String inlineStyle, String styleClass) throws Exception {
        return fx(() -> {
            Button b = new Button("Select tile");
            if (inlineStyle != null) {
                b.setStyle(inlineStyle);
            }
            if (styleClass != null) {
                b.getStyleClass().add(styleClass);
            }
            StackPane root = new StackPane(b);
            root.setStyle("-fx-padding: 10;");
            FxSupport.themedScene(root, theme, 160, 60);
            FxSupport.settle(root, 160, 60);
            WritableImage img = FxSupport.snapshot(root);
            PixelReader pr = img.getPixelReader();
            var bounds = b.localToScene(b.getBoundsInLocal());
            Color fill = pr.getColor((int) bounds.getMinX() + 4, (int) bounds.getMinY() + 4);
            Color text = (Color) ((javafx.scene.text.Text) b.lookup(".text")).getFill();
            return new Color[] {fill, text};
        });
    }

    @Test
    void theOldInlineBaseNoLongerColorsTheButton() throws Exception {
        Color[] c = render(Theme.LIGHT, OLD_BLUE, null);
        assertTrue(
                StyleAudit.contrast(c[0], c[1]) < 1.5,
                "the defect this replaces: white text on the stylesheet's white fill, " + StyleAudit.hex(c[1]) + " on "
                        + StyleAudit.hex(c[0]));
    }

    @Test
    void stepFillsAreColoredAndReadableInBothThemes() throws Exception {
        for (Theme t : Theme.values()) {
            for (String cls : new String[] {"q-wbg-fill-blue", "q-wbg-fill-green"}) {
                Color[] c = render(t, null, cls);
                double ratio = StyleAudit.contrast(c[0], c[1]);
                assertTrue(
                        ratio >= 4.5,
                        cls + " " + t + ": text " + StyleAudit.hex(c[1]) + " on " + StyleAudit.hex(c[0]) + " is "
                                + ratio);
                assertTrue(
                        c[0].getSaturation() > 0.2,
                        cls + " " + t + ": the fill should be the step color, got " + StyleAudit.hex(c[0]));
            }
        }
    }

    @Test
    void multiTileRefinementSetsNoInlineBase() throws Exception {
        String src =
                Files.readString(Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/MultiTileRefinement.java"));
        assertFalse(src.contains("-fx-base"), "button colors come from q-wbg-fill classes, not an inline -fx-base");
    }
}
