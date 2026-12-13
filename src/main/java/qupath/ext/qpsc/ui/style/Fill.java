package qupath.ext.qpsc.ui.style;

import javafx.scene.Node;

/**
 * A filled button (or bar) in a token color: a qpsc.css class ({@code q-fill-*}, {@code q-danger},
 * {@code q-busy}) with the on-accent text color, a focus ring, and the ordinary dashed look when
 * disabled. Every pair measured at least 4.5:1 in both themes (design doc, section 2).
 *
 * <p>Use it instead of an inline {@code -fx-base}: qpsc.css sets every button's fill from the
 * tokens, so {@code -fx-base} no longer colors a button in a QPSC window (a button painted that
 * way with white text came out white on white). {@code InlineStyleColorTest} fails on one.
 */
public enum Fill {
    /** A state that is on or good (Live on): -q-ok. */
    OK("q-fill-ok"),
    /** A caution fill: -q-warn. */
    WARN("q-fill-warn"),
    /** Busy (the microscope is focusing): -q-warn, and it stays filled while disabled. */
    BUSY("q-busy"),
    /** A destructive or risky action (Stop, Cancel the scan, Abort All, Continue anyway): -q-err. */
    DANGER("q-danger"),
    /** The accent, for a primary action that is not the default button. */
    ACCENT("q-fill-accent"),
    /** The blue of a numbered step whose text names the button by color. */
    STEP_BLUE("q-fill-step-blue"),
    /** The orange of a numbered step. */
    STEP_ORANGE("q-fill-step-orange"),
    /** The teal of a numbered step. */
    STEP_TEAL("q-fill-step-teal"),
    /** The green of a numbered step. */
    STEP_GREEN("q-fill-step-green");

    private final String styleClass;

    Fill(String styleClass) {
        this.styleClass = styleClass;
    }

    /** The qpsc.css class. */
    public String styleClass() {
        return styleClass;
    }

    /**
     * Puts this fill on {@code node}, replacing any other fill.
     *
     * @param node usually a Button; null is ignored
     */
    public void apply(Node node) {
        if (node == null) {
            return;
        }
        clear(node);
        node.getStyleClass().add(styleClass);
    }

    /**
     * Removes every fill from {@code node}, leaving the plain button look.
     *
     * @param node the node; null is ignored
     */
    public static void clear(Node node) {
        if (node == null) {
            return;
        }
        for (Fill f : values()) {
            node.getStyleClass().remove(f.styleClass);
        }
    }

    /**
     * Sets or clears the fill.
     *
     * @param node the node
     * @param fill the fill, or null for none
     */
    public static void set(Node node, Fill fill) {
        if (fill == null) {
            clear(node);
        } else {
            fill.apply(node);
        }
    }
}
