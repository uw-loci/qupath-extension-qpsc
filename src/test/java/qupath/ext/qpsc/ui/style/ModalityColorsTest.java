package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.style.ModalityColors.Stored;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;
import qupath.ext.qpsc.ui.style.ModalityColors.Vision;

/**
 * {@link ModalityColors} reproduces the Python rule it was ported from.
 *
 * <p>The fixture is written by {@code tools/modality_colors_oracle.py}, which imports the mock-up's
 * {@code modality_colors.py} unchanged; regenerate it rather than editing it by hand.
 */
class ModalityColorsTest {

    private static JsonObject oracle;

    @BeforeAll
    static void load() throws Exception {
        try (var in = ModalityColorsTest.class.getResourceAsStream("modality_colors_oracle.json")) {
            assertNotNull(in, "oracle fixture missing; run tools/modality_colors_oracle.py");
            oracle = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    private static Theme theme(String name) {
        return "light".equals(name) ? Theme.LIGHT : Theme.DARK;
    }

    @Test
    void everyDerivedColorMatchesTheOracle() {
        List<String> wrong = new ArrayList<>();
        for (JsonElement e : oracle.getAsJsonArray("derive")) {
            JsonArray row = e.getAsJsonArray();
            int hue = row.get(0).getAsInt();
            String kind = row.get(1).getAsString();
            Theme t = theme(row.get(2).getAsString());
            String expected = row.get(3).getAsString();
            String got = "band".equals(kind)
                    ? ModalityColors.band(hue, 0, t)
                    : ModalityColors.line(hue, Integer.parseInt(kind), t);
            if (!expected.equals(got)) {
                wrong.add(hue + "/" + kind + "/" + t + ": " + got + " != " + expected);
            }
        }
        assertEquals(List.of(), wrong, "derived colors differ from modality_colors.py");
    }

    @Test
    void textOnFillMatchesTheOracle() {
        for (Map.Entry<String, JsonElement> e :
                oracle.getAsJsonObject("text_on").entrySet()) {
            assertEquals(e.getValue().getAsString(), ModalityColors.textOn(e.getKey()), e.getKey());
        }
    }

    /** The M1..M9 table of the mock-up: seed hue 330 tone 0, then Suggest, neutral gray only. */
    @Test
    void mockUpSequenceM1ToM9() {
        JsonArray rows = oracle.getAsJsonObject("mock_rule2").getAsJsonArray("rows");
        List<Stored> stored = new ArrayList<>();
        stored.add(new Stored(330, 0));
        while (stored.size() < 9) {
            stored.add(ModalityColors.suggest(stored, List.of()).stored());
        }
        for (int i = 0; i < 9; i++) {
            JsonObject r = rows.get(i).getAsJsonObject();
            Stored s = stored.get(i);
            String name = r.get("name").getAsString();
            assertEquals(r.get("hue").getAsInt(), (int) s.hue(), name + " hue");
            assertEquals(r.get("tone").getAsInt(), s.tone(), name + " tone");
            Map<Theme, String> c = ModalityColors.colorsOf(s);
            assertEquals(r.get("light").getAsString(), c.get(Theme.LIGHT), name + " light");
            assertEquals(r.get("dark").getAsString(), c.get(Theme.DARK), name + " dark");
            assertEquals(
                    r.get("contrast_light").getAsDouble(),
                    ModalityColors.surfaceContrast(c.get(Theme.LIGHT), Theme.LIGHT),
                    1e-9,
                    name + " contrast light");
            assertEquals(
                    r.get("contrast_dark").getAsDouble(),
                    ModalityColors.surfaceContrast(c.get(Theme.DARK), Theme.DARK),
                    1e-9,
                    name + " contrast dark");
        }
    }

    /** The production rule counts the accent as taken as well: its sequence from nothing stored. */
    @Test
    void productionSequenceKeepsClearOfTheAccent() {
        JsonArray expected = oracle.getAsJsonObject("production").getAsJsonArray("stored");
        JsonArray scores = oracle.getAsJsonObject("production").getAsJsonArray("scores");
        List<Stored> stored = new ArrayList<>();
        for (int i = 0; i < expected.size(); i++) {
            ModalityColors.Suggestion s = ModalityColors.suggest(stored);
            JsonArray e = expected.get(i).getAsJsonArray();
            assertEquals(e.get(0).getAsInt(), (int) s.stored().hue(), "suggestion " + (i + 1) + " hue");
            assertEquals(e.get(1).getAsInt(), s.stored().tone(), "suggestion " + (i + 1) + " tone");
            assertEquals(scores.get(i).getAsDouble(), s.score(), 1e-9, "suggestion " + (i + 1) + " score");
            stored.add(s.stored());
        }
    }

    @Test
    void separationsMatchTheOracle() {
        for (JsonElement e : oracle.getAsJsonArray("pairs")) {
            JsonArray p = e.getAsJsonArray();
            Map<Vision, Double> got =
                    ModalityColors.separation(p.get(0).getAsString(), p.get(1).getAsString());
            JsonObject want = p.get(2).getAsJsonObject();
            for (Vision v : Vision.values()) {
                assertEquals(
                        want.get(v.name().toLowerCase(java.util.Locale.ROOT)).getAsDouble(),
                        got.get(v),
                        1e-9,
                        p + " " + v);
            }
        }
    }

    /** Text on every band the rule can make reaches 5.58:1; every line color reaches 3.32:1. */
    @Test
    void worstCaseContrastOverEveryHue() {
        double worstBand = Double.POSITIVE_INFINITY;
        double worstLine = Double.POSITIVE_INFINITY;
        for (Theme t : Theme.values()) {
            for (int tone = 0; tone <= 1; tone++) {
                for (int hue = 0; hue < 360; hue++) {
                    String fill = ModalityColors.band(hue, tone, t);
                    worstBand = Math.min(worstBand, ModalityColors.contrast(ModalityColors.textOn(fill), fill));
                    worstLine =
                            Math.min(worstLine, ModalityColors.surfaceContrast(ModalityColors.line(hue, tone, t), t));
                }
            }
        }
        assertEquals(oracle.getAsJsonArray("worst_band").get(0).getAsDouble(), worstBand, 1e-9);
        assertEquals(oracle.getAsJsonArray("worst_line").get(0).getAsDouble(), worstLine, 1e-9);
        assertTrue(worstBand >= 4.5, "band text under 4.5:1");
        assertTrue(worstLine >= 3.0, "line color under 3:1");
    }

    @Test
    void hueOfRoundTripsAndToneFollowsThePick() {
        for (int hue = 0; hue < 360; hue += 15) {
            for (Theme t : Theme.values()) {
                for (int tone = 0; tone <= 1; tone++) {
                    String hx = ModalityColors.line(hue, tone, t);
                    double back = ModalityColors.hueOf(hx);
                    double diff = Math.abs(((back - hue) % 360 + 540) % 360 - 180);
                    // Gamut clipping and 8-bit rounding move the hue a little; never by much.
                    assertTrue(diff < 8, "hue " + hue + " tone " + tone + " " + t + " came back as " + back);
                    assertEquals(tone, ModalityColors.nearestTone(hx, hue, t), "tone of " + hx);
                }
            }
        }
    }
}
