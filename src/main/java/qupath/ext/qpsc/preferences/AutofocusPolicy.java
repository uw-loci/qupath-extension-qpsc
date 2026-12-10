package qupath.ext.qpsc.preferences;

/**
 * Whether an acquisition runs autofocus. Autofocus is off when the operator disabled all
 * autofocus in the preferences, or when the run is a Z-stack and "Autofocus off for Z-stacks"
 * is selected in the acquisition dialog.
 */
public final class AutofocusPolicy {

    private AutofocusPolicy() {}

    /** Whether the acquisition being set up runs without autofocus. */
    public static boolean offForAcquisition() {
        return off(
                QPPreferenceDialog.getDisableAllAutofocus(),
                PersistentPreferences.isZStackEnabled(),
                ZStackSelection.isAutofocusOffForZStacks());
    }

    /** Why autofocus is off, for status text; null when it is on. */
    public static String offReason() {
        if (QPPreferenceDialog.getDisableAllAutofocus()) {
            return "Disable All Autofocus is on in Preferences";
        }
        if (PersistentPreferences.isZStackEnabled() && ZStackSelection.isAutofocusOffForZStacks()) {
            return "\"Autofocus off for Z-stacks\" is selected under Z-STACK OPTIONS";
        }
        return null;
    }

    static boolean off(boolean disableAll, boolean zStack, boolean offForZStacks) {
        return disableAll || (zStack && offForZStacks);
    }
}
