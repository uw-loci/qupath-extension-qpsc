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

    private static final java.util.regex.Pattern OUT_OF_RANGE =
            java.util.regex.Pattern.compile("Position out of range: Position\\(x=([^,]+), y=([^,]+), z=([^)]+)\\)");

    /**
     * What the operator should do about a server error, when it is one QPSC recognizes, or null.
     * A Micro-Manager device error ({@code Error in device "Flash4": ...}) leaves the device
     * unusable until Micro-Manager is restarted. A move refused as out of range means the stage
     * limits and the stage's zero no longer agree.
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
        java.util.regex.Matcher range = OUT_OF_RANGE.matcher(text);
        if (range.find()) {
            StringBuilder where = new StringBuilder();
            String[] axes = {"X", "Y", "Z"};
            for (int i = 0; i < 3; i++) {
                String value = range.group(i + 1);
                if (!"None".equals(value)) {
                    where.append(where.length() > 0 ? ", " : "")
                            .append(axes[i])
                            .append(" = ")
                            .append(value);
                }
            }
            return "The stage is working. The server refused a move to " + where + " um because that is"
                    + " outside the stage limits in this microscope's configuration (stage.limits)."
                    + " If the sample is in focus near there, the stage's zero has moved since the limits"
                    + " were set, usually because the stage controller was switched off or re-zeroed."
                    + " Set the limits again for the current zero (Stage Map > Stage Limits... for X and Y;"
                    + " stage.limits.z_um in the configuration file for Z), or put the zero back."
                    + " Saved alignments and insert calibrations use the old zero too.";
        }
        return null;
    }

    private static final String FAILED_PREFIX = "Acquisition failed: ";

    /**
     * A server error as an operator should read it: one line, then what to do about it when QPSC
     * recognizes the error. A leading "Acquisition failed: " is kept.
     *
     * @param text the error text as received, may be null
     */
    public static String readable(String text) {
        if (text == null || text.isBlank()) {
            return "Unknown server error";
        }
        String body = text.strip();
        String prefix = "";
        if (body.startsWith(FAILED_PREFIX)) {
            prefix = FAILED_PREFIX;
            body = body.substring(FAILED_PREFIX.length());
        }
        String advice = advice(text);
        return prefix + summary(body) + (advice != null ? "\n\n" + advice : "");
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
