package qupath.ext.qpsc.ui;

import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.Shape;
import javafx.scene.shape.StrokeLineCap;

/**
 * Drawn icons for the acquisition wizard's two acquire tiles, so each tile shows what it
 * acquires: a stage rectangle cut into tiles, or tissue with an annotation drawn on it. Both are
 * about 48 x 36 px. Their lines are drawn in the accent color through the {@code q-wbg-icon-*}
 * classes of qpsc.css, so they follow the theme and the tile's disabled state; the tissue itself
 * keeps its stain colors.
 */
public final class AcquireIcons {

    private AcquireIcons() {}

    /** A dashed rectangle with corner handles, divided into tiles: Bounded Acquisition. */
    public static Node boundingBox() {
        double w = 46;
        double h = 34;
        Group g = new Group();
        for (int i = 1; i < 3; i++) {
            g.getChildren().add(line(w * i / 3, 0, w * i / 3, h));
        }
        g.getChildren().add(line(0, h / 2, w, h / 2));

        Rectangle box = new Rectangle(0, 0, w, h);
        box.setFill(Color.TRANSPARENT);
        box.setStrokeWidth(2);
        box.getStrokeDashArray().setAll(6.0, 4.0);
        styled(box, "q-wbg-icon-line");
        g.getChildren().add(box);

        double s = 6;
        for (double[] c : new double[][] {{0, 0}, {w, 0}, {0, h}, {w, h}}) {
            Rectangle handle = new Rectangle(c[0] - s / 2, c[1] - s / 2, s, s);
            styled(handle, "q-wbg-icon-fill");
            g.getChildren().add(handle);
        }
        return g;
    }

    /** A pink, nucleated tissue fragment with a dashed annotation around part of it: Existing Image. */
    public static Node tissue() {
        Group g = new Group();
        Group art = new Group();
        art.getStyleClass().add("q-wbg-icon-art");
        SVGPath tissue = new SVGPath();
        tissue.setContent(
                "M6 18 C2 9 12 2 22 4 C30 0 42 4 44 13 C48 21 42 31 32 31 C24 36 12 34 8 27 C4 25 3 21 6 18 Z");
        tissue.setFill(Color.web("#f2a7c9"));
        tissue.setStroke(Color.web("#c76a9a"));
        tissue.setStrokeWidth(1);
        art.getChildren().add(tissue);

        Color nucleus = Color.web("#5b2d86");
        double[][] nuclei = {
            {14, 12}, {21, 9}, {29, 10}, {37, 13}, {12, 21}, {19, 17}, {26, 19}, {34, 20}, {40, 22}, {16, 27}, {24, 26},
            {31, 27}
        };
        for (double[] n : nuclei) {
            art.getChildren().add(new Circle(n[0], n[1], 1.6, nucleus));
        }
        g.getChildren().add(art);

        // The annotation: a halo in the tile's own color under the dashed accent line, so the
        // line reads against the pink tissue in both themes.
        Rectangle halo = annotationRect(4);
        styled(halo, "q-wbg-icon-halo");
        Rectangle annotation = annotationRect(2);
        annotation.getStrokeDashArray().setAll(4.0, 3.0);
        styled(annotation, "q-wbg-icon-line");
        g.getChildren().addAll(halo, annotation);
        return g;
    }

    private static Rectangle annotationRect(double strokeWidth) {
        Rectangle r = new Rectangle(17, 7, 20, 18);
        r.setFill(Color.TRANSPARENT);
        r.setStrokeWidth(strokeWidth);
        r.setArcWidth(6);
        r.setArcHeight(6);
        return r;
    }

    private static Line line(double x1, double y1, double x2, double y2) {
        Line l = new Line(x1, y1, x2, y2);
        l.setStrokeWidth(1);
        l.setStrokeLineCap(StrokeLineCap.BUTT);
        return styled(l, "q-wbg-icon-faint");
    }

    private static <T extends Shape> T styled(T shape, String styleClass) {
        shape.getStyleClass().add(styleClass);
        return shape;
    }
}
