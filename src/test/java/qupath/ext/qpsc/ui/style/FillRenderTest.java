package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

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
 * Every {@link Fill} colors a button, plain or default, with readable text, in both themes.
 * Inside a QPSC window the stylesheet sets every button's fill, so the inline {@code -fx-base}
 * these buttons used ("Select tile" blue, "Solve & Save" green, Cancel red, the SIFT buttons) no
 * longer colored them: white text on the card-white fill. {@code InlineStyleColorTest} keeps
 * {@code -fx-base} out of main code.
 */
class FillRenderTest {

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
        return render(theme, inlineStyle, styleClass, false, false);
    }

    static Color[] render(Theme theme, String inlineStyle, String styleClass, boolean asDefault, boolean disabled)
            throws Exception {
        return fx(() -> {
            Button b = new Button("Select tile");
            if (inlineStyle != null) {
                b.setStyle(inlineStyle);
            }
            if (styleClass != null) {
                b.getStyleClass().add(styleClass);
            }
            b.setDefaultButton(asDefault);
            b.setDisable(disabled);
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
    void everyFillIsColoredAndReadableInBothThemesPlainAndDefault() throws Exception {
        for (Theme t : Theme.values()) {
            for (Fill f : Fill.values()) {
                for (boolean asDefault : new boolean[] {false, true}) {
                    Color[] c = render(t, null, f.styleClass(), asDefault, false);
                    String what = f + " " + t + (asDefault ? " default" : "");
                    double ratio = StyleAudit.contrast(c[0], c[1]);
                    assertTrue(
                            ratio >= 4.5,
                            what + ": text " + StyleAudit.hex(c[1]) + " on " + StyleAudit.hex(c[0]) + " is " + ratio);
                    assertTrue(
                            c[0].getSaturation() > 0.2,
                            what + ": the fill should be its color, got " + StyleAudit.hex(c[0]));
                }
            }
        }
    }

    @Test
    void busyStaysFilledWhenDisabledOthersLookDisabled() throws Exception {
        for (Theme t : Theme.values()) {
            Color[] busy = render(t, null, Fill.BUSY.styleClass(), false, true);
            assertTrue(busy[0].getSaturation() > 0.2, "busy keeps its fill " + t + ": " + StyleAudit.hex(busy[0]));
            for (Fill f : Fill.values()) {
                if (f == Fill.BUSY) {
                    continue;
                }
                for (boolean asDefault : new boolean[] {false, true}) {
                    Color[] c = render(t, null, f.styleClass(), asDefault, true);
                    assertTrue(
                            c[0].getSaturation() < 0.1,
                            "disabled " + f + " " + t + (asDefault ? " default" : "") + " is plain: "
                                    + StyleAudit.hex(c[0]));
                }
            }
        }
    }

    /** The attention pulse and the stage-position halo glow in token colors, per theme. */
    @Test
    void glowsTakeTheirColorFromTheTokens() throws Exception {
        for (Theme t : Theme.values()) {
            Color[] c = fx(() -> {
                Button b = new Button("Select tile");
                Button h = new Button("Use stage position");
                h.getStyleClass().add("q-halo-err");
                StackPane root = new StackPane(b, h);
                FxSupport.themedScene(root, t, 200, 80);
                root.applyCss();
                qupath.ext.qpsc.ui.AttentionPulse pulse = new qupath.ext.qpsc.ui.AttentionPulse();
                pulse.highlight(b, Fill.STEP_BLUE);
                Color glow = ((javafx.scene.effect.DropShadow) b.getEffect()).getColor();
                Color halo = ((javafx.scene.effect.DropShadow) h.getEffect()).getColor();
                pulse.clear();
                root.applyCss();
                Color after = b.getEffect() == null ? Color.TRANSPARENT : Color.BLACK;
                return new Color[] {glow, halo, after};
            });
            assertEquals(Color.web(t == Theme.LIGHT ? "#1565C0" : "#90CAF9"), c[0], "pulse " + t);
            assertEquals(Color.web(t == Theme.LIGHT ? "#B3261E" : "#FF8A80"), c[1], "halo " + t);
            assertEquals(Color.TRANSPARENT, c[2], "clear() removes the glow");
        }
    }
}
