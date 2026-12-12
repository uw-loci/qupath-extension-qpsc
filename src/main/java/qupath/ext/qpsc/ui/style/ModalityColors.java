package qupath.ext.qpsc.ui.style;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The modality color rule: a stored OKLCH hue and tone per modality, with lightness and chroma
 * derived per theme so the color keeps 3:1 against the window and the card of that theme, and a
 * "Suggest" that picks the hue and tone farthest from every color already in use.
 *
 * <p>Port of {@code modality_colors.py} (rule 2) from the 2026-12-12 GUI redesign mock-ups; that
 * script stays the oracle and {@code tools/modality_colors_oracle.py} regenerates the test
 * fixture from it. Color science: OKLab (Ottosson 2020), color-vision deficiency simulation by
 * the Machado, Oliveira and Fernandes 2009 matrices at full severity, WCAG 2.1 contrast.
 *
 * <p>Pure math, no JavaFX: every color is an upper-case {@code #RRGGBB} string.
 */
public final class ModalityColors {

    private ModalityColors() {}

    /** The two QuPath themes the colors are derived for. */
    public enum Theme {
        LIGHT("#F4F4F4", "#FFFFFF"),
        DARK("#2A2D2F", "#3A3E40");

        /** Window background: Modena's light scene background, QuPath's dark window background. */
        public final String window;
        /** Card / header surface of qpsc.css on this theme. */
        public final String card;

        Theme(String window, String card) {
            this.window = window;
            this.card = card;
        }
    }

    /** Vision types, in the order the separation is reported. */
    public enum Vision {
        NORMAL,
        PROTAN,
        DEUTAN,
        TRITAN
    }

    /** Separation floor with normal vision, OKLab x100. */
    public static final double FLOOR_NORMAL = 15.0;
    /** Separation floor under each color-vision deficiency, OKLab x100. */
    public static final double FLOOR_CVD = 8.0;

    /** Tone 0: the base tone (lines, stripes). */
    public static final int TONE_BASE = 0;
    /** Tone 1: the deep (light theme) / pale (dark theme) tone. */
    public static final int TONE_DEEP = 1;

    private static final double TARGET_TONE0 = 3.4;
    private static final double TARGET_TONE1 = 7.0;
    private static final double TARGET_BAND = 5.2;
    private static final double MAX_CHROMA = 0.16;

    /** "No modality": near the text color of each theme. Always counted as taken. */
    public static final Map<Theme, String> NEUTRAL = themed("#2F3339", "#F5F9FF");

    /** The primary accent of qpsc.css ({@code -q-accent}). Counted as taken by Suggest. */
    public static final Map<Theme, String> ACCENT = themed("#2D5AA0", "#7FB0F5");

    /** Text colors a band or chip can carry; the one with more contrast on the fill wins. */
    public static final String TEXT_LIGHT = "#FFFFFF";

    public static final String TEXT_DARK = "#14171A";

    // Machado et al. 2009, severity 1.0, applied in linear RGB.
    private static final double[][][] CVD = {
        {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}},
        {{0.152286, 1.052583, -0.204868}, {0.114503, 0.786281, 0.099216}, {-0.003882, -0.048116, 1.051998}},
        {{0.367322, 0.860646, -0.227968}, {0.280085, 0.672501, 0.047413}, {-0.011820, 0.042940, 0.968881}},
        {{1.255528, -0.076749, -0.178779}, {-0.078411, 0.930809, 0.147602}, {0.004733, 0.691367, 0.303900}},
    };

    private static final Map<String, String> CACHE = new HashMap<>();

    /** A stored modality color: OKLCH hue in degrees and tone (0 base, 1 deep). */
    public record Stored(double hue, int tone) {}

    /** A Suggest result and its worst normalized separation (1.0 = exactly at the floor). */
    public record Suggestion(Stored stored, double score) {}

    /** The closest pair for one theme and vision type. */
    public record ClosestPair(Theme theme, Vision vision, double separation, String first, String second) {
        /** True when this pair sits under the floor for its vision type. */
        public boolean underFloor() {
            return separation < (vision == Vision.NORMAL ? FLOOR_NORMAL : FLOOR_CVD);
        }
    }

    private static Map<Theme, String> themed(String light, String dark) {
        Map<Theme, String> m = new EnumMap<>(Theme.class);
        m.put(Theme.LIGHT, light);
        m.put(Theme.DARK, dark);
        return java.util.Collections.unmodifiableMap(m);
    }

    // ------------------------------------------------------------------ color math

    private static double lin(double c8) {
        double c = c8 / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** Linear-light RGB of a {@code #RRGGBB} string. */
    static double[] hexToLinear(String hex) {
        String h = hex.startsWith("#") ? hex.substring(1) : hex;
        return new double[] {
            lin(Integer.parseInt(h.substring(0, 2), 16)),
            lin(Integer.parseInt(h.substring(2, 4), 16)),
            lin(Integer.parseInt(h.substring(4, 6), 16))
        };
    }

    /** OKLab of linear-light RGB. */
    static double[] oklab(double r, double g, double b) {
        double l = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b;
        double m = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b;
        double s = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b;
        l = Math.pow(Math.max(l, 0), 1.0 / 3);
        m = Math.pow(Math.max(m, 0), 1.0 / 3);
        s = Math.pow(Math.max(s, 0), 1.0 / 3);
        return new double[] {
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        };
    }

    /** Linear-light RGB of an OKLCH color; may fall outside [0, 1] (out of gamut). */
    static double[] oklchToLinear(double lightness, double chroma, double hueDeg) {
        double a = chroma * Math.cos(Math.toRadians(hueDeg));
        double b = chroma * Math.sin(Math.toRadians(hueDeg));
        double l = lightness + 0.3963377774 * a + 0.2158037573 * b;
        double m = lightness - 0.1055613458 * a - 0.0638541728 * b;
        double s = lightness - 0.0894841775 * a - 1.2914855480 * b;
        l = l * l * l;
        m = m * m * m;
        s = s * s * s;
        return new double[] {
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
        };
    }

    private static boolean inGamut(double[] rgb) {
        for (double c : rgb) {
            if (c < -1e-4 || c > 1 + 1e-4) {
                return false;
            }
        }
        return true;
    }

    /** {@code #RRGGBB} of linear-light RGB, clamped; rounds half to even like the Python oracle. */
    static String toHex(double[] rgb) {
        StringBuilder sb = new StringBuilder("#");
        for (double c0 : rgb) {
            double c = Math.min(1.0, Math.max(0.0, c0));
            c = c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055;
            sb.append(String.format(Locale.ROOT, "%02X", (int) Math.rint(255 * c)));
        }
        return sb.toString();
    }

    private static double maxChroma(double lightness, double hue) {
        double lo = 0.0;
        double hi = MAX_CHROMA;
        if (inGamut(oklchToLinear(lightness, hi, hue))) {
            return hi;
        }
        for (int i = 0; i < 20; i++) {
            double mid = (lo + hi) / 2;
            if (inGamut(oklchToLinear(lightness, mid, hue))) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** WCAG 2.1 relative luminance of a {@code #RRGGBB} string. */
    public static double luminance(String hex) {
        double[] v = hexToLinear(hex);
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
    }

    /** WCAG 2.1 contrast ratio between two {@code #RRGGBB} colors. */
    public static double contrast(String a, String b) {
        double la = luminance(a);
        double lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** Contrast against the harder of the two surfaces a color can touch on a theme: window and card. */
    public static double surfaceContrast(String hex, Theme theme) {
        return Math.min(contrast(hex, theme.window), contrast(hex, theme.card));
    }

    /** Text color for a filled band or chip: white or near-black, whichever contrasts more. */
    public static String textOn(String fill) {
        return contrast(TEXT_LIGHT, fill) >= contrast(TEXT_DARK, fill) ? TEXT_LIGHT : TEXT_DARK;
    }

    // ------------------------------------------------------------------ the rule

    /**
     * Line color (stripe, outline, chip edge) for a stored hue and tone on a theme: the lightness
     * whose surface contrast is nearest the tone's target, on the far side of the background.
     */
    public static String line(double hue, int tone, Theme theme) {
        return derive(hue, tone == TONE_DEEP ? TARGET_TONE1 : TARGET_TONE0, "t" + tone, theme);
    }

    /** Fill for a band or filled chip, which carries text: the deep tone, or the "band" target for tone 0. */
    public static String band(double hue, int tone, Theme theme) {
        return tone == TONE_DEEP ? line(hue, tone, theme) : derive(hue, TARGET_BAND, "band", theme);
    }

    private static String derive(double hue, double target, String kind, Theme theme) {
        String key = String.format(Locale.ROOT, "%.3f/%s/%s", hue, kind, theme);
        synchronized (CACHE) {
            String hit = CACHE.get(key);
            if (hit != null) {
                return hit;
            }
        }
        double bestErr = Double.NaN;
        String best = null;
        for (int i = 15; i < 96; i++) {
            double lightness = i / 100.0;
            String hx = toHex(oklchToLinear(lightness, maxChroma(lightness, hue), hue));
            double c = surfaceContrast(hx, theme);
            if (c < 3.0) {
                continue;
            }
            boolean darker = lightness < 0.6;
            if ((theme == Theme.LIGHT) != darker) {
                continue;
            }
            double err = Math.abs(c - target);
            if (best == null || err < bestErr) {
                bestErr = err;
                best = hx;
            }
        }
        synchronized (CACHE) {
            CACHE.put(key, best);
        }
        return best;
    }

    /** The line color of a stored entry on both themes. */
    public static Map<Theme, String> colorsOf(Stored s) {
        Map<Theme, String> m = new EnumMap<>(Theme.class);
        for (Theme t : Theme.values()) {
            m.put(t, line(s.hue(), s.tone(), t));
        }
        return m;
    }

    private static double[] simulate(String hex, Vision vision) {
        double[] v = hexToLinear(hex);
        double[][] mm = CVD[vision.ordinal()];
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            double sum = 0;
            for (int j = 0; j < 3; j++) {
                sum += mm[i][j] * v[j];
            }
            out[i] = Math.min(1, Math.max(0, sum));
        }
        return oklab(out[0], out[1], out[2]);
    }

    /** OKLab x100 distance between two colors for each vision type. */
    public static Map<Vision, Double> separation(String a, String b) {
        Map<Vision, Double> m = new EnumMap<>(Vision.class);
        for (Vision v : Vision.values()) {
            double[] p = simulate(a, v);
            double[] q = simulate(b, v);
            double d = Math.sqrt(
                    (p[0] - q[0]) * (p[0] - q[0]) + (p[1] - q[1]) * (p[1] - q[1]) + (p[2] - q[2]) * (p[2] - q[2]));
            m.put(v, 100 * d);
        }
        return m;
    }

    private static double normScore(String a, String b) {
        Map<Vision, Double> d = separation(a, b);
        double s = d.get(Vision.NORMAL) / FLOOR_NORMAL;
        for (Vision v : new Vision[] {Vision.PROTAN, Vision.DEUTAN, Vision.TRITAN}) {
            s = Math.min(s, d.get(v) / FLOOR_CVD);
        }
        return s;
    }

    /** Worst normalized separation of two themed colors over both themes (1.0 = at the floor). */
    public static double pairScore(Map<Theme, String> a, Map<Theme, String> b) {
        double s = Double.POSITIVE_INFINITY;
        for (Theme t : Theme.values()) {
            s = Math.min(s, normScore(a.get(t), b.get(t)));
        }
        return s;
    }

    /**
     * The next hue and tone: the candidate whose worst separation from every color in use is
     * largest. The neutral gray is always in use; {@code taken} adds others (the accent).
     *
     * @param existing stored entries already assigned
     * @param taken    further occupied colors, per theme
     * @return the best candidate over hues 0, 2, ... 358 and tones 0 and 1
     */
    public static Suggestion suggest(List<Stored> existing, List<Map<Theme, String>> taken) {
        List<Map<Theme, String>> occupied = new ArrayList<>();
        occupied.add(NEUTRAL);
        occupied.addAll(taken);
        for (Stored s : existing) {
            occupied.add(colorsOf(s));
        }
        double bestScore = Double.NaN;
        Stored best = null;
        for (int tone = 0; tone <= 1; tone++) {
            for (int hue = 0; hue < 360; hue += 2) {
                Map<Theme, String> cand = colorsOf(new Stored(hue, tone));
                double score = Double.POSITIVE_INFINITY;
                for (Map<Theme, String> o : occupied) {
                    score = Math.min(score, pairScore(cand, o));
                }
                if (best == null || score > bestScore + 1e-9) {
                    bestScore = score;
                    best = new Stored(hue, tone);
                }
            }
        }
        return new Suggestion(best, bestScore);
    }

    /** Suggest with the production set of taken colors: the neutral gray and the accent. */
    public static Suggestion suggest(List<Stored> existing) {
        return suggest(existing, List.of(ACCENT));
    }

    /**
     * The closest pair per theme and vision type among named entries, the neutral gray and the
     * accent included.
     *
     * @param named entries by display name, in order
     * @return one closest pair per (theme, vision), in theme then vision order
     */
    public static List<ClosestPair> closestPairs(Map<String, Stored> named) {
        Map<String, Map<Theme, String>> members = new LinkedHashMap<>();
        members.put("No modality", NEUTRAL);
        members.put("Accent", ACCENT);
        named.forEach((k, v) -> members.put(k, colorsOf(v)));
        List<String> names = new ArrayList<>(members.keySet());
        List<ClosestPair> out = new ArrayList<>();
        for (Theme t : Theme.values()) {
            for (Vision v : Vision.values()) {
                ClosestPair worst = null;
                for (int i = 0; i < names.size(); i++) {
                    for (int j = i + 1; j < names.size(); j++) {
                        if (i == 0 && j == 1) {
                            continue; // the neutral and the accent are fixed; their distance is not ours to fix
                        }
                        double d = separation(
                                        members.get(names.get(i)).get(t),
                                        members.get(names.get(j)).get(t))
                                .get(v);
                        if (worst == null || d < worst.separation()) {
                            worst = new ClosestPair(t, v, d, names.get(i), names.get(j));
                        }
                    }
                }
                if (worst != null) {
                    out.add(worst);
                }
            }
        }
        return out;
    }

    /** OKLCH hue in degrees of a {@code #RRGGBB} color, in [0, 360). */
    public static double hueOf(String hex) {
        double[] v = hexToLinear(hex);
        double[] lab = oklab(v[0], v[1], v[2]);
        double h = Math.toDegrees(Math.atan2(lab[2], lab[1]));
        return h < 0 ? h + 360 : h;
    }

    /**
     * The tone whose derived color on {@code theme} is nearest (OKLab, normal vision) to a color
     * a user picked, so a pick of a deep color keeps the deep tone.
     */
    public static int nearestTone(String picked, double hue, Theme theme) {
        double d0 = separation(picked, line(hue, TONE_BASE, theme)).get(Vision.NORMAL);
        double d1 = separation(picked, line(hue, TONE_DEEP, theme)).get(Vision.NORMAL);
        return d1 < d0 ? TONE_DEEP : TONE_BASE;
    }
}
