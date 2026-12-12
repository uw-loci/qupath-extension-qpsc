package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * qpsc.css changes colors, edges and radii of the controls in every QPSC window, never their
 * metrics: those windows were laid out for Modena's sizes, and a roomier padding cut every label
 * in the Live Viewer's toolbar (2026-12-12). Metrics belong in rules scoped to a kit container
 * ({@code .q-...}), which only converted windows use.
 */
class QpscCssMetricsTest {

    /** Properties that change a control's size. */
    private static final Pattern METRIC = Pattern.compile(
            "-fx-(padding|font-size|size|label-padding|pref-width|pref-height|min-width|min-height)\\s*:");

    /** Selectors allowed to set metrics without a kit class: popups and dialog chrome, scroll bars. */
    private static final List<String> ALLOWED = List.of(
            "context-menu", "tooltip", "dialog-pane", "progress-bar", "scroll-bar", "scroll-pane", "toggle-switch");

    @Test
    void globalControlRulesSetNoMetrics() throws Exception {
        String css;
        try (InputStream in = QpscStyle.class.getResourceAsStream("qpsc.css")) {
            assertNotNull(in);
            css = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        css = css.replaceAll("(?s)/\\*.*?\\*/", "");
        List<String> offenders = new ArrayList<>();
        Matcher m = Pattern.compile("([^{}]+)\\{([^}]*)\\}").matcher(css);
        while (m.find()) {
            String body = m.group(2);
            if (!METRIC.matcher(body).find()) {
                continue;
            }
            for (String sel : m.group(1).split(",")) {
                String s = sel.trim();
                // Scoped to a kit class below the root: fine. The root class itself is not a kit class.
                String below = s.replaceFirst("^\\.qpsc-root(\\.[a-z-]+)*", "");
                boolean kit = below.matches(".*\\.q-[a-z-]+.*");
                boolean allowed = ALLOWED.stream().anyMatch(s::contains);
                if (!kit && !allowed) {
                    offenders.add(s + " { " + body.trim().replaceAll("\\s+", " ") + " }");
                }
            }
        }
        assertEquals(
                List.of(),
                offenders,
                "control rules that change sizes in every QPSC window; scope them under a kit class (.q-body)");
    }
}
