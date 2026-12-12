package qupath.ext.qpsc.ui.style;

import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.beans.value.WeakChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * The modality chip: icon and name on the modality's band color, text color chosen by luminance.
 * Sits beside a window title; carries the modality by name and icon as well as by color.
 *
 * <p>Follows its source live. It puts the modality class on itself, so it shows the right colors
 * wherever it is placed inside a QPSC-styled scene.
 */
public class ModalityChip extends HBox {

    private final FontIcon icon = new FontIcon("ion4-md-settings");
    private final Label name = new Label();
    private final ChangeListener<ModalityIdentity> listener = (obs, o, n) -> show(n);

    /** A chip that follows the current modality. */
    public ModalityChip() {
        this(QpscStyle.currentModalityProperty());
    }

    /**
     * A chip that follows {@code source}.
     *
     * @param source the modality to show; a fixed one can be wrapped in a property
     */
    public ModalityChip(ObservableValue<ModalityIdentity> source) {
        getStyleClass().add("q-chip");
        setAlignment(Pos.CENTER);
        name.setMinWidth(Region.USE_PREF_SIZE);
        name.setMnemonicParsing(false);
        getChildren().addAll(icon, name);
        setMinWidth(Region.USE_PREF_SIZE);
        setMaxWidth(Region.USE_PREF_SIZE);
        setMaxHeight(Region.USE_PREF_SIZE);
        show(source.getValue());
        source.addListener(new WeakChangeListener<>(listener));
    }

    private void show(ModalityIdentity id) {
        ModalityIdentity m = id == null ? ModalityIdentity.NONE : id;
        name.setText(m.label());
        icon.setIconLiteral(m.icon());
        QpscStyle.setModalityClass(this, m);
        setAccessibleText("Modality: " + m.label());
    }

    /** The label node (for tests and layout checks). */
    Label nameLabel() {
        return name;
    }
}
