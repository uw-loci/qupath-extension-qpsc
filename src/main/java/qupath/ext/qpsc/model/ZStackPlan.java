package qupath.ext.qpsc.model;

import java.util.Locale;

/**
 * Where a Z-stack's planes are.
 *
 * @param centerUm stage Z of the middle of the stack, or null when the stack is centered on
 *     wherever the stage (or the autofocus) is when a tile's images start
 * @param rangeUm distance from the lowest to the highest plane, in micrometers
 * @param stepUm distance between planes, in micrometers
 */
public record ZStackPlan(Double centerUm, double rangeUm, double stepUm) {

    /** A stack reaching {@code distanceEachWayUm} below and above {@code centerUm} (which may be null). */
    public static ZStackPlan around(Double centerUm, double distanceEachWayUm, double stepUm) {
        return new ZStackPlan(centerUm, 2.0 * Math.abs(distanceEachWayUm), stepUm);
    }

    /** A stack between two stage Z values, given in either order. */
    public static ZStackPlan between(double oneEndUm, double otherEndUm, double stepUm) {
        return new ZStackPlan((oneEndUm + otherEndUm) / 2.0, Math.abs(oneEndUm - otherEndUm), stepUm);
    }

    /** Number of planes: one at each end and one every step between. */
    public int planes() {
        if (!(stepUm > 0) || !(rangeUm > 0)) {
            return 1;
        }
        return (int) Math.ceil(rangeUm / stepUm - 1e-9) + 1;
    }

    /** Stage Z of the first plane acquired, or null when the center is not fixed. */
    public Double startUm() {
        return centerUm == null ? null : centerUm - rangeUm / 2.0;
    }

    /** Stage Z of the last plane acquired, or null when the center is not fixed. */
    public Double endUm() {
        return centerUm == null ? null : centerUm + rangeUm / 2.0;
    }

    /**
     * One line for the dialog: how many planes, and from which Z to which.
     *
     * @param autofocusOff whether autofocus is off for the run; with autofocus on the stack
     *     follows the focus found at each tile, so no fixed Z values can be named
     */
    public String describe(boolean autofocusOff) {
        String size = String.format(Locale.ROOT, "%d planes over +/-%.2f um", planes(), rangeUm / 2.0);
        if (!autofocusOff) {
            return size + " around the focus found at each tile (autofocus is on)";
        }
        if (centerUm == null) {
            return size + " around the Z the stage is at when the run starts";
        }
        return String.format(
                Locale.ROOT,
                "%d planes from Z = %.2f to %.2f um (center %.2f), starting at %.2f",
                planes(),
                startUm(),
                endUm(),
                centerUm,
                startUm());
    }
}
