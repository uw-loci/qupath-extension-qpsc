package qupath.ext.qpsc.ui.acquisition;

import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogEvent;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.control.RadioButton;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Window;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import qupath.ext.qpsc.acquisition.StagePositionManager;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.ui.style.Card;
import qupath.ext.qpsc.ui.style.ModalityBand;
import qupath.ext.qpsc.ui.style.QpscStyle;
import qupath.ext.qpsc.ui.style.SectionRail;
import qupath.ext.qpsc.ui.style.StatusFooter;

/**
 * The frame of the two acquisition dialogs: a modality band on top, a section rail (one section
 * at a time), the error list and the acquisition preview pinned under the shown section, the
 * button bar, and a status footer under it.
 *
 * <p>Only the section body scrolls, so the buttons stay on screen at any window height. A rail
 * item says what its section needs: a check mark when complete, a warning and "Fix" while one of
 * its fields has a validation error, "On" or "Off" for an optional section, or its own words
 * ("None", "Not used") when it does not apply. The last item, Summary, lists the key value of
 * every section on one page.
 */
final class AcquisitionRailLayout {

    /** Default window size: the approved design's 880 x 700. */
    static final double DEFAULT_WIDTH = 880;

    static final double DEFAULT_HEIGHT = 700;

    /** Screen height kept free for the title bar and the taskbar when the screen is short. */
    static final double SCREEN_MARGIN = 72;

    /** What a section's rail item shows when it has no error. */
    enum Kind {
        /** Required: a check mark. */
        REQUIRED,
        /** Optional with an on switch: "On" or "Off". */
        OPTIONAL,
        /** The summary page: nothing. */
        SUMMARY
    }

    /** One section of the rail with what the layout needs to know about it. */
    final class Entry {
        final SectionRail.Section section;
        final Kind kind;
        final List<String> errorKeys;
        BooleanSupplier on = () -> true;
        /** Words shown instead of a check mark when the section does not apply; null when it does. */
        Supplier<String> notApplicable = () -> null;
        /** The section's key value on the Summary page; null leaves it out. */
        Supplier<String> summary = () -> null;

        private Entry(SectionRail.Section section, Kind kind, List<String> errorKeys) {
            this.section = section;
            this.kind = kind;
            this.errorKeys = errorKeys;
        }

        String title() {
            return section.titleProperty().get();
        }
    }

    final SectionRail rail = new SectionRail("SETUP");
    final ModalityBand band;
    private final RailDialogPane pane;
    private final Map<SectionRail.Section, Entry> entries = new LinkedHashMap<>();
    private final VBox pinned = new VBox();
    private final GridPane summaryGrid = new GridPane();
    private Entry summaryEntry;

    /**
     * Replaces {@code dialog}'s pane with one whose bottom holds the button bar and a status
     * footer. Call before adding button types.
     *
     * @param dialog the dialog
     * @param title the window title, repeated in the band
     * @param subtitle one line on what the dialog does
     * @param help the help button, or null
     */
    AcquisitionRailLayout(Dialog<?> dialog, String title, String subtitle, Node help) {
        pane = new RailDialogPane();
        pane.getStyleClass().add("acq-rail-pane");
        dialog.setDialogPane(pane);
        band = help == null ? new ModalityBand(title, subtitle) : new ModalityBand(title, subtitle, help);
        pane.setHeader(band);
        // The band is this window's modality cue; the styler adds the stylesheet only.
        Window w = pane.getScene() != null ? pane.getScene().getWindow() : null;
        if (w != null) {
            QpscStyle.markOwnCue(w);
        }
        dialog.addEventHandler(DialogEvent.DIALOG_SHOWING, e -> {
            if (pane.getScene() != null) {
                QpscStyle.markOwnCue(pane.getScene().getWindow());
            }
        });

        pinned.getStyleClass().addAll("q-body", "acq-pinned");
        pinned.setMinHeight(Region.USE_PREF_SIZE);
        Node scroll = rail.getCenter();
        rail.setCenter(null);
        VBox column = new VBox(scroll, pinned);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        column.setMinWidth(0);
        rail.setCenter(column);

        summaryGrid.getStyleClass().add("acq-summary");
        summaryGrid.setHgap(12);
        summaryGrid.setVgap(8);
        rail.selectedProperty().addListener((obs, o, n) -> refreshSummary());
    }

    /** The status footer under the buttons. */
    StatusFooter footer() {
        return pane.footer;
    }

    /**
     * Adds a section. Its content goes in a card under the section title.
     *
     * @param errorKeys the validation error keys that belong to this section
     */
    Entry addSection(String title, String icon, Node content, Kind kind, String... errorKeys) {
        keepLabelsWhole(content);
        Card card = Card.plain(content);
        SectionRail.Section s = rail.addSection(title, icon, card);
        Entry e = new Entry(s, kind, List.of(errorKeys));
        entries.put(s, e);
        return e;
    }

    /**
     * Adds the Summary page: the key value of every other section, then the full acquisition
     * estimate.
     *
     * @param figures every preview figure, as rows of caption and value under the sections'
     *     rows (tiles of wrapped values overlapped in a flow, measured in a real QuPath)
     */
    void addSummarySection(Figure... figures) {
        Label caption = new Label("Acquisition estimate");
        caption.getStyleClass().add("q-card-title");
        GridPane estimate = new GridPane();
        estimate.setHgap(12);
        estimate.setVgap(6);
        int row = 0;
        for (Figure f : figures) {
            f.value().setWrapText(true);
            f.value().setMnemonicParsing(false);
            f.value().getStyleClass().add("q-label");
            GridPane.setHgrow(f.value(), Priority.ALWAYS);
            estimate.add(f.caption(), 0, row);
            estimate.add(f.value(), 1, row);
            row++;
        }
        VBox page = new VBox(14, summaryGrid, caption, estimate);
        summaryEntry = addSection("Summary", "ion4-md-list", page, Kind.SUMMARY);
    }

    /** Pins nodes under the shown section, in order (error list, preview, notes). */
    void pin(Node... nodes) {
        pinned.getChildren().addAll(nodes);
    }

    /**
     * Sets every rail item's state from the current validation errors and the sections' own
     * state, and refreshes the Summary page if it is shown.
     */
    void refresh(Map<String, String> errors) {
        for (Entry e : entries.values()) {
            boolean hasError = e.errorKeys.stream().anyMatch(errors::containsKey);
            String na = e.notApplicable.get();
            if (hasError) {
                e.section.setState(SectionRail.State.ATTENTION, "Fix");
            } else if (e.kind == Kind.SUMMARY) {
                e.section.setState(SectionRail.State.NONE, null);
            } else if (e.kind == Kind.OPTIONAL) {
                if (e.on.getAsBoolean()) {
                    e.section.setState(SectionRail.State.NONE, "On");
                } else {
                    e.section.setState(SectionRail.State.OFF, "Off");
                }
            } else if (na != null && na.isEmpty()) {
                e.section.setState(SectionRail.State.NONE, null);
            } else if (na != null) {
                e.section.setState(SectionRail.State.OFF, na);
            } else {
                e.section.setState(SectionRail.State.DONE, null);
            }
        }
        refreshSummary();
    }

    /** The section a validation error key belongs to, or null. */
    Entry entryForError(String key) {
        for (Entry e : entries.values()) {
            if (e.errorKeys.contains(key)) {
                return e;
            }
        }
        return null;
    }

    /** Shows the section of {@code e}. */
    void select(Entry e) {
        if (e != null) {
            rail.select(e.section);
        }
    }

    /**
     * Stops every short label, check box, radio button and button in {@code node} from
     * shrinking below its text, and lets the long ones wrap, so a narrow window wraps instead of
     * cutting words. Text fields and combo boxes still shrink.
     */
    static void keepLabelsWhole(Node node) {
        if ((node instanceof CheckBox || node instanceof RadioButton || node instanceof Label)
                && ((Labeled) node).getText() != null
                && ((Labeled) node).getText().length() > LONG_CHOICE_CHARS) {
            // A long label, check box or radio button wraps instead: it alone would set the width.
            ((Labeled) node).setWrapText(true);
            ((Labeled) node).setMinHeight(Region.USE_PREF_SIZE);
        } else if (node instanceof Labeled l && !l.isWrapText()) {
            l.setMinWidth(Region.USE_PREF_SIZE);
        }
        if (node instanceof Parent p && !(node instanceof javafx.scene.control.Control)) {
            for (Node child : p.getChildrenUnmodifiable()) {
                keepLabelsWhole(child);
            }
        }
    }

    /** Width of a preview tile: four fit in a row of the pinned preview at the default width. */
    static final double STAT_TILE_WIDTH = 124;

    /** Label, check box and radio button texts longer than this wrap. */
    static final int LONG_CHOICE_CHARS = 45;

    List<Entry> entries() {
        return new ArrayList<>(entries.values());
    }

    private void refreshSummary() {
        if (summaryEntry == null || rail.selectedProperty().get() != summaryEntry.section) {
            return;
        }
        summaryGrid.getChildren().clear();
        int row = 0;
        for (Entry e : entries.values()) {
            if (e == summaryEntry) {
                continue;
            }
            String value = e.summary.get();
            if (value == null) {
                continue;
            }
            Hyperlink go = new Hyperlink(e.title());
            go.setMinWidth(Region.USE_PREF_SIZE);
            go.setMnemonicParsing(false);
            go.setOnAction(a -> rail.select(e.section));
            Label v = new Label(value);
            v.setWrapText(true);
            v.setMnemonicParsing(false);
            v.getStyleClass().add("q-label");
            GridPane.setHgrow(v, Priority.ALWAYS);
            summaryGrid.add(go, 0, row);
            summaryGrid.add(v, 1, row);
            row++;
        }
    }

    /**
     * Sets the dialog's size: the design's 880 x 700, shorter on a short screen so the button
     * bar is never below the screen's edge.
     */
    void size() {
        double h = DEFAULT_HEIGHT;
        try {
            Rectangle2D screen = Screen.getPrimary().getVisualBounds();
            h = Math.min(h, screen.getHeight() - SCREEN_MARGIN);
        } catch (RuntimeException e) {
            // No screen (tests): keep the default.
        }
        pane.setPrefSize(DEFAULT_WIDTH, h);
        pane.setMinHeight(Math.min(h, 420));
    }

    /**
     * Feeds the footer while the dialog is showing: the connection state and the stage position
     * from {@link StagePositionManager}'s poll, rechecked every two seconds.
     */
    void followMicroscope(Dialog<?> dialog) {
        StatusFooter footer = pane.footer;
        StagePositionManager manager = StagePositionManager.getInstance();
        Runnable refresh = () -> {
            boolean connected = false;
            try {
                MicroscopeController mc = MicroscopeController.getInstance();
                connected = mc != null && mc.isConnected();
            } catch (RuntimeException e) {
                connected = false;
            }
            footer.setConnection(
                    connected ? StatusFooter.Connection.CONNECTED : StatusFooter.Connection.DISCONNECTED,
                    connected ? "Connected to the microscope server" : "Not connected to the microscope server");
            double x = manager.getX();
            double y = manager.getY();
            double z = manager.getZ();
            footer.setStagePosition(Double.isNaN(x) ? null : x, Double.isNaN(y) ? null : y, Double.isNaN(z) ? null : z);
        };
        PropertyChangeListener onMove = evt -> Platform.runLater(refresh);
        Timeline poll = new Timeline(new KeyFrame(Duration.seconds(2), e -> refresh.run()));
        poll.setCycleCount(Timeline.INDEFINITE);
        dialog.addEventHandler(DialogEvent.DIALOG_SHOWN, e -> {
            manager.addPropertyChangeListener(onMove);
            poll.play();
            refresh.run();
        });
        dialog.addEventHandler(DialogEvent.DIALOG_HIDDEN, e -> {
            poll.stop();
            manager.removePropertyChangeListener(onMove);
        });
        refresh.run();
    }

    /** Marks {@code b} as the window's primary action, with a play icon. */
    static void primary(Button b) {
        if (b == null) {
            return;
        }
        if (!b.getStyleClass().contains("primary")) {
            b.getStyleClass().add("primary");
        }
        FontIcon play = new FontIcon("ion4-md-play");
        play.getStyleClass().add("q-icon-sm");
        b.setGraphic(play);
    }

    /** One figure of the Summary page's estimate: its caption and the label showing its value. */
    record Figure(Label caption, Label value) {}

    /** A Summary figure; the value label is the caller's, so it can be updated. */
    static Figure figure(String caption, Label value) {
        Label c = new Label(caption);
        c.getStyleClass().add("q-note");
        c.setMinWidth(Region.USE_PREF_SIZE);
        return new Figure(c, value);
    }

    /**
     * A figure for the pinned preview: the short form of what {@code source} shows, on one line.
     * The tile is as wide as its value, at least {@link #STAT_TILE_WIDTH}, so tiles of one row
     * keep one height and a long value moves to the next row instead of wrapping.
     *
     * @param shorten turns the source's text into the pinned form
     */
    static VBox pinnedTile(String caption, Label source, java.util.function.UnaryOperator<String> shorten) {
        Label c = new Label(caption);
        c.getStyleClass().add("q-tiny");
        c.setMinWidth(Region.USE_PREF_SIZE);
        Label value = new Label();
        value.textProperty()
                .bind(javafx.beans.binding.Bindings.createStringBinding(
                        () -> shorten.apply(source.getText()), source.textProperty()));
        value.getStyleClass().add("q-stat-value");
        value.setMinWidth(Region.USE_PREF_SIZE);
        value.setMnemonicParsing(false);
        VBox tile = new VBox(1, c, value);
        tile.getStyleClass().add("q-stat");
        tile.setMinWidth(STAT_TILE_WIDTH);
        tile.setMinHeight(Region.USE_PREF_SIZE);
        return tile;
    }

    /** The text before " (", for a pinned tile: "7 x 7 = 49 tiles (10% overlap)" -> "7 x 7 = 49 tiles". */
    static String beforeParenthesis(String s) {
        int i = s == null ? -1 : s.indexOf(" (");
        return i > 0 ? s.substring(0, i) : s;
    }

    /** The text after the last "= ", for a pinned tile: "4 tiles x 4 angles = 16 images" -> "16 images". */
    static String afterEquals(String s) {
        int i = s == null ? -1 : s.lastIndexOf("= ");
        return i >= 0 ? s.substring(i + 2) : s;
    }

    /**
     * Whether the pinned preview is collapsed to its one-line summary. Kept while QuPath runs, so
     * an operator who folded it away for the long modality panels finds it folded next time.
     */
    private static boolean previewCollapsed;

    /**
     * The pinned "Acquisition Preview": a card of tiles that wrap onto more rows. It folds to a
     * one-line summary (the caller binds {@link Card#summaryProperty()}) to give a long section
     * the window's height.
     */
    static Card previewCard(Node... tiles) {
        FlowPane flow = new FlowPane(8, 8, tiles);
        flow.setPrefWrapLength(560);
        flow.setMinWidth(0);
        Card card = new Card("Acquisition Preview", "ion4-md-grid", flow);
        card.getStyleClass().add("acq-preview");
        card.collapsibleProperty().set(true);
        card.expandedProperty().set(!previewCollapsed);
        card.expandedProperty().addListener((obs, o, n) -> previewCollapsed = !n);
        card.setMinHeight(Region.USE_PREF_SIZE);
        // The flow wraps at the width it gets, not at its default 400 px.
        card.widthProperty().addListener((obs, o, n) -> flow.setPrefWrapLength(Math.max(180, n.doubleValue() - 34)));
        return card;
    }

    /**
     * A DialogPane whose bottom is the button bar in an action strip, then the status footer.
     * {@code createButtonBar} runs inside DialogPane's constructor, before this class's field
     * initializers, so the footer field has none.
     */
    static final class RailDialogPane extends DialogPane {
        StatusFooter footer;

        @Override
        protected Node createButtonBar() {
            Node bar = super.createButtonBar();
            HBox actions = new HBox(bar);
            HBox.setHgrow(bar, Priority.ALWAYS);
            actions.getStyleClass().add("q-actions");
            actions.setAlignment(Pos.CENTER_RIGHT);
            footer = new StatusFooter();
            VBox bottom = new VBox(actions, footer);
            bottom.getStyleClass().add("acq-bottom");
            return bottom;
        }

        /** Each button as wide as its own text: the bar's uniform width cut the longest one. */
        @Override
        protected Node createButton(ButtonType buttonType) {
            Node b = super.createButton(buttonType);
            ButtonBar.setButtonUniformSize(b, false);
            return b;
        }
    }
}
