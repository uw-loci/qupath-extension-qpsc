package qupath.ext.qpsc.ui.style;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.Labeled;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TitledPane;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * Port of the GUI-redesign mock-up's Audit.java: the label rules of gui_scan_all.groovy (CUT,
 * SHORT, HSCROLL) plus OVERFLOW, VOVERFLOW, NARROW and SMALL, shown texts that cover each other
 * ({@link #overlaps}), and WCAG contrast of every rendered text, icon and control edge, sampled
 * from snapshot pixels. Floors: body text 4.5, large text, icons, disabled text and edges 3.0.
 *
 * <p>A test fixture (src/testFixtures): QPSC's render tests use it, and so can an extension built
 * on QPSC, with {@code testImplementation(testFixtures("io.github.uw-loci:qupath-extension-qpsc:<v>"))}.
 */
public final class StyleAudit {

    private StyleAudit() {}

    /** One measured contrast. */
    public record Finding(String kind, double ratio, double floor, String detail) {
        public boolean under() {
            return ratio + 1e-9 < floor;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%s %.2f (floor %.1f) %s", kind, ratio, floor, detail);
        }
    }

    public static boolean shown(Node n) {
        if (!n.isManaged()) {
            return false;
        }
        for (Node p = n; p != null; p = p.getParent()) {
            if (!p.isVisible()) {
                return false;
            }
        }
        return true;
    }

    public static boolean inChain(Node n, String cls) {
        for (Node p = n; p != null; p = p.getParent()) {
            if (p.getStyleClass().contains(cls)) {
                return true;
            }
        }
        return false;
    }

    public static Node ancestor(Node n, String cls) {
        for (Node p = n.getParent(); p != null; p = p.getParent()) {
            if (p.getStyleClass().contains(cls)) {
                return p;
            }
        }
        return null;
    }

    public static String take(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n);
    }

    /** The label rules. Returns the distinct offenders. */
    public static Set<String> scan(Region root, double w) {
        Set<String> b = new LinkedHashSet<>();
        for (Node n : root.lookupAll("*")) {
            if (!shown(n)) {
                continue;
            }
            if (n instanceof Labeled l
                    && l.getText() != null
                    && !l.getText().isEmpty()
                    && l.getWidth() > 0
                    && !(n instanceof TitledPane)) {
                String cls = n.getClass().getSimpleName();
                String full = l.getText();
                Node tn = l.lookup(".text");
                String s = tn instanceof Text t ? t.getText() : null;
                if (s != null && !s.equals(full) && s.endsWith("...")) {
                    b.add("CUT " + cls + ": '" + take(full, 58) + "' -> '" + take(s, 26) + "'");
                }
                if (l.isWrapText() && l.getHeight() + 1 < l.prefHeight(l.getWidth())) {
                    b.add("SHORT " + cls + ": '" + take(full, 58) + "' h=" + (int) l.getHeight() + " needs "
                            + (int) l.prefHeight(l.getWidth()));
                }
                Bounds sb = l.localToScene(l.getBoundsInLocal());
                Node card = ancestor(l, "q-card");
                double limit = w;
                if (card != null) {
                    limit = Math.min(
                            limit, card.localToScene(card.getBoundsInLocal()).getMaxX());
                }
                for (String box : new String[] {"q-band", "q-stripe-header", "q-card", "q-footer", "q-cue-bar"}) {
                    Node bx = ancestor(l, box);
                    if (bx != null
                            && sb.getMaxY()
                                    > bx.localToScene(bx.getBoundsInLocal()).getMaxY() + 0.5) {
                        b.add("VOVERFLOW " + cls + ": '" + take(full, 58) + "' runs below its ." + box);
                    }
                }
                if (sb.getMaxX() > limit + 0.5) {
                    b.add("OVERFLOW " + cls + ": '" + take(full, 58) + "' runs " + (int) Math.ceil(sb.getMaxX() - limit)
                            + " px past its container");
                }
            }
            if (n instanceof Text t
                    && !(n instanceof FontIcon)
                    && t.getText() != null
                    && !t.getText().isBlank()) {
                double size = t.getFont().getSize();
                if (size < 9.95 || (size < 10.95 && !inChain(t, "q-tiny"))) {
                    b.add("SMALL Text: '" + take(t.getText(), 40) + "' at " + size + " px");
                }
            }
        }
        for (Node n : root.lookupAll(".scroll-bar")) {
            if (n instanceof ScrollBar sb
                    && sb.getOrientation() == Orientation.HORIZONTAL
                    && sb.isVisible()
                    && sb.getParent() instanceof ScrollPane sp
                    && sp.isFitToWidth()) {
                b.add("HSCROLL on a fit-to-width pane");
            }
        }
        return b;
    }

    /**
     * Shown texts whose boxes cover each other, as "OVERLAP 'a' and 'b'". Wrapped values in a flow
     * of tiles overlapped in a real QuPath (the acquisition dialogs' Summary page), which the
     * label rules cannot see. A node and its own ancestors do not count.
     *
     * @param root the laid-out root
     */
    public static List<String> overlaps(Region root) {
        List<Labeled> texts = new ArrayList<>();
        for (Node n : root.lookupAll("*")) {
            if (n instanceof Labeled l
                    && l.getText() != null
                    && !l.getText().isBlank()
                    && l.getWidth() > 0
                    && shown(l)) {
                texts.add(l);
            }
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            for (int j = i + 1; j < texts.size(); j++) {
                Labeled a = texts.get(i);
                Labeled b = texts.get(j);
                if (isAncestor(a, b) || isAncestor(b, a)) {
                    continue;
                }
                Bounds ba = visible(a);
                Bounds bb = visible(b);
                if (ba == null || bb == null) {
                    continue;
                }
                double w = Math.min(ba.getMaxX(), bb.getMaxX()) - Math.max(ba.getMinX(), bb.getMinX());
                double h = Math.min(ba.getMaxY(), bb.getMaxY()) - Math.max(ba.getMinY(), bb.getMinY());
                if (w > 2 && h > 2) {
                    out.add("OVERLAP '" + take(a.getText(), 30) + "' and '" + take(b.getText(), 30) + "'");
                }
            }
        }
        return out;
    }

    /** The part of a node's box inside every scroll pane above it, in scene coordinates; null when none shows. */
    public static Bounds visible(Node n) {
        Bounds b = n.localToScene(n.getLayoutBounds());
        double x0 = b.getMinX(), y0 = b.getMinY(), x1 = b.getMaxX(), y1 = b.getMaxY();
        for (Node p = n.getParent(); p != null; p = p.getParent()) {
            if (p instanceof ScrollPane) {
                Bounds v = p.localToScene(p.getLayoutBounds());
                x0 = Math.max(x0, v.getMinX());
                y0 = Math.max(y0, v.getMinY());
                x1 = Math.min(x1, v.getMaxX());
                y1 = Math.min(y1, v.getMaxY());
            }
        }
        return x1 > x0 && y1 > y0 ? new javafx.geometry.BoundingBox(x0, y0, x1 - x0, y1 - y0) : null;
    }

    /** Whether {@code a} is {@code b} or one of its ancestors. */
    public static boolean isAncestor(Node a, Node b) {
        for (Node p = b; p != null; p = p.getParent()) {
            if (p == a) {
                return true;
            }
        }
        return false;
    }

    public static double lin(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    public static double lum(Color c) {
        return 0.2126 * lin(c.getRed()) + 0.7152 * lin(c.getGreen()) + 0.0722 * lin(c.getBlue());
    }

    public static double contrast(Color a, Color b) {
        double la = lum(a);
        double lb = lum(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    public static String hex(Color c) {
        return String.format(
                Locale.ROOT,
                "#%02X%02X%02X",
                (int) Math.round(c.getRed() * 255),
                (int) Math.round(c.getGreen() * 255),
                (int) Math.round(c.getBlue() * 255));
    }

    public static Color at(PixelReader pr, WritableImage img, double x, double y) {
        int xi = (int) Math.max(0, Math.min(img.getWidth() - 1, Math.floor(x)));
        int yi = (int) Math.max(0, Math.min(img.getHeight() - 1, Math.floor(y)));
        return pr.getColor(xi, yi);
    }

    /** Most frequent color inside a text's rectangle, in coarse bins, skipping the text's own color. */
    public static Color mode(PixelReader pr, WritableImage img, Bounds b, Color own) {
        Map<Integer, Integer> counts = new HashMap<>();
        Map<Integer, Integer> sample = new HashMap<>();
        int x0 = (int) Math.max(0, Math.floor(b.getMinX()));
        int x1 = (int) Math.min(img.getWidth() - 1, Math.ceil(b.getMaxX()));
        int y0 = (int) Math.max(0, Math.floor(b.getMinY()));
        int y1 = (int) Math.min(img.getHeight() - 1, Math.ceil(b.getMaxY()));
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int argb = pr.getArgb(x, y);
                int bin = argb & 0xF0F0F0;
                counts.merge(bin, 1, Integer::sum);
                sample.putIfAbsent(bin, argb);
            }
        }
        int best = 0;
        int bestN = -1;
        for (Map.Entry<Integer, Integer> e : counts.entrySet()) {
            int argb = sample.get(e.getKey());
            Color c = Color.rgb((argb >> 16) & 255, (argb >> 8) & 255, argb & 255);
            if (own != null && contrast(c, own) < 1.25 && counts.size() > 1) {
                continue;
            }
            if (e.getValue() > bestN) {
                bestN = e.getValue();
                best = argb;
            }
        }
        return Color.rgb((best >> 16) & 255, (best >> 8) & 255, best & 255);
    }

    /** Most frequent color on the 2 px frame just outside a rectangle: the ground behind a glyph. */
    public static Color ring(PixelReader pr, WritableImage img, Bounds b) {
        Map<Integer, Integer> counts = new HashMap<>();
        int x0 = (int) Math.floor(b.getMinX()) - 2;
        int x1 = (int) Math.ceil(b.getMaxX()) + 2;
        int y0 = (int) Math.floor(b.getMinY()) - 2;
        int y1 = (int) Math.ceil(b.getMaxY()) + 2;
        int best = 0;
        int bestN = -1;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                boolean frame = x < x0 + 2 || x > x1 - 2 || y < y0 + 2 || y > y1 - 2;
                if (!frame || x < 0 || y < 0 || x >= img.getWidth() || y >= img.getHeight()) {
                    continue;
                }
                int argb = pr.getArgb(x, y);
                int c = counts.merge(argb, 1, Integer::sum);
                if (c > bestN) {
                    bestN = c;
                    best = argb;
                }
            }
        }
        return Color.rgb((best >> 16) & 255, (best >> 8) & 255, best & 255);
    }

    public static boolean visibleInViewport(Node n, Bounds sb, WritableImage img) {
        if (sb.getMinX() < 0 || sb.getMinY() < 0 || sb.getMaxX() > img.getWidth() || sb.getMaxY() > img.getHeight()) {
            return false;
        }
        for (Node p = n.getParent(); p != null; p = p.getParent()) {
            if (p instanceof ScrollPane || p.getClip() != null) {
                Bounds pb = p.localToScene(p.getBoundsInLocal());
                if (sb.getMinY() < pb.getMinY()
                        || sb.getMaxY() > pb.getMaxY()
                        || sb.getMinX() < pb.getMinX()
                        || sb.getMaxX() > pb.getMaxX()) {
                    return false;
                }
            }
        }
        return true;
    }

    static final String[] EDGED = {
        "text-field",
        "combo-box-base",
        "button",
        "toggle-button",
        "q-card",
        "box",
        "radio",
        "thumb-area",
        "spinner",
        "list-view",
        "table-view"
    };

    /** Contrast of every shown text, icon and framed control. The root must be at scene (0, 0). */
    public static List<Finding> measure(Region root, WritableImage img) {
        List<Finding> out = new ArrayList<>();
        PixelReader pr = img.getPixelReader();
        for (Node n : root.lookupAll("*")) {
            if (!shown(n)) {
                continue;
            }
            if (n instanceof Text t
                    && t.getText() != null
                    && !t.getText().isBlank()
                    && t.getFill() instanceof Color fill) {
                Bounds sb = t.localToScene(t.getBoundsInLocal());
                if (sb.getWidth() < 1 || !visibleInViewport(t, sb, img)) {
                    continue;
                }
                boolean icon = n instanceof FontIcon;
                Color bg = icon
                        ? ring(pr, img, sb)
                        : mode(pr, img, sb, Color.color(fill.getRed(), fill.getGreen(), fill.getBlue()));
                double alpha = fill.getOpacity();
                boolean disabled = false;
                for (Node p = t; p != null; p = p.getParent()) {
                    alpha *= p.getOpacity();
                    disabled |= p.isDisabled();
                }
                Color fg = Color.color(
                        fill.getRed() * alpha + bg.getRed() * (1 - alpha),
                        fill.getGreen() * alpha + bg.getGreen() * (1 - alpha),
                        fill.getBlue() * alpha + bg.getBlue() * (1 - alpha));
                double size = t.getFont().getSize();
                boolean bold = t.getFont().getStyle().toLowerCase(Locale.ROOT).contains("bold");
                boolean large = (size >= 16 && bold) || size >= 24;
                String kind = icon ? "ICON" : disabled ? "DISABLED" : large ? "LARGE" : "TEXT";
                double floor = kind.equals("TEXT") ? 4.5 : 3.0;
                String what = icon
                        ? "icon " + ((FontIcon) n).getIconLiteral()
                        : "'" + take(t.getText(), 44) + "' " + (int) size + "px" + (bold ? " bold" : "");
                out.add(new Finding(kind, contrast(fg, bg), floor, what + " " + hex(fg) + " on " + hex(bg)));
            }
            if (n instanceof Region r && r.getWidth() > 6 && r.getHeight() > 6) {
                String cls = null;
                for (String e : EDGED) {
                    if (r.getStyleClass().contains(e)) {
                        cls = e;
                    }
                }
                if (cls == null) {
                    continue;
                }
                Bounds sb = r.localToScene(r.getBoundsInLocal());
                if (!visibleInViewport(r, sb, img) || sb.getMinY() < 4) {
                    continue;
                }
                double c = 0;
                Color edge = null;
                Color outside = null;
                Color inside = null;
                for (int i = 0; i < 12; i++) {
                    double x = sb.getMinX() + sb.getWidth() * (0.30 + 0.01 * i) + i;
                    Color e = at(pr, img, x, sb.getMinY() + 0.5);
                    Color o = at(pr, img, x, sb.getMinY() - 3);
                    Color in = at(pr, img, x, sb.getMinY() + 3.5);
                    double ci = Math.max(contrast(e, o), contrast(in, o));
                    if (ci > c || edge == null) {
                        c = ci;
                        edge = e;
                        outside = o;
                        inside = in;
                    }
                }
                String kind = cls.equals("q-card") ? "CARD_EDGE" : "EDGE";
                out.add(new Finding(
                        kind,
                        c,
                        3.0,
                        "." + cls + " edge " + hex(edge) + " fill " + hex(inside) + " outside " + hex(outside)));
            }
        }
        return out;
    }
}
