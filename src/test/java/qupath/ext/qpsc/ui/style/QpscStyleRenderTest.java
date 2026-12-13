package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Spinner;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kordamp.ikonli.javafx.FontIcon;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Renders the UI kit (band, stripe + chip, card with every restyled control, section rail, status
 * footer) under QuPath's light and dark themes, writes PNGs to build/qpsc-style-renders, and holds
 * every render to the mock-up's audit rules: nothing cut, short or overflowing at the default
 * width and at 80 %, body text at least 4.5:1, large text, icons and edges at least 3:1.
 */
class QpscStyleRenderTest {

    static final ModalityIdentity PPM = new ModalityIdentity("ppm", "PPM", "ion4-md-aperture");
    static final ModalityIdentity LCP = new ModalityIdentity("lcpolscope", "LC-PolScope", "ion4-md-contrast");
    static final ModalityIdentity FLU = new ModalityIdentity("fluorescence", "Fluorescence", "ion4-md-sunny");
    /** Hue 217: the lowest line contrast the rule makes, right next to the blue accent. */
    static final ModalityIdentity HARD =
            new ModalityIdentity("hard", "Brightfield + Immunofluorescence", "ion4-md-color-filter");

    static final String PALETTE =
            "ppm=330:0:user;lcpolscope=138:0:suggested;fluorescence=72:1:suggested;hard=217:0:user";
    /** Sheet 7, warning state: a hand-picked hue 120 next to LC-PolScope's 138. */
    static final String CLASH = "ppm=330:0:user;lcpolscope=138:0:suggested;fluorescence=72:1:suggested;bf=120:0:user";
    /** Three modalities on the production Suggest sequence (accent counted): every pair meets the floor. */
    static final String CLEAN = "ppm=58:0:suggested;lcpolscope=164:0:suggested;fluorescence=120:1:suggested";

    static final String LONG_SAMPLE = "MH_FNA2_PDAC_patient017_blockB3_section12_rescan";

    @BeforeAll
    static void setUp() {
        FxSupport.startToolkit();
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory(PALETTE));
    }

    @AfterAll
    static void reset() throws Exception {
        fx(() -> {
            QpscTheme.set(Theme.LIGHT);
            return null;
        });
    }

    private static ReadOnlyObjectWrapper<ModalityIdentity> fixed(ModalityIdentity id) {
        return new ReadOnlyObjectWrapper<>(id);
    }

    // ------------------------------------------------------------------ the five components

    static Region bandWindow(ModalityIdentity id) {
        Button help = new Button("?");
        help.getStyleClass().add("quiet");
        ModalityBand band = new ModalityBand(
                fixed(id), "Bounded Acquisition", "Configure and start a new bounded acquisition.", help);
        VBox body = new VBox(controlsCard(), collapsedCard());
        body.getStyleClass().add("q-body");
        StatusFooter footer = new StatusFooter(fixed(id));
        footer.setConnection(StatusFooter.Connection.CONNECTED, "Connected (127.0.0.1:5000)");
        footer.setStagePosition(12450.0, -3820.5, 1846.2);
        footer.objectiveProperty().set("20x");
        VBox root = new VBox(band, body, actions("Cancel", "Start Acquisition"), footer);
        QpscStyle.setModalityClass(root, id);
        return root;
    }

    static Card controlsCard() {
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(8);
        ComboBox<String> obj = new ComboBox<>(FXCollections.observableArrayList("LOCI_20x_PlanApo_NA0.75_air"));
        obj.getSelectionModel().select(0);
        obj.setMaxWidth(Double.MAX_VALUE);
        obj.setMinWidth(0);
        obj.setPrefWidth(120);
        TextField sample = new TextField(LONG_SAMPLE);
        sample.setPrefColumnCount(8);
        TextField empty = new TextField();
        empty.setPromptText("Optional note");
        empty.setPrefColumnCount(8);
        Spinner<Integer> overlap = new Spinner<>(0, 50, 10);
        overlap.setPrefWidth(90);
        TextField disabled = new TextField("Locked by config");
        disabled.setDisable(true);
        disabled.setPrefColumnCount(8);
        int r = 0;
        for (var row : List.of(
                List.of(label("Objective"), obj),
                List.of(label("Sample name"), sample),
                List.of(label("Note"), empty),
                List.of(label("Tile overlap (%)"), overlap),
                List.of(label("Detector"), disabled))) {
            g.add(row.get(0), 0, r);
            g.add(row.get(1), 1, r++);
            GridPane.setHgrow(row.get(1), Priority.ALWAYS);
            if (row.get(1) instanceof Region reg) {
                reg.setMaxWidth(Double.MAX_VALUE);
            }
        }
        CheckBox focus = new CheckBox("Sample is already in focus");
        focus.setSelected(true);
        CheckBox bench = new CheckBox("Benchmark autofocus methods");
        RadioButton center = new RadioButton("Center point + size");
        center.setSelected(true);
        RadioButton corners = new RadioButton("Two corners");
        Button off = new Button("Use Current Position");
        off.setDisable(true);
        ProgressBar p = new ProgressBar(0.46);
        p.setMaxWidth(Double.MAX_VALUE);
        Card c = new Card(
                "Hardware Configuration", "ion4-md-construct", g, new HBox(16, center, corners), focus, bench, off, p);
        return c;
    }

    static Card collapsedCard() {
        Card c = new Card("Z-Stack Options", "ion4-md-albums", new CheckBox("Enable Z-stack acquisition"));
        c.collapsibleProperty().set(true);
        c.expandedProperty().set(false);
        c.summaryProperty().set("Off");
        return c;
    }

    static Label label(String t) {
        Label l = new Label(t);
        l.getStyleClass().add("q-label");
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    static HBox actions(String cancel, String primary) {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button c = new Button(cancel);
        Button p = new Button(primary);
        p.setDefaultButton(true);
        FontIcon play = new FontIcon("ion4-md-play");
        play.getStyleClass().add("q-icon-sm");
        p.setGraphic(play);
        HBox a = new HBox(new Button("Copy Details"), spacer, c, p);
        a.getStyleClass().add("q-actions");
        return a;
    }

    static Region stripeDialog(ModalityIdentity id, boolean scroll) {
        ModalityStripe stripe = new ModalityStripe(fixed(id), "Bounded Acquisition - Error", null);
        FontIcon err = new FontIcon("ion4-md-alert");
        err.getStyleClass().addAll("q-err-icon", "q-icon-lg");
        stripe.setGraphic(err);
        Label head = new Label("Stage move failed");
        head.getStyleClass().add("q-card-title");
        Label msg = new Label("The stage did not reach X 14450.0, Y -2320.5 um within 30 s. "
                + "The acquisition stopped after tile 23 of 49; the tiles already saved are kept.");
        msg.setWrapText(true);
        msg.getStyleClass().add("q-label");
        Label det = new Label("Microscope server: TIMEOUT waiting for XYStage");
        det.setWrapText(true);
        det.getStyleClass().add("q-note");
        VBox body = new VBox(6, head, msg, det);
        body.setPadding(new Insets(16));
        // As in a real window: the body scrolls rather than cut when the window is made narrow.
        Region middle = body;
        if (scroll) {
            javafx.scene.control.ScrollPane sp = new javafx.scene.control.ScrollPane(body);
            sp.setFitToWidth(true);
            sp.setMinHeight(0);
            middle = sp;
        }
        VBox.setVgrow(middle, Priority.ALWAYS);
        VBox root = new VBox(stripe, middle, actions("Cancel", "OK"));
        QpscStyle.setModalityClass(root, id);
        return root;
    }

    static Region rail(ModalityIdentity id) {
        SectionRail rail = new SectionRail("SETUP");
        rail.addSection("Project & Sample", "ion4-md-folder", new Card("Project", null, label(LONG_SAMPLE)))
                .setState(SectionRail.State.DONE, null);
        var hw = rail.addSection("Hardware Configuration", "ion4-md-construct", controlsCard());
        rail.addSection("Acquisition Region", "ion4-md-crop", new Card("Region", null, label("4000 x 3000 um")))
                .setState(SectionRail.State.ATTENTION, "Check");
        rail.addSection("Z-Stack Options", "ion4-md-albums", new Card("Z", null, label("Off")))
                .setState(SectionRail.State.OFF, "Off");
        rail.addSection("Time-Lapse Options", "ion4-md-time", new Card("T", null, label("Off")))
                .setState(SectionRail.State.OFF, "Off");
        rail.select(hw);
        StatusFooter footer = new StatusFooter(fixed(id));
        footer.setConnection(
                StatusFooter.Connection.CONNECTING, "Reconnecting to the microscope server (attempt 3 of 5)");
        VBox root = new VBox(
                new ModalityBand(fixed(id), "Bounded Acquisition", "Configure and start a new bounded acquisition."),
                rail,
                actions("Cancel", "Start Acquisition"),
                footer);
        VBox.setVgrow(rail, Priority.ALWAYS);
        QpscStyle.setModalityClass(root, id);
        return root;
    }

    static Region oldControls(ModalityIdentity id) {
        TableView<String[]> table = new TableView<>();
        TableColumn<String[], String> a = new TableColumn<>("Angle");
        a.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()[0]));
        TableColumn<String[], String> e = new TableColumn<>("Exposure (ms)");
        e.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()[1]));
        table.getColumns().addAll(List.of(a, e));
        table.getItems()
                .addAll(List.of(new String[] {"minus (-7 deg)", "12.5"}, new String[] {"zero (0 deg)", "48.0"}));
        table.getSelectionModel().select(1);
        table.setPrefHeight(110);
        TitledPane tp =
                new TitledPane("Advanced options (not converted yet)", new VBox(8, new CheckBox("Keep raw tiles")));
        TextFlow flow = new TextFlow(
                text("Press ", "q-text-run"),
                text("Refine", "q-step-blue"),
                text(", then ", "q-text-run"),
                text("Accept", "q-step-green"),
                text(" or ", "q-text-run"),
                text("Skip", "q-step-orange"),
                text(" / ", "q-text-run"),
                text("Retry", "q-step-teal"),
                text(".", "q-text-run"));
        VBox body = new VBox(12, tp, table, flow);
        body.getStyleClass().add("q-body");
        VBox root = new VBox(new ModalityStripe(fixed(id), "Multi-Tile Refinement", null), body);
        QpscStyle.setModalityClass(root, id);
        return root;
    }

    /** The colors window's content, taken out of its stage. */
    static Region colorsWindow(String palette) {
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory(palette));
        Stage st = ModalityColorsWindow.create(null).stage();
        Region root = (Region) st.getScene().getRoot();
        st.getScene().setRoot(new Group());
        return root;
    }

    static Text text(String s, String cls) {
        Text t = new Text(s);
        t.getStyleClass().add(cls);
        return t;
    }

    // ------------------------------------------------------------------ render + audit

    record Result(List<String> offenders, List<StyleAudit.Finding> under, Path png) {}

    static Result render(
            String name, java.util.function.Function<Boolean, Region> build, Theme theme, double w, double hFixed)
            throws Exception {
        return fx(() -> {
            double h = hFixed;
            if (h <= 0) {
                // Measured on an unscrolled build: a ScrollPane reports its content's height unwrapped.
                Region probe = build.apply(false);
                Scene tmp = FxSupport.themedScene(probe, theme, w, 3000);
                FxSupport.settle(probe, w, 3000);
                h = Math.ceil(probe.prefHeight(w)) + 1;
                tmp.setRoot(new Group());
            }
            Region root = build.apply(true);
            Scene scene = FxSupport.themedScene(root, theme, w, 3000);
            scene.setRoot(new Group());
            scene = FxSupport.themedScene(root, theme, w, h);
            FxSupport.settle(root, w, h);
            root.snapshot(null, null);
            FxSupport.settle(root, w, h);
            WritableImage img = FxSupport.snapshot(root);
            Path png = FxSupport.renderDir()
                    .resolve(name + "_" + theme.name().toLowerCase(java.util.Locale.ROOT) + ".png");
            FxSupport.writePng(img, png);
            List<String> offenders = new ArrayList<>();
            StyleAudit.scan(root, w).forEach(s -> offenders.add("default: " + s));
            List<StyleAudit.Finding> under = new ArrayList<>();
            for (StyleAudit.Finding f : StyleAudit.measure(root, img)) {
                if (f.under()) {
                    under.add(f);
                }
            }
            double w8 = Math.floor(w * 0.8);
            // A window that sizes to its content (no fixed height) grows when it is narrowed: its
            // text wraps onto more lines. Refit it, or the narrow pass reports SHORT labels a real
            // window would never show.
            double h8 = hFixed > 0 ? h : Math.ceil(root.prefHeight(w8)) + 1;
            FxSupport.settle(root, w8, h8);
            StyleAudit.scan(root, w8).forEach(s -> offenders.add("80%: " + s));
            return new Result(offenders, under, png);
        });
    }

    @Test
    void everyComponentPassesTheAuditInBothThemes() throws Exception {
        Map<String, Result> results = new LinkedHashMap<>();
        for (Theme t : Theme.values()) {
            results.put("band_ppm " + t, render("band_ppm", s -> bandWindow(PPM), t, 600, 0));
            results.put("band_none " + t, render("band_none", s -> bandWindow(ModalityIdentity.NONE), t, 600, 0));
            results.put("band_hard " + t, render("band_hard", s -> bandWindow(HARD), t, 600, 0));
            results.put("stripe_lcp " + t, render("stripe_lcp", s -> stripeDialog(LCP, s), t, 460, 0));
            results.put("stripe_flu " + t, render("stripe_flu", s -> stripeDialog(FLU, s), t, 460, 0));
            results.put("rail_ppm " + t, render("rail_ppm", s -> rail(PPM), t, 880, 640));
            results.put("old_controls " + t, render("old_controls", s -> oldControls(PPM), t, 520, 0));
            results.put("colors_warning " + t, render("colors_warning", s -> colorsWindow(CLASH), t, 820, 560));
            results.put("colors_clean " + t, render("colors_clean", s -> colorsWindow(CLEAN), t, 820, 560));
        }
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory(PALETTE));
        StringBuilder report = new StringBuilder();
        results.forEach((k, r) -> {
            if (!r.offenders().isEmpty() || !r.under().isEmpty()) {
                report.append("\n").append(k).append(" (").append(r.png()).append(")");
                r.offenders().forEach(o -> report.append("\n  ").append(o));
                r.under().forEach(u -> report.append("\n  ").append(u));
            }
        });
        assertEquals("", report.toString(), "audit findings");
    }

    /**
     * A Text node's -fx-text-base-color only resolves once Modena is loaded, i.e. once some Control
     * is in the scene; the q-text-run token class does not depend on that.
     */
    @Test
    void textRunsResolveWithoutAnyControlInTheScene() throws Exception {
        Color[] fills = fx(() -> {
            Text modena = new Text("modena");
            modena.setStyle("-fx-fill: -fx-text-base-color;");
            Text token = new Text("token");
            token.getStyleClass().add("q-text-run");
            VBox root = new VBox(modena, token);
            QpscTheme.set(Theme.DARK);
            Scene s = new Scene(root);
            QpscStyle.apply(s, fixed(PPM));
            root.applyCss();
            return new Color[] {(Color) modena.getFill(), (Color) token.getFill()};
        });
        assertEquals(Color.web("#E8EBEF"), fills[1], "q-text-run resolves to -q-text on the dark theme");
    }
}
