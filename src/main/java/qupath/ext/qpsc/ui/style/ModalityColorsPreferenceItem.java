package qupath.ext.qpsc.ui.style;

import java.util.Optional;
import javafx.beans.value.ObservableValue;
import javafx.scene.Node;
import javafx.scene.control.Button;
import org.controlsfx.control.PropertySheet;
import org.controlsfx.property.editor.PropertyEditor;

/**
 * The "Modality colors" row in QuPath's preference sheet: a button that opens
 * {@link ModalityColorsWindow}.
 *
 * <p>Why a button and not a COLOR preference per modality: the sheet's rows are fixed when QuPath
 * starts, but the modalities come from the microscope configuration (and change with it); one
 * stored RGB color per row could not hold the hue-and-tone rule, the per-theme derivation,
 * Suggest, or the warning when two colors are too close.
 */
public final class ModalityColorsPreferenceItem implements PropertySheet.Item {

    private final String category;

    /** @param category the preference category to list it under (QPSC's own) */
    public ModalityColorsPreferenceItem(String category) {
        this.category = category;
    }

    @Override
    public Class<?> getType() {
        return Object.class;
    }

    @Override
    public String getCategory() {
        return category;
    }

    @Override
    public String getName() {
        return "Modality colors";
    }

    @Override
    public String getDescription() {
        return "Header and stripe color of each modality's windows, for QuPath's light and dark themes. "
                + "Opens a window with one color per configured modality, Suggest, and a warning when two "
                + "colors are too close to tell apart.";
    }

    @Override
    public Object getValue() {
        return null;
    }

    @Override
    public void setValue(Object value) {
        // Nothing to set: the window stores the colors itself.
    }

    @Override
    public Optional<ObservableValue<? extends Object>> getObservableValue() {
        return Optional.empty();
    }

    @Override
    public Optional<Class<? extends PropertyEditor<?>>> getPropertyEditorClass() {
        return Optional.of(Editor.class);
    }

    /** The button editor; ControlsFX creates it by reflection from the item. */
    public static final class Editor implements PropertyEditor<Object> {

        private final Button button = new Button("Modality colors...");

        /** @param item the preference row (unused) */
        public Editor(PropertySheet.Item item) {
            button.setOnAction(e -> ModalityColorsWindow.show(
                    button.getScene() == null ? null : button.getScene().getWindow()));
        }

        @Override
        public Node getEditor() {
            return button;
        }

        @Override
        public Object getValue() {
            return null;
        }

        @Override
        public void setValue(Object value) {
            // No value.
        }
    }
}
