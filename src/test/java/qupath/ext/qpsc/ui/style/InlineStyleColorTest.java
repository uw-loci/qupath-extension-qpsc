package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * No inline {@code -fx-base} and no hex color in the style strings of main code outside
 * {@code ui/style}.
 *
 * <p>qpsc.css sets every button's fill from the {@code -q-*} tokens, so an inline {@code -fx-base}
 * no longer colors a button in a QPSC window: "Cancel" painted with {@code -fx-base: #c62828} and
 * {@code -fx-text-fill: white} came out white on white (1.00:1). A hex color does not follow the
 * light and dark themes either. Colors come from the kit: {@link Tone} for text, {@link Fill} for
 * filled buttons and bars, the {@code -q-*} token classes in qpsc.css for the rest.
 *
 * <p>A style string is any string literal that contains {@code -fx-}, plus every literal inside a
 * {@code setStyle(...)} call (a color chosen by a ternary has no {@code -fx-} of its own).
 * Comments are ignored. Files that still carry such colors on purpose, or in windows not converted
 * yet, are listed in {@code inline-style-baseline.txt} with their count and the reason; a file
 * may never go above its count, and a count that dropped must be lowered there.
 */
class InlineStyleColorTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final String KIT = "qupath/ext/qpsc/ui/style/";
    private static final Pattern COLOR = Pattern.compile("-fx-base\\b|#[0-9A-Fa-f]{3,8}\\b");
    private static final Pattern LITERAL = Pattern.compile("\"\"\"(?s:.*?)\"\"\"|\"(?:[^\"\\\\\\n]|\\\\.)*\"");
    private static final Pattern SET_STYLE = Pattern.compile("\\.setStyle\\s*\\(");

    static final String FIX = "Inline -fx-base and hex colors are gone from QPSC windows: a qpsc.css rule"
            + " sets every button's fill, so -fx-base is ignored (white text on a white button), and a hex"
            + " color ignores the light and dark themes. Use the kit: Tone.X.apply(label) for text,"
            + " Fill.X.apply(button) for a filled button (q-tone-*, q-fill-*, q-danger in qpsc.css), or a"
            + " -q-* token in a class. If a color must stay, list the file with its count and the reason"
            + " in src/test/resources/qupath/ext/qpsc/ui/style/inline-style-baseline.txt.";

    @Test
    void noInlineColorsOutsideTheKit() throws IOException {
        Map<String, Integer> found = scan(MAIN);
        Map<String, Integer> allowed = baseline();
        List<String> over = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        for (var e : found.entrySet()) {
            int max = allowed.getOrDefault(e.getKey(), 0);
            if (e.getValue() > max) {
                over.add(e.getKey() + ": " + e.getValue() + " inline color(s), baseline allows " + max + "\n    "
                        + String.join("\n    ", hits(MAIN.resolve(e.getKey()))));
            }
        }
        for (var e : allowed.entrySet()) {
            int now = found.getOrDefault(e.getKey(), 0);
            if (now < e.getValue()) {
                stale.add(e.getKey() + ": baseline " + e.getValue() + ", now " + now + " (lower it in the baseline)");
            }
        }
        assertEquals(List.of(), over, FIX);
        assertEquals(List.of(), stale, "inline-style-baseline.txt allows more than is left; lower the counts");
    }

    /** The scanner itself: a red button by -fx-base, a ternary hex in setStyle, comments ignored. */
    @Test
    void scannerFindsWhatItShould() {
        String src = "class A {\n"
                + "  // b.setStyle(\"-fx-base: #c62828;\");\n"
                + "  /* \"-fx-background-color: #fff;\" */\n"
                + "  void f() {\n"
                + "    b.setStyle(\"-fx-base: #c62828; -fx-text-fill: white;\");\n"
                + "    l.setStyle(\"-fx-text-fill: \" + (on ? \"#0a7d28\" : \"#999999\") + \";\");\n"
                + "    String s = \"-fx-border-color: derive(-fx-base, -20%);\";\n"
                + "    String ok = \"-fx-text-fill: -q-text;\";\n"
                + "    Color c = Color.web(\"#123456\");\n"
                + "  }\n"
                + "}\n";
        List<String> h = hitsIn(src);
        assertEquals(4, h.size(), String.join("\n", h));
        assertTrue(h.get(0).startsWith("5:"), h.get(0));
    }

    static Map<String, Integer> scan(Path root) throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.startsWith(KIT)) {
                    continue;
                }
                int n = hits(p).size();
                if (n > 0) {
                    out.put(rel, n);
                }
            }
        }
        return out;
    }

    static List<String> hits(Path file) {
        try {
            return hitsIn(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** "line: literal" for every style literal holding a color, in source order. */
    static List<String> hitsIn(String source) {
        String code = stripComments(source);
        // Ranges of setStyle(...) arguments.
        List<int[]> calls = new ArrayList<>();
        Matcher sm = SET_STYLE.matcher(code);
        while (sm.find()) {
            int end = closingParen(code, sm.end());
            calls.add(new int[] {sm.end(), end});
        }
        List<String> out = new ArrayList<>();
        Matcher lm = LITERAL.matcher(code);
        while (lm.find()) {
            String lit = lm.group();
            boolean inCall = false;
            for (int[] c : calls) {
                if (lm.start() >= c[0] && lm.start() < c[1]) {
                    inCall = true;
                    break;
                }
            }
            if ((inCall || lit.contains("-fx-")) && COLOR.matcher(lit).find()) {
                int line = 1
                        + (int) code.substring(0, lm.start())
                                .chars()
                                .filter(ch -> ch == '\n')
                                .count();
                out.add(line + ": " + lit);
            }
        }
        return out;
    }

    /** Index just past the parenthesis that closes the one opened before {@code from}. */
    private static int closingParen(String code, int from) {
        int depth = 1;
        int i = from;
        while (i < code.length() && depth > 0) {
            char c = code.charAt(i);
            if (c == '"') {
                Matcher m = LITERAL.matcher(code);
                if (m.find(i) && m.start() == i) {
                    i = m.end();
                    continue;
                }
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
            i++;
        }
        return i;
    }

    /** The source with comments blanked out (newlines kept, so line numbers stay right). */
    static String stripComments(String s) {
        StringBuilder b = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '"') {
                Matcher m = LITERAL.matcher(s);
                if (m.find(i) && m.start() == i) {
                    b.append(m.group());
                    i = m.end();
                    continue;
                }
                b.append(c);
                i++;
            } else if (c == '\'' && i + 2 < s.length()) {
                // A char literal: '"' must not start a string.
                int end = s.charAt(i + 1) == '\\' ? s.indexOf('\'', i + 3) : i + 2;
                end = end < 0 ? i + 2 : end;
                b.append(s, i, Math.min(end + 1, s.length()));
                i = end + 1;
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') {
                    b.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                end = end < 0 ? s.length() : end + 2;
                for (int k = i; k < end; k++) {
                    b.append(s.charAt(k) == '\n' ? '\n' : ' ');
                }
                i = end;
            } else {
                b.append(c);
                i++;
            }
        }
        return b.toString();
    }

    /** path -> allowed count, from the baseline (lines "path<TAB>count<TAB>reason"; # comments). */
    static Map<String, Integer> baseline() throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        try (InputStream in = InlineStyleColorTest.class.getResourceAsStream("inline-style-baseline.txt")) {
            if (in == null) {
                return out;
            }
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("#")) {
                    continue;
                }
                String[] parts = t.split("\t");
                if (parts.length < 3 || parts[2].isBlank()) {
                    throw new IllegalStateException("Baseline line needs path, count and a reason: " + line);
                }
                out.put(parts[0].strip(), Integer.parseInt(parts[1].strip()));
            }
        }
        return out;
    }
}
