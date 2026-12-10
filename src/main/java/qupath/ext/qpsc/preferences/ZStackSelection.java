package qupath.ext.qpsc.preferences;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.StringProperty;
import qupath.ext.qpsc.model.ZStackPlan;
import qupath.lib.gui.prefs.PathPrefs;

/**
 * The Z-stack the acquisition dialog describes: how it is specified, and the stage Z values it
 * was given. The mode and the autofocus choice are saved; the Z values last only for the
 * session, because a stage Z from an earlier day may be nowhere near the sample.
 */
public final class ZStackSelection {

    /** How the stack is specified. */
    public enum Mode {
        /** A center Z and a distance each way. */
        CENTER,
        /** The Z of the two ends. */
        TOP_BOTTOM
    }

    private static final StringProperty modeProperty =
            PathPrefs.createPersistentPreference("qpscZStackMode", Mode.CENTER.name());
    private static final BooleanProperty autofocusOffProperty =
            PathPrefs.createPersistentPreference("qpscZStackAutofocusOff", true);

    private static volatile Double centerUm;
    private static volatile Double topUm;
    private static volatile Double bottomUm;

    private ZStackSelection() {}

    public static Mode getMode() {
        try {
            return Mode.valueOf(modeProperty.get());
        } catch (IllegalArgumentException | NullPointerException e) {
            return Mode.CENTER;
        }
    }

    public static void setMode(Mode mode) {
        modeProperty.set(mode == null ? Mode.CENTER.name() : mode.name());
    }

    /** Whether a Z-stack runs without autofocus whatever the autofocus settings say. */
    public static boolean isAutofocusOffForZStacks() {
        return autofocusOffProperty.get();
    }

    public static void setAutofocusOffForZStacks(boolean off) {
        autofocusOffProperty.set(off);
    }

    /** Center Z for {@link Mode#CENTER}, or null for "where the stage is when the run starts". */
    public static Double getCenterUm() {
        return centerUm;
    }

    public static void setCenterUm(Double z) {
        centerUm = z;
    }

    public static Double getTopUm() {
        return topUm;
    }

    public static void setTopUm(Double z) {
        topUm = z;
    }

    public static Double getBottomUm() {
        return bottomUm;
    }

    public static void setBottomUm(Double z) {
        bottomUm = z;
    }

    /** Whether {@link Mode#TOP_BOTTOM} is selected and still lacks one of its two Z values. */
    public static boolean isTopBottomIncomplete() {
        return getMode() == Mode.TOP_BOTTOM && (topUm == null || bottomUm == null);
    }

    /** The stack as currently specified. */
    public static ZStackPlan plan() {
        double step = PersistentPreferences.getZStackStep();
        Double top = topUm;
        Double bottom = bottomUm;
        if (getMode() == Mode.TOP_BOTTOM && top != null && bottom != null) {
            return ZStackPlan.between(top, bottom, step);
        }
        return new ZStackPlan(getMode() == Mode.CENTER ? centerUm : null, PersistentPreferences.getZStackRange(), step);
    }

    /** Distance from the lowest to the highest plane of the stack as currently specified. */
    public static double rangeUm() {
        return plan().rangeUm();
    }
}
