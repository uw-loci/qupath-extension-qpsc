package qupath.ext.qpsc.service.microscope;

/**
 * Short, readable forms of the microscope server's error text for dialogs and notifications.
 * Micro-Manager errors arrive with the Java stack trace of the bridge appended; the operator needs
 * only the first line, and the full text is logged where it is received.
 */
public final class ServerErrorText {

    private ServerErrorText() {}

    /**
     * The first non-blank line of a server error, without a {@code FAILED:} prefix or a leading
     * Java exception class name.
     *
     * @param text the server's error text, may be null
     * @return the summary, or "Unknown server error" when there is none
     */
    public static String summary(String text) {
        if (text == null || text.isBlank()) {
            return "Unknown server error";
        }
        String first = text.strip()
                .lines()
                .filter(l -> !l.isBlank())
                .findFirst()
                .orElse("")
                .strip();
        if (first.startsWith("FAILED:")) {
            first = first.substring("FAILED:".length()).strip();
        }
        // "java.lang.Exception: Error in device ..." -> "Error in device ..."
        first = first.replaceFirst("^(java\\.lang\\.)?[A-Za-z]*(Exception|Error):\\s+", "");
        // A first line can still run into an inlined stack: cut at the first JNI or bridge frame.
        int frame = indexOfFrame(first);
        return (frame > 0 ? first.substring(0, frame) : first).strip();
    }

    private static final java.util.regex.Pattern DEVICE_ERROR =
            java.util.regex.Pattern.compile("Error in device \"([^\"]+)\"");

    /**
     * What the operator should do about a server error, when it is one QPSC recognizes, or null.
     * A Micro-Manager device error ({@code Error in device "Flash4": ...}) leaves the device
     * unusable until Micro-Manager is restarted (LC-PolScope Hamamatsu, 2026-12-05).
     */
    public static String advice(String text) {
        if (text == null) {
            return null;
        }
        java.util.regex.Matcher m = DEVICE_ERROR.matcher(text);
        if (m.find()) {
            return "Micro-Manager reports an error in its device \"" + m.group(1) + "\". If the device"
                    + " does not work again by itself, it has to be restarted: close Micro-Manager and"
                    + " start it again (power-cycle the device too if that is not enough), then"
                    + " reconnect QPSC. The tiles acquired so far are kept.";
        }
        return null;
    }

    private static int indexOfFrame(String s) {
        int best = -1;
        for (String marker : new String[] {" mmcorej.", " org.micromanager.", " java.base/", " jdk.internal."}) {
            int i = s.indexOf(marker);
            if (i > 0 && (best < 0 || i < best)) {
                best = i;
            }
        }
        return best;
    }
}
