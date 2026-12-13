package qupath.ext.qpsc.ui.style;

import java.util.ArrayList;
import java.util.List;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * Rail layout for a large setup dialog: a list of sections on the left, one section shown at a
 * time on the right. Each rail item carries its state in words or a mark (done, needs attention,
 * off), never by color alone. Up and Down move between items; Enter or Space opens one.
 *
 * <p>Usage: {@code rail.addSection("Acquisition Region", "ion4-md-crop", content)}, then put the
 * rail in the window's center. The content of every section stays in the scene graph's ownership
 * of the rail: only the shown one is attached. {@link #setFooter} pins a node under the shown
 * section. The rail column is as wide as its longest item, and at least 220 px.
 */
public class SectionRail extends BorderPane {

    /** What a rail item says about its section. */
    public enum State {
        /** Nothing to say. */
        NONE,
        /** The section is complete: a check mark. */
        DONE,
        /** The section needs attention: a warning mark plus the state text. */
        ATTENTION,
        /** The section is switched off: the word, as text. */
        OFF
    }

    /** One section of the rail. */
    public final class Section {
        private final HBox item;
        private final Label name;
        private final FontIcon mark = new FontIcon("ion4-md-checkmark");
        private final Label stateText = new Label();
        private final Node content;
        private final StringProperty title = new SimpleStringProperty();
        private final ObjectProperty<State> state = new SimpleObjectProperty<>(State.NONE);

        private Section(String titleText, String iconLiteral, Node content) {
            this.content = content;
            title.set(titleText);
            FontIcon icon = new FontIcon(iconLiteral == null ? "ion4-md-radio-button-on" : iconLiteral);
            name = new Label();
            name.textProperty().bind(title);
            name.setMinWidth(Region.USE_PREF_SIZE);
            name.setMnemonicParsing(false);
            stateText.getStyleClass().add("q-rail-state");
            stateText.setMinWidth(Region.USE_PREF_SIZE);
            // The name takes the free room, which puts the state at the right edge (a spacer node
            // would cost two gaps of width in every item).
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);
            item = new HBox(icon, name, stateText, mark);
            item.getStyleClass().add("q-rail-item");
            item.setAlignment(Pos.CENTER_LEFT);
            item.setFocusTraversable(true);
            item.setAccessibleRole(AccessibleRole.TAB_ITEM);
            item.accessibleTextProperty().bind(title);
            item.setOnMouseClicked(e -> select(this));
            item.setOnKeyPressed(e -> {
                if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.SPACE) {
                    select(this);
                    e.consume();
                } else if (e.getCode() == KeyCode.DOWN || e.getCode() == KeyCode.UP) {
                    int i = sections.indexOf(this) + (e.getCode() == KeyCode.DOWN ? 1 : -1);
                    if (i >= 0 && i < sections.size()) {
                        sections.get(i).item.requestFocus();
                    }
                    e.consume();
                }
            });
            state.addListener((obs, o, n) -> showState());
            showState();
        }

        private void showState() {
            State s = state.get();
            mark.getStyleClass().removeAll("q-ok-icon", "q-warn-icon");
            boolean showMark = s == State.DONE || s == State.ATTENTION;
            mark.setManaged(showMark);
            mark.setVisible(showMark);
            if (s == State.DONE) {
                mark.setIconLiteral("ion4-md-checkmark");
                mark.getStyleClass().add("q-ok-icon");
            } else if (s == State.ATTENTION) {
                mark.setIconLiteral("ion4-md-warning");
                mark.getStyleClass().add("q-warn-icon");
            }
            if (s == State.OFF && stateText.getText().isEmpty()) {
                stateText.setText("Off");
            }
            boolean showText = !stateText.getText().isEmpty() && s != State.DONE;
            stateText.setManaged(showText);
            stateText.setVisible(showText);
        }

        public StringProperty titleProperty() {
            return title;
        }

        public ObjectProperty<State> stateProperty() {
            return state;
        }

        /** Sets the state and the words shown with it (for OFF and ATTENTION). */
        public void setState(State s, String text) {
            stateText.setText(text == null ? "" : text);
            state.set(s);
            showState();
        }

        public Node getContent() {
            return content;
        }
    }

    /** Narrowest the rail column gets; it grows to its longest item. */
    static final double RAIL_MIN_WIDTH = 220;

    private final VBox rail = new VBox() {
        @Override
        protected double computePrefWidth(double height) {
            return railWidth();
        }
    };
    private final VBox body = new VBox(12);
    private final VBox footerSlot = new VBox();
    private double widest;
    private final Label bodyTitle = new Label();
    private final List<Section> sections = new ArrayList<>();
    private final ReadOnlyObjectWrapper<Section> selected = new ReadOnlyObjectWrapper<>();

    /**
     * An empty rail.
     *
     * @param heading the small caps label above the items ("SETUP"); null for none
     */
    public SectionRail(String heading) {
        rail.getStyleClass().add("q-rail");
        // As wide as the longest item, never narrower than RAIL_MIN_WIDTH; never squeezed.
        rail.setMinWidth(Region.USE_PREF_SIZE);
        rail.setMaxWidth(Region.USE_PREF_SIZE);
        if (heading != null) {
            Label h = new Label(heading);
            h.getStyleClass().add("q-section-label");
            h.setPadding(new Insets(0, 0, 6, 10));
            rail.getChildren().add(h);
        }
        bodyTitle.getStyleClass().add("q-title");
        bodyTitle.setWrapText(true);
        body.getStyleClass().add("q-body");
        ScrollPane scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setMinHeight(0);
        footerSlot.setMinHeight(Region.USE_PREF_SIZE);
        footerSlot.managedProperty().bind(javafx.beans.binding.Bindings.isNotEmpty(footerSlot.getChildren()));
        VBox column = new VBox(scroll, footerSlot);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        column.setMinWidth(0);
        setLeft(rail);
        setCenter(column);
    }

    /**
     * The rail column's width: its widest item (title in bold), at least {@link #RAIL_MIN_WIDTH}.
     * It never shrinks while the rail lives, so a state word that comes and goes ("Fix") does not
     * shift the body sideways as the user types.
     */
    private double railWidth() {
        double w = 0;
        for (Node n : rail.getChildren()) {
            w = Math.max(w, n.prefWidth(-1));
        }
        for (Section s : sections) {
            w = Math.max(w, boldWidth(s));
        }
        widest = Math.max(
                widest, Math.max(RAIL_MIN_WIDTH, Math.ceil(w + rail.snappedLeftInset() + rail.snappedRightInset())));
        return widest;
    }

    /** An item's width with its title in bold, as it is when selected, so selecting one moves nothing. */
    private static double boldWidth(Section s) {
        double now = s.item.prefWidth(-1);
        Font f = s.name.getFont();
        if (f == null || f.getStyle().toLowerCase(java.util.Locale.ROOT).contains("bold")) {
            return now;
        }
        Text t = new Text(s.name.getText());
        t.setFont(Font.font(f.getFamily(), FontWeight.BOLD, f.getSize()));
        return now + Math.max(0, t.getLayoutBounds().getWidth() - s.name.prefWidth(-1));
    }

    /** Adds a section; the first one added is shown. */
    public Section addSection(String title, String iconLiteral, Node content) {
        Section s = new Section(title, iconLiteral, content);
        sections.add(s);
        rail.getChildren().add(s.item);
        if (selected.get() == null) {
            select(s);
        }
        return s;
    }

    /** Shows a section. */
    public void select(Section s) {
        if (s == null || !sections.contains(s)) {
            return;
        }
        Section old = selected.get();
        if (old != null) {
            old.item.getStyleClass().remove("q-selected");
        }
        s.item.getStyleClass().add("q-selected");
        bodyTitle.textProperty().bind(s.title);
        body.getChildren().setAll(bodyTitle, s.content);
        if (s.content instanceof Region r) {
            VBox.setVgrow(r, Priority.SOMETIMES);
        }
        selected.set(s);
    }

    public ReadOnlyObjectProperty<Section> selectedProperty() {
        return selected.getReadOnlyProperty();
    }

    public List<Section> getSections() {
        return List.copyOf(sections);
    }

    /**
     * Pins a node under the shown section, outside its scroll (an acquisition preview, a summary):
     * it stays in view whichever section is shown. Null removes it.
     *
     * @param footer the node; its own classes give it padding (e.g. {@code q-body})
     */
    public void setFooter(Node footer) {
        footerSlot.getChildren().setAll(footer == null ? List.of() : List.of(footer));
    }

    /** The pinned footer, or null. */
    public Node getFooter() {
        return footerSlot.getChildren().isEmpty()
                ? null
                : footerSlot.getChildren().get(0);
    }

    /** The rail column (for width and layout checks). */
    VBox railColumn() {
        return rail;
    }
}
