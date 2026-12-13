package qupath.ext.qpsc.model;

import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;

/**
 * White balance modes supported by the QPSC acquisition system.
 *
 * <p>Each mode has a display name (shown in UI combo boxes), a protocol name
 * (sent over the socket protocol and stored in YAML configuration files),
 * and a qpsc.css color class used to tell single-angle and per-angle modes apart.
 *
 * <p>This enum is the single source of truth for WB mode names, shared by
 * BackgroundCollectionController, UnifiedAcquisitionController, and
 * ExistingImageAcquisitionController.
 *
 * @author Mike Nelson
 * @since 4.1
 */
public enum WbMode {
    OFF("Off", "off", false, "q-wb-off"),
    CAMERA_AWB("Camera AWB", "camera_awb", true, "q-wb-camera-awb"),
    SIMPLE("Simple (90deg)", "simple", true, "q-wb-simple"),
    PER_ANGLE("Per-angle (PPM)", "per_angle", true, "q-wb-per-angle");

    /** Every mode's color class, to clear one before setting another. */
    private static final String[] STYLE_CLASSES = {"q-wb-off", "q-wb-camera-awb", "q-wb-simple", "q-wb-per-angle"};

    private final String displayName;
    private final String protocolName;
    private final boolean requiresBackgrounds;
    private final String styleClass;

    WbMode(String displayName, String protocolName, boolean requiresBackgrounds, String styleClass) {
        this.displayName = displayName;
        this.protocolName = protocolName;
        this.requiresBackgrounds = requiresBackgrounds;
        this.styleClass = styleClass;
    }

    /** Name shown in UI combo boxes (e.g., "Simple (90deg)"). */
    public String getDisplayName() {
        return displayName;
    }

    /** Name used in socket protocol and YAML files (e.g., "simple"). */
    public String getProtocolName() {
        return protocolName;
    }

    /** Whether this mode requires matching background images for acquisition. */
    public boolean requiresBackgrounds() {
        return requiresBackgrounds;
    }

    /**
     * The qpsc.css class that colors this mode's name (bold, in a token color: gray for Off,
     * teal, blue and purple for the three modes). The colors only tell the modes apart; they carry
     * no good or bad meaning.
     */
    public String getStyleClass() {
        return styleClass;
    }

    /**
     * Creates a Label with the mode's display name in its color.
     *
     * @param mode the WB mode
     * @return a styled Label
     */
    public static Label createColoredLabel(WbMode mode) {
        Label label = new Label(mode.getDisplayName());
        label.getStyleClass().add(mode.getStyleClass());
        return label;
    }

    /**
     * Applies a color-coded cell factory to a ComboBox whose items are WB mode display names.
     * Colors both the dropdown list cells and the selected-item button cell.
     *
     * @param comboBox the ComboBox to style
     */
    public static void applyColorCellFactory(ComboBox<String> comboBox) {
        comboBox.setCellFactory(lv -> createColoredListCell());
        comboBox.setButtonCell(createColoredListCell());
    }

    private static ListCell<String> createColoredListCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                getStyleClass().removeAll(STYLE_CLASSES);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(item);
                    try {
                        getStyleClass().add(WbMode.fromDisplayName(item).getStyleClass());
                    } catch (IllegalArgumentException e) {
                        // An unknown name keeps the plain text color.
                    }
                }
            }
        };
    }

    /**
     * Look up a WbMode by its UI display name.
     *
     * @param displayName the display name (e.g., "Per-angle (PPM)")
     * @return the matching WbMode
     * @throws IllegalArgumentException if no match found
     */
    public static WbMode fromDisplayName(String displayName) {
        if (displayName == null) {
            return PER_ANGLE; // default
        }
        for (WbMode mode : values()) {
            if (mode.displayName.equals(displayName)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Unknown WB mode display name: " + displayName);
    }

    /**
     * Look up a WbMode by its protocol/YAML name.
     *
     * @param protocolName the protocol name (e.g., "per_angle")
     * @return the matching WbMode
     * @throws IllegalArgumentException if no match found
     */
    public static WbMode fromProtocolName(String protocolName) {
        if (protocolName == null) {
            return PER_ANGLE; // default
        }
        for (WbMode mode : values()) {
            if (mode.protocolName.equals(protocolName)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Unknown WB mode protocol name: " + protocolName);
    }
}
