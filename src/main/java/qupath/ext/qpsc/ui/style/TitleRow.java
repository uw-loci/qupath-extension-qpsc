package qupath.ext.qpsc.ui.style;

import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * Title, chip and optional subtitle, as used by the band and the stripe header. The title and the
 * chip share a FlowPane so the chip drops under a long title instead of cutting either.
 *
 * <p>JavaFX trap: an HBox asks a FlowPane child for its height without a width, so the FlowPane
 * answers for its default wrap length (400 px) and either reserves rows it does not use or wraps
 * into none. The wrap length is therefore bound to the room the row really has.
 */
final class TitleRow extends VBox {

    final Label title = new Label();
    final Label subtitle = new Label();
    final ModalityChip chip;
    private final FlowPane line;

    TitleRow(ObservableValue<ModalityIdentity> modality, String titleClass, String subtitleClass) {
        super(3);
        setAlignment(Pos.CENTER_LEFT);
        title.getStyleClass().add(titleClass);
        title.setMinWidth(Region.USE_PREF_SIZE);
        title.setMnemonicParsing(false);
        subtitle.getStyleClass().add(subtitleClass);
        subtitle.setWrapText(true);
        subtitle.setMnemonicParsing(false);
        chip = new ModalityChip(modality);
        line = new FlowPane(10, 4, title, chip);
        line.setRowValignment(VPos.CENTER);
        getChildren().add(line);
        subtitle.managedProperty().bind(subtitle.textProperty().isNotEmpty());
        subtitle.visibleProperty().bind(subtitle.managedProperty());
        getChildren().add(subtitle);
        HBox.setHgrow(this, Priority.ALWAYS);
        setMinWidth(0);
    }

    /**
     * Ties the FlowPane's wrap length to the width the row gets inside {@code container}, less what
     * the container's other children and padding take.
     */
    void bindWrap(Region container) {
        line.prefWrapLengthProperty()
                .bind(Bindings.createDoubleBinding(
                        () -> {
                            if (container.getWidth() <= 0) {
                                // Not laid out yet: ask for one line. Asking the container instead
                                // would ask this FlowPane again (it recurses).
                                return title.prefWidth(-1) + line.getHgap() + chip.prefWidth(-1) + 1;
                            }
                            double other = container.snappedLeftInset() + container.snappedRightInset();
                            int n = 0;
                            for (Node c : container.getChildrenUnmodifiable()) {
                                if (c != this && c.isManaged()) {
                                    other += c.prefWidth(-1);
                                    n++;
                                }
                            }
                            double spacing = container instanceof HBox hb ? hb.getSpacing() * n : 0;
                            return Math.max(120, container.getWidth() - other - spacing);
                        },
                        container.widthProperty()));
    }
}
