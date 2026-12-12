package qupath.ext.qpsc.ui.style;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * A section of a window: card surface with a 3:1 edge, a header (icon disc, title, and when
 * collapsed a one-line summary), and the section's content. Replaces TitledPane in converted
 * windows; a collapsible card collapses on a click or Space/Enter on its header.
 */
public class Card extends VBox {

    private final VBox content = new VBox(10);
    private final HBox head;
    private final Label title = new Label();
    private final Label summary = new Label();
    private final FontIcon chevron = new FontIcon("ion4-md-arrow-dropdown");
    private final BooleanProperty expanded = new SimpleBooleanProperty(this, "expanded", true);
    private final BooleanProperty collapsible = new SimpleBooleanProperty(this, "collapsible", false);

    /**
     * A card with a header.
     *
     * @param titleText section title, in title case ("Acquisition Region")
     * @param iconLiteral Ionicons 4 literal for the header disc; null for none
     * @param children the section's content
     */
    public Card(String titleText, String iconLiteral, Node... children) {
        getStyleClass().add("q-card");
        title.setText(titleText);
        title.getStyleClass().add("q-card-title");
        title.setMinWidth(Region.USE_PREF_SIZE);
        title.setMnemonicParsing(false);
        summary.getStyleClass().add("q-summary");
        summary.setMinWidth(0);
        summary.setMnemonicParsing(false);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        head = new HBox();
        head.getStyleClass().add("q-card-head");
        head.setAlignment(Pos.CENTER_LEFT);
        if (iconLiteral != null) {
            FontIcon fi = new FontIcon(iconLiteral);
            fi.getStyleClass().add("q-icon-sm");
            StackPane disc = new StackPane(fi);
            disc.getStyleClass().add("q-disc");
            disc.setMinSize(28, 28);
            disc.setMaxSize(28, 28);
            head.getChildren().add(disc);
        }
        chevron.getStyleClass().addAll("q-chev", "q-icon-md");
        head.getChildren().addAll(title, spacer, summary, chevron);
        content.getChildren().addAll(children);
        getChildren().addAll(head, content);

        summary.managedProperty().bind(expanded.not().and(summary.textProperty().isNotEmpty()));
        summary.visibleProperty().bind(summary.managedProperty());
        chevron.managedProperty().bind(collapsible);
        chevron.visibleProperty().bind(collapsible);
        content.managedProperty().bind(expanded);
        content.visibleProperty().bind(expanded);
        expanded.addListener(
                (obs, o, n) -> chevron.setIconLiteral(n ? "ion4-md-arrow-dropdown" : "ion4-md-arrow-dropright"));
        head.setOnMouseClicked(e -> toggle());
        head.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.SPACE || e.getCode() == KeyCode.ENTER) {
                toggle();
                e.consume();
            }
        });
        collapsible.addListener((obs, o, n) -> {
            head.setFocusTraversable(n);
            head.setCursor(n ? Cursor.HAND : Cursor.DEFAULT);
            if (!n) {
                expanded.set(true);
            }
        });
    }

    /** A card with no header: a plain framed surface. */
    public static Card plain(Node... children) {
        Card c = new Card("", null, children);
        c.getChildren().remove(c.head);
        return c;
    }

    private void toggle() {
        if (collapsible.get()) {
            expanded.set(!expanded.get());
        }
    }

    /** The content box; add the section's controls here. */
    public VBox getContent() {
        return content;
    }

    public StringProperty titleProperty() {
        return title.textProperty();
    }

    /** One line shown in the header while the card is collapsed ("Off", "4 angles"). */
    public StringProperty summaryProperty() {
        return summary.textProperty();
    }

    public BooleanProperty expandedProperty() {
        return expanded;
    }

    public BooleanProperty collapsibleProperty() {
        return collapsible;
    }
}
