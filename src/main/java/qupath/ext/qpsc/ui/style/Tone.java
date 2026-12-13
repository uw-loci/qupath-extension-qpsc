package qupath.ext.qpsc.ui.style;

import javafx.scene.Node;
import qupath.ext.qpsc.ui.ThemeColors;

/**
 * Text tone of a status line or a word: a token color class from qpsc.css ({@code q-tone-*}), so
 * it follows QuPath's light and dark themes. Works on Labels and other Labeled controls (text
 * fill) and on Text runs (fill). A tone says how something stands; say it in words as well, never
 * by color alone.
 *
 * <p>For a filled button or bar use {@link Fill}. Never an inline {@code -fx-text-fill} color:
 * {@code InlineStyleColorTest} fails on one.
 */
public enum Tone {
    /** The plain text color (removes any tone). */
    NORMAL(null),
    /** Secondary text, -q-text-2. */
    MUTED("q-tone-muted"),
    /** Not applicable / not measured: the secondary color, a separate class so it reads in code. */
    NA("q-tone-na"),
    /** Done, in range, connected: -q-ok. */
    OK("q-tone-ok"),
    /** Needs a look: -q-warn. */
    WARN("q-tone-warn"),
    /** Failed or out of range: -q-err. */
    ERR("q-tone-err"),
    /** Information, a link-like note: -q-accent. */
    INFO("q-tone-info");

    private final String styleClass;

    Tone(String styleClass) {
        this.styleClass = styleClass;
    }

    /** The qpsc.css class, or null for {@link #NORMAL}. */
    public String styleClass() {
        return styleClass;
    }

    /**
     * Puts this tone on {@code node}, replacing any other tone. Cheap to call on every frame: a
     * tone already on the node changes nothing.
     *
     * @param node a Label, any Labeled, or a Text; null is ignored
     */
    public void apply(Node node) {
        if (node == null) {
            return;
        }
        var classes = node.getStyleClass();
        for (Tone t : values()) {
            if (t != this && t.styleClass != null) {
                classes.remove(t.styleClass);
            }
        }
        if (styleClass != null && !classes.contains(styleClass)) {
            classes.add(styleClass);
        }
    }

    /**
     * The tone for a color handed over as a {@link ThemeColors} value (the {@code LiveCameraHost}
     * status contract) or a plain color name; unknown values are {@link #NORMAL}.
     *
     * @param color e.g. {@link ThemeColors#ERROR}, "green", "red"
     */
    public static Tone fromColor(String color) {
        if (color == null) {
            return NORMAL;
        }
        if (color.equals(ThemeColors.ERROR) || color.equalsIgnoreCase("red")) {
            return ERR;
        }
        if (color.equals(ThemeColors.SUCCESS) || color.equalsIgnoreCase("green")) {
            return OK;
        }
        if (color.equals(ThemeColors.WARNING) || color.equalsIgnoreCase("orange")) {
            return WARN;
        }
        if (color.equals(ThemeColors.MUTED) || color.equals(ThemeColors.INFO) || color.equalsIgnoreCase("gray")) {
            return MUTED;
        }
        return NORMAL;
    }
}
