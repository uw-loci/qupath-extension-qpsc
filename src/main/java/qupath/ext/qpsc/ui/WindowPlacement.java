package qupath.ext.qpsc.ui;

import java.util.ArrayList;
import java.util.List;
import javafx.geometry.Rectangle2D;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

/** Where to put an always-on-top window so that it does not cover the other ones. */
public final class WindowPlacement {

    private static final double MARGIN = 24;

    private WindowPlacement() {}

    /**
     * The top-left corner for a window of {@code width} x {@code height} on {@code screen} that
     * overlaps none of {@code occupied}; when every candidate overlaps something, the one that
     * overlaps least. Candidates are the screen center, the centers of its four quarters, its
     * four corners, then positions beside each occupied rectangle, in that order.
     */
    public static double[] freeSpot(double width, double height, Rectangle2D screen, List<Rectangle2D> occupied) {
        // Corner candidates keep a margin; every candidate is kept on the screen.
        double edgeMaxX = Math.max(screen.getMinX(), screen.getMaxX() - width);
        double edgeMaxY = Math.max(screen.getMinY(), screen.getMaxY() - height);
        double maxX = Math.max(screen.getMinX(), edgeMaxX - MARGIN);
        double maxY = Math.max(screen.getMinY(), edgeMaxY - MARGIN);
        double minX = Math.min(maxX, screen.getMinX() + MARGIN);
        double minY = Math.min(maxY, screen.getMinY() + MARGIN);
        double cx = screen.getMinX() + (screen.getWidth() - width) / 2;
        double cy = screen.getMinY() + (screen.getHeight() - height) / 2;
        double qx1 = screen.getMinX() + screen.getWidth() / 4 - width / 2;
        double qx2 = screen.getMinX() + 3 * screen.getWidth() / 4 - width / 2;
        double qy1 = screen.getMinY() + screen.getHeight() / 4 - height / 2;
        double qy2 = screen.getMinY() + 3 * screen.getHeight() / 4 - height / 2;
        List<double[]> candidates = new ArrayList<>(List.of(
                new double[] {cx, cy},
                new double[] {qx1, qy1},
                new double[] {qx2, qy1},
                new double[] {qx1, qy2},
                new double[] {qx2, qy2},
                new double[] {minX, minY},
                new double[] {maxX, minY},
                new double[] {minX, maxY},
                new double[] {maxX, maxY}));
        // Beside each occupied window: right, left, below, above, at both ends of that side.
        for (Rectangle2D o : occupied) {
            for (double y : new double[] {o.getMinY(), o.getMaxY() - height, minY, maxY}) {
                candidates.add(new double[] {o.getMaxX() + 1, y});
                candidates.add(new double[] {o.getMinX() - width - 1, y});
            }
            for (double x : new double[] {o.getMinX(), o.getMaxX() - width, minX, maxX}) {
                candidates.add(new double[] {x, o.getMaxY() + 1});
                candidates.add(new double[] {x, o.getMinY() - height - 1});
            }
        }
        double[] best = null;
        double bestOverlap = Double.MAX_VALUE;
        for (double[] c : candidates) {
            double x = Math.max(screen.getMinX(), Math.min(edgeMaxX, c[0]));
            double y = Math.max(screen.getMinY(), Math.min(edgeMaxY, c[1]));
            double overlap = 0;
            for (Rectangle2D o : occupied) {
                double w = Math.min(x + width, o.getMaxX()) - Math.max(x, o.getMinX());
                double h = Math.min(y + height, o.getMaxY()) - Math.max(y, o.getMinY());
                if (w > 0 && h > 0) {
                    overlap += w * h;
                }
            }
            if (overlap == 0) {
                return new double[] {x, y};
            }
            if (overlap < bestOverlap) {
                bestOverlap = overlap;
                best = new double[] {x, y};
            }
        }
        return best;
    }

    /** Moves {@code stage} (already sized) clear of every other showing always-on-top window. FX thread. */
    public static void placeClearOfAlwaysOnTop(Stage stage) {
        List<Rectangle2D> occupied = new ArrayList<>();
        for (Window w : Window.getWindows()) {
            if (w != stage && w instanceof Stage s && s.isShowing() && s.isAlwaysOnTop()) {
                occupied.add(new Rectangle2D(s.getX(), s.getY(), s.getWidth(), s.getHeight()));
            }
        }
        Rectangle2D screen = Screen.getPrimary().getVisualBounds();
        double[] at = freeSpot(stage.getWidth(), stage.getHeight(), screen, occupied);
        stage.setX(at[0]);
        stage.setY(at[1]);
    }
}
