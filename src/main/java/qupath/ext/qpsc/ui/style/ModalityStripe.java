package qupath.ext.qpsc.ui.style;

import javafx.beans.value.ObservableValue;
import javafx.scene.Node;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * Header for a small dialog (alert, confirm, progress): a thin stripe in the modality color, then
 * the title with the modality chip beside it on the card color. Extra nodes go at the far right.
 *
 * <p>The styler builds one of these as the header of every QPSC {@code DialogPane} it cues.
 */
public class ModalityStripe extends VBox {

    private final TitleRow row;
    private final HBox header;
    private final HBox graphicSlot = new HBox();
    private final javafx.beans.value.ChangeListener<ModalityIdentity> listener =
            (obs, o, n) -> QpscStyle.setModalityClass(this, n);

    /** A stripe header that follows the current modality. */
    public ModalityStripe(String title, String subtitle, Node... trailing) {
        this(QpscStyle.currentModalityProperty(), title, subtitle, trailing);
    }

    /**
     * A stripe header that follows {@code modality}.
     *
     * @param modality what it shows
     * @param title    the title
     * @param subtitle a second line; null for none
     * @param trailing nodes at the far right
     */
    public ModalityStripe(ObservableValue<ModalityIdentity> modality, String title, String subtitle, Node... trailing) {
        getStyleClass().add("q-stripe-box");
        Region stripe = new Region();
        stripe.getStyleClass().add("q-stripe");
        row = new TitleRow(modality, "q-stripe-title", "q-stripe-subtitle");
        row.title.setText(title);
        row.subtitle.setText(subtitle == null ? "" : subtitle);
        graphicSlot.managedProperty().bind(javafx.beans.binding.Bindings.isNotEmpty(graphicSlot.getChildren()));
        graphicSlot.setAlignment(javafx.geometry.Pos.CENTER);
        header = new HBox(12, graphicSlot, row);
        header.getStyleClass().add("q-stripe-header");
        header.getChildren().addAll(trailing);
        row.bindWrap(header);
        getChildren().addAll(stripe, header);
        setMinHeight(Region.USE_PREF_SIZE);
        QpscStyle.setModalityClass(this, modality.getValue());
        modality.addListener(new javafx.beans.value.WeakChangeListener<>(listener));
    }

    /** The title text. */
    public javafx.beans.property.StringProperty titleProperty() {
        return row.title.textProperty();
    }

    /** The subtitle text; empty hides it. */
    public javafx.beans.property.StringProperty subtitleProperty() {
        return row.subtitle.textProperty();
    }

    /** Shows a graphic (an alert icon) left of the title; null removes it. */
    public void setGraphic(Node graphic) {
        if (graphic == null) {
            graphicSlot.getChildren().clear();
        } else {
            graphicSlot.getChildren().setAll(graphic);
        }
    }

    /** The chip (for tests). */
    ModalityChip chip() {
        return row.chip;
    }
}
