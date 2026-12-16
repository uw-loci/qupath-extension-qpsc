package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * ThemeColors values are CSS expressions (ladder(...)), not colors: Color.web cannot parse them.
 * The progress window's "finishing" line did, and threw "Invalid color specification" at the end
 * of a run (2026-12-16).
 */
class ThemeColorsNotParsedTest {

    private static final Pattern PARSED =
            Pattern.compile("Color\\.web\\(\\s*(qupath\\.ext\\.qpsc\\.ui\\.)?ThemeColors\\.");

    @Test
    void noThemeColorIsParsedAsAColor() throws IOException {
        List<String> hits = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                List<String> lines = Files.readAllLines(p);
                for (int i = 0; i < lines.size(); i++) {
                    if (PARSED.matcher(lines.get(i)).find()) {
                        hits.add(p + ":" + (i + 1));
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), "Color.web on a ThemeColors CSS expression (use a Tone class): " + hits);
    }
}
