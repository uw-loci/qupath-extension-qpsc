package qupath.ext.qpsc.ui.liveviewer;

import javafx.scene.control.Labeled;
import qupath.ext.qpsc.ui.ThemeColors;

/**
 * Text tone of a status line in the Live Viewer and its Stage Control panel: a token color class
 * from qpsc.css (block phase2:live-stage), so it follows the light and dark themes.
 */
public enum LiveTone {
    NORMAL(null),
    MUTED("q-ls-muted"),
    OK("q-ls-ok"),
    WARN("q-ls-warn"),
    ERR("q-ls-err");

    private final String styleClass;

    LiveTone(String styleClass) {
        this.styleClass = styleClass;
    }

    /** Puts this tone on {@code label}, replacing any other tone. */
    public void apply(Labeled label) {
        if (label == null) {
            return;
        }
        // Change nothing when the tone is already on: callers set it on every frame.
        for (LiveTone t : values()) {
            if (t != this && t.styleClass != null) {
                label.getStyleClass().remove(t.styleClass);
            }
        }
        if (styleClass != null && label.getStyleClass().contains(styleClass)) {
            return;
        }
        if (styleClass != null) {
            label.getStyleClass().add(styleClass);
        }
    }

    /**
     * The tone for a color handed over as a {@link ThemeColors} value (the {@code LiveCameraHost}
     * status contract) or a plain color name; unknown values are {@link #NORMAL}.
     *
     * @param color e.g. {@link ThemeColors#ERROR}, "green", "red"
     */
    public static LiveTone fromColor(String color) {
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
