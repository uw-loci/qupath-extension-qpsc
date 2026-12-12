package qupath.ext.qpsc.ui.style;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.Border;
import javafx.scene.layout.BorderStroke;
import javafx.scene.layout.BorderStrokeStyle;
import javafx.scene.layout.BorderWidths;
import javafx.scene.layout.CornerRadii;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.state.ModalityState;
import qupath.ext.qpsc.ui.style.ModalityColors.ClosestPair;
import qupath.ext.qpsc.ui.style.ModalityColors.Stored;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;
import qupath.ext.qpsc.ui.style.ModalityColors.Vision;
import qupath.ext.qpsc.ui.style.ModalityPalette.Entry;

/**
 * "QPSC Preferences - Modality Colors": one row per modality with its light- and dark-theme
 * swatches, a color picker (only the hue and tone of a pick are kept; lightness is derived per
 * theme) and Suggest. When two colors sit under the separation floor the window says which pair
 * and by how much, and that the name and icon still tell them apart. Apply stores the colors;
 * open QPSC windows recolor at once.
 */
public final class ModalityColorsWindow {

    private static final Logger logger = LoggerFactory.getLogger(ModalityColorsWindow.class);

    static final String TITLE = "QPSC Preferences - Modality Colors";

    private static Stage open;

    private final Map<String, Entry> working = new LinkedHashMap<>();
    private final Map<String, ModalityIdentity> identities = new LinkedHashMap<>();
    private final VBox rows = new VBox(8);
    private final VBox feedback = new VBox();
    private final Stage stage = new Stage();

    private ModalityColorsWindow(Window owner) {
        for (ModalityIdentity id : configured()) {
            identities.put(id.key(), id);
        }
        ModalityPalette palette = ModalityPalette.get();
        palette.ensure(new ArrayList<>(identities.keySet()));
        working.putAll(palette.entries());
        // Stored colors of modalities this scope does not configure still count as taken.
        for (String k : working.keySet()) {
            identities.putIfAbsent(k, ModalityIdentity.of(k));
        }
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setTitle(TITLE);
        QpscStyle.markOwnCue(stage);
        stage.setScene(new Scene(build(), 820, 560));
        refresh();
    }

    /** Opens the window, or brings the open one to the front. FX thread. */
    public static void show(Window owner) {
        if (open != null && open.isShowing()) {
            open.toFront();
            return;
        }
        ModalityColorsWindow w = new ModalityColorsWindow(owner);
        open = w.stage;
        w.stage.show();
    }

    /** Modalities of the active configuration, in config order; empty when none is loaded. */
    static List<ModalityIdentity> configured() {
        List<ModalityIdentity> out = new ArrayList<>();
        try {
            for (String m : ModalityState.getInstance().getValidModalities()) {
                ModalityIdentity id = ModalityIdentity.of(m);
                if (out.stream().noneMatch(o -> o.key().equals(id.key()))) {
                    out.add(id);
                }
            }
        } catch (RuntimeException e) {
            logger.debug("No configured modalities: {}", e.toString());
        }
        return out;
    }

    private VBox build() {
        ModalityStripe header = new ModalityStripe(
                new ReadOnlyObjectWrapper<>(ModalityIdentity.NONE),
                "Modality Colors",
                "Header and stripe color of each modality's windows");
        Label cap = new Label("WINDOW COLOR PER MODALITY");
        cap.getStyleClass().add("q-section-label");
        Card card = Card.plain(cap, rows, feedback);
        Label note = new Label("You choose the hue. Lightness is set per theme so the color keeps at least 3:1 "
                + "contrast on QuPath's light and dark backgrounds. The modality name and icon are always shown "
                + "next to the color.");
        note.getStyleClass().add("q-note");
        note.setWrapText(true);
        VBox body = new VBox(12, card, note);
        body.getStyleClass().add("q-body");
        ScrollPane scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        Button reset = new Button("Reset to Suggested");
        reset.setOnAction(e -> {
            List<String> keys = new ArrayList<>(identities.keySet());
            working.clear();
            List<Stored> taken = new ArrayList<>();
            for (String k : keys) {
                Stored s = ModalityColors.suggest(taken).stored();
                taken.add(s);
                working.put(k, new Entry(s, false));
            }
            refresh();
        });
        Button cancel = new Button("Cancel");
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> stage.close());
        Button apply = new Button("Apply");
        apply.setDefaultButton(true);
        apply.setOnAction(e -> {
            ModalityPalette.get().replaceAll(new LinkedHashMap<>(working));
            logger.info("Modality colors applied: {}", describe(working));
            stage.close();
        });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox actions = new HBox(reset, spacer, cancel, apply);
        actions.getStyleClass().add("q-actions");
        return new VBox(header, scroll, actions);
    }

    private void refresh() {
        rows.getChildren().clear();
        if (identities.isEmpty()) {
            Label none = new Label("No modality is configured yet. Load a microscope configuration first; each "
                    + "modality gets a color the first time it is used.");
            none.setWrapText(true);
            none.getStyleClass().add("q-label");
            rows.getChildren().add(none);
        }
        for (var e : identities.entrySet()) {
            Entry entry = working.get(e.getKey());
            if (entry != null) {
                rows.getChildren().add(row(e.getValue(), entry));
            }
        }
        feedback.getChildren().setAll(feedbackNode());
    }

    private FlowPane row(ModalityIdentity id, Entry entry) {
        Stored s = entry.stored();
        Theme theme = QpscTheme.get();
        String band = ModalityColors.band(s.hue(), s.tone(), theme);
        // Per-row colors go inline on nodes built here: a stylesheet rule (.ikonli-font-icon) beats
        // setIconColor / setTextFill, since only an inline style outranks author CSS. A FontIcon keeps
        // its -fx-font-family in its own inline style, so the style is set BEFORE the icon literal
        // (which merges into it); a setStyle after it would wipe the font and draw empty boxes.
        FontIcon icon = new FontIcon();
        icon.setStyle("-fx-icon-color: " + ModalityColors.textOn(band) + ";");
        icon.setIconSize(14);
        icon.setIconLiteral(id.icon());
        StackPane disc = new StackPane(icon);
        disc.setMinSize(28, 28);
        disc.setMaxSize(28, 28);
        disc.setBackground(new Background(new BackgroundFill(Color.web(band), new CornerRadii(14), Insets.EMPTY)));
        Label name = new Label(id.label());
        name.getStyleClass().add("q-card-title");
        name.setMinWidth(Region.USE_PREF_SIZE);
        name.setMnemonicParsing(false);
        Label sub = new Label(String.format(
                Locale.ROOT,
                "Hue %d%s - %s",
                Math.round(s.hue()),
                s.tone() == ModalityColors.TONE_DEEP ? ", deep tone" : "",
                entry.userChosen() ? "chosen by you" : "suggested"));
        sub.getStyleClass().add("q-note");
        sub.setMinWidth(Region.USE_PREF_SIZE);
        HBox who = new HBox(10, disc, new VBox(1, name, sub));
        who.setAlignment(Pos.CENTER_LEFT);
        who.setMinWidth(Region.USE_PREF_SIZE);
        who.setPrefWidth(300);

        ColorPicker picker = new ColorPicker(Color.web(ModalityColors.line(s.hue(), s.tone(), theme)));
        picker.setMinWidth(Region.USE_PREF_SIZE);
        picker.setAccessibleText(id.label() + " color");
        picker.setOnAction(e -> {
            Color c = picker.getValue();
            String hex = String.format(
                    Locale.ROOT,
                    "#%02X%02X%02X",
                    Math.round(c.getRed() * 255),
                    Math.round(c.getGreen() * 255),
                    Math.round(c.getBlue() * 255));
            double hue = ModalityColors.hueOf(hex);
            working.put(id.key(), new Entry(new Stored(hue, ModalityColors.nearestTone(hex, hue, theme)), true));
            refresh();
        });
        Button suggest = new Button("Suggest");
        suggest.setAccessibleText("Suggest a color for " + id.label());
        suggest.setOnAction(e -> {
            List<Stored> others = new ArrayList<>();
            working.forEach((k, v) -> {
                if (!k.equals(id.key())) {
                    others.add(v.stored());
                }
            });
            working.put(id.key(), new Entry(ModalityColors.suggest(others).stored(), false));
            refresh();
        });
        HBox ctl = new HBox(10, swatch(Theme.LIGHT, s, "Light"), swatch(Theme.DARK, s, "Dark"), picker, suggest);
        ctl.setAlignment(Pos.CENTER_LEFT);
        ctl.setMinWidth(Region.USE_PREF_SIZE);
        FlowPane row = new FlowPane(16, 6, who, ctl);
        row.setRowValignment(VPos.CENTER);
        row.prefWrapLengthProperty().bind(rows.widthProperty());
        return row;
    }

    /** A sample of the stripe on one theme's window color, captioned with the theme's name. */
    private static StackPane swatch(Theme theme, Stored s, String caption) {
        String line = ModalityColors.line(s.hue(), s.tone(), theme);
        Label l = new Label(caption);
        l.getStyleClass().add("q-tiny");
        l.setStyle("-fx-text-fill: " + (theme == Theme.LIGHT ? "#333333" : "#DDDDDD") + ";");
        StackPane p = new StackPane(l);
        p.setMinSize(58, 26);
        p.setMaxSize(58, 26);
        p.setBackground(new Background(new BackgroundFill(Color.web(theme.window), new CornerRadii(5), Insets.EMPTY)));
        p.setBorder(new Border(
                new BorderStroke(Color.web(line), BorderStrokeStyle.SOLID, new CornerRadii(4), new BorderWidths(3))));
        p.setAccessibleText(caption + " theme sample " + line);
        return p;
    }

    private javafx.scene.Node feedbackNode() {
        Map<String, Stored> named = new LinkedHashMap<>();
        working.forEach((k, v) -> named.put(identities.get(k).label(), v.stored()));
        List<ClosestPair> pairs = ModalityColors.closestPairs(named);
        ClosestPair normal = null;
        ClosestPair cvd = null;
        for (ClosestPair p : pairs) {
            if (p.vision() == Vision.NORMAL) {
                normal = normal == null || p.separation() < normal.separation() ? p : normal;
            } else {
                cvd = cvd == null || p.separation() < cvd.separation() ? p : cvd;
            }
        }
        boolean under = pairs.stream().anyMatch(ClosestPair::underFloor);
        if (normal == null || cvd == null) {
            return new Region();
        }
        String text = String.format(
                Locale.ROOT,
                "%s %s / %s: %.1f with normal vision (floor %.0f). %s / %s: %.1f with color-blind vision "
                        + "(%s, floor %.0f).",
                under ? "Too close." : "Every pair meets the floor. Closest:",
                normal.first(),
                normal.second(),
                normal.separation(),
                ModalityColors.FLOOR_NORMAL,
                cvd.first(),
                cvd.second(),
                cvd.separation(),
                cvd.vision().name().toLowerCase(Locale.ROOT),
                ModalityColors.FLOOR_CVD);
        if (under) {
            text += " The name and icon still tell the modalities apart; press Suggest for the most distinct "
                    + "color still free.";
            FontIcon w = new FontIcon("ion4-md-warning");
            w.getStyleClass().addAll("q-warn-icon", "q-icon-md");
            Label msg = new Label(text);
            msg.getStyleClass().add("q-warn-text");
            msg.setWrapText(true);
            HBox.setHgrow(msg, Priority.ALWAYS);
            HBox warn = new HBox(w, msg);
            warn.getStyleClass().add("q-inline-warn");
            return warn;
        }
        Label ok = new Label(text);
        ok.getStyleClass().add("q-note");
        ok.setWrapText(true);
        return ok;
    }

    private static String describe(Map<String, Entry> m) {
        List<String> parts = new ArrayList<>();
        m.forEach((k, e) -> parts.add(k + " hue " + Math.round(e.stored().hue()) + " tone "
                + e.stored().tone()));
        return String.join(", ", parts);
    }

    /** The window's stage (tests). */
    Stage stage() {
        return stage;
    }

    /** Builds the window without showing it (tests and renders). */
    static ModalityColorsWindow create(Window owner) {
        return new ModalityColorsWindow(owner);
    }
}
