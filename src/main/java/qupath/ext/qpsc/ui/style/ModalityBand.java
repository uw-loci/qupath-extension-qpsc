package qupath.ext.qpsc.ui.style;

import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.Node;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * Header band for a main window: the modality color across the top, the modality icon in a disc,
 * the window title with the modality chip beside it, and an optional subtitle. Extra nodes (a help
 * button) go at the far right and keep their full width; the title and subtitle wrap instead.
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
        for (Node n : trailing) {
            // The title and subtitle wrap before a trailing button is squeezed to "Ad...".
            if (n instanceof Region r) {
                r.setMinWidth(Region.USE_PREF_SIZE);
            }
            getChildren().add(n);
        }
        row.bindWrap(this);
        setMinHeight(Region.USE_PREF_SIZE);
        // A parent that asks for the height without a width (a DialogPane header, a BorderPane
        // top) gets the height at the band's real width, so a wrapped subtitle is not cut.
        widthProperty().addListener((obs, o, n) -> {
            if (Math.abs(n.doubleValue() - o.doubleValue()) > 0.5) {
                requestLayout();
            }
        });
        showIcon(modality.getValue());
        modality.addListener(new WeakChangeListener<>(listener));
    }

    @Override
    protected double computePrefHeight(double width) {
        return super.computePrefHeight(width < 0 && getWidth() > 0 ? getWidth() : width);
    }

    @Override
    protected double computeMinHeight(double width) {
        return computePrefHeight(width);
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
