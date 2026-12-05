package qupath.ext.qpsc.controller.workflow;

/**
 * An acquisition failure the operator has already been shown (dialog and notification by
 * {@code AcquisitionManager}), so the workflow above it logs it and does not report it again.
 */
public final class ReportedAcquisitionFailure extends RuntimeException {

    public ReportedAcquisitionFailure(String message, Throwable cause) {
        super(message, cause);
    }

    /** True when {@code t} or one of its causes is a {@link ReportedAcquisitionFailure}. */
    public static boolean isIn(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof ReportedAcquisitionFailure) {
                return true;
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return false;
    }
}
