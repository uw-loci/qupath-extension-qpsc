package qupath.ext.qpsc.ui.style;

import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.Node;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * Header band for a main window: the modality color across the top, the modality icon in a disc,
 * the window title with the modality chip beside it, and an optional subtitle. Extra nodes (a help
 * button) go at the far right.
 *
 * <p>A window that uses a band should call {@link QpscStyle#markOwnCue} so the styler does not
 * add a second cue above it.
 */
public class ModalityBand extends HBox {

    private final TitleRow row;
    private final FontIcon icon = new FontIcon("ion4-md-settings");
    private final ChangeListener<ModalityIdentity> listener = (obs, o, n) -> showIcon(n);

    /** A band that follows the current modality. */
    public ModalityBand(String title, String subtitle, Node... trailing) {
        this(QpscStyle.currentModalityProperty(), title, subtitle, trailing);
    }

    /**
     * A band that follows {@code modality}.
     *
     * @param modality what the band shows
     * @param title    window title (the same words as the window's title bar)
     * @param subtitle one line on what the window does; null for none
     * @param trailing nodes at the far right
     */
    public ModalityBand(ObservableValue<ModalityIdentity> modality, String title, String subtitle, Node... trailing) {
        super(12);
        getStyleClass().add("q-band");
        icon.getStyleClass().add("q-icon-lg");
        StackPane disc = new StackPane(icon);
        disc.getStyleClass().add("q-band-disc");
        disc.setMinSize(34, 34);
        disc.setMaxSize(34, 34);
        row = new TitleRow(modality, "q-band-title", "q-band-subtitle");
        row.title.setText(title);
        row.subtitle.setText(subtitle == null ? "" : subtitle);
        getChildren().addAll(disc, row);
        getChildren().addAll(trailing);
        row.bindWrap(this);
        showIcon(modality.getValue());
        modality.addListener(new WeakChangeListener<>(listener));
    }

    private void showIcon(ModalityIdentity id) {
        ModalityIdentity m = id == null ? ModalityIdentity.NONE : id;
        icon.setIconLiteral(m.icon());
        QpscStyle.setModalityClass(this, m);
    }

    /** The title text. */
    public javafx.beans.property.StringProperty titleProperty() {
        return row.title.textProperty();
    }

    /** The subtitle text; empty hides it. */
    public javafx.beans.property.StringProperty subtitleProperty() {
        return row.subtitle.textProperty();
    }
}
