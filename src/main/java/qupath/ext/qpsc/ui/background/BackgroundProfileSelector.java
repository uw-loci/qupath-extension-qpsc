package qupath.ext.qpsc.ui.background;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.background.BackgroundProfiles;
import qupath.ext.qpsc.background.BackgroundProfiles.BackgroundProfile;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.ui.calibration.CalibrationChecker;

/**
 * The "Background profile:" row every acquisition dialog and Background Collection share: a
 * combo of the profiles under the background base folder, a Manage... button that opens
 * {@link BackgroundProfilesDialog}, and under them a status line for the current hardware.
 *
 * <p>The combo is bound to the QuPath-wide active profile ({@code activeBackgroundProfile}):
 * choosing here changes it for every dialog, and a change made elsewhere shows up here. The
 * first item, "(none)", clears it; with none active no background is collected or applied.
 */
public class BackgroundProfileSelector extends VBox {

    private static final Logger logger = LoggerFactory.getLogger(BackgroundProfileSelector.class);

    /** The combo's "no profile" entry. Its id is empty, which {@link BackgroundProfiles} treats as none. */
    static final BackgroundProfile NONE =
            new BackgroundProfile("", "(none)", null, null, null, null, Map.of(), Path.of(""));

    private final ComboBox<BackgroundProfile> combo = new ComboBox<>();
    private final Button manageButton = new Button("Manage...");
    private final Label statusLabel = new Label();
    private final Label label = new Label("Background profile:");
    private final HBox row = new HBox(8);
    private final javafx.beans.property.BooleanProperty statusWanted =
            new javafx.beans.property.SimpleBooleanProperty(true);
    private final Supplier<String> baseFolder;
    private final Runnable onChanged;
    private boolean updating;
    // Held strongly here; the preference keeps only a weak reference, so a closed dialog's
    // selector is collected instead of listening for ever.
    private final ChangeListener<String> activeListener = (obs, was, now) -> Platform.runLater(this::selectActive);

    /**
     * @param baseFolder where the profiles live (the background base folder); re-read on every refresh
     * @param onChanged called after the active profile changed through this combo; may be null
     */
    public BackgroundProfileSelector(Supplier<String> baseFolder, Runnable onChanged) {
        super(4);
        this.baseFolder = baseFolder;
        this.onChanged = onChanged;
        row.setAlignment(Pos.CENTER_LEFT);

        label.setMinWidth(Region.USE_PREF_SIZE);
        label.setLabelFor(combo);
        label.setTooltip(new Tooltip("The set of flat-field backgrounds for the sample setup on the stage now:"
                + " the slide carrier, the slide source, the slide's orientation and the mounting medium."
                + "\nEvery acquisition records which profile it used. Choosing one here changes it everywhere."));

        combo.setPrefWidth(240);
        // A long profile name shortens with an ellipsis instead of cutting the label or the button.
        combo.setMinWidth(0);
        combo.setConverter(new StringConverter<>() {
            @Override
            public String toString(BackgroundProfile p) {
                return p == null ? "" : p.displayName();
            }

            @Override
            public BackgroundProfile fromString(String s) {
                return null;
            }
        });
        combo.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(BackgroundProfile p, boolean empty) {
                super.updateItem(p, empty);
                if (empty || p == null) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                setText(p.displayName());
                setTooltip(p == NONE || p.description() == null ? null : new Tooltip(p.description()));
            }
        });
        combo.valueProperty().addListener((obs, was, now) -> {
            if (updating || now == null) {
                return;
            }
            String id = now == NONE ? null : now.id();
            if (!java.util.Objects.equals(id, BackgroundProfiles.activeId())) {
                BackgroundProfiles.setActiveId(id);
            }
            if (this.onChanged != null) {
                this.onChanged.run();
            }
        });

        manageButton.setTooltip(new Tooltip("Create, edit, activate or delete background profiles."));
        manageButton.setOnAction(e -> BackgroundProfilesDialog.show(
                getScene() == null ? null : getScene().getWindow(), baseFolder.get(), this::refreshProfiles));

        manageButton.setMinWidth(Region.USE_PREF_SIZE);
        statusLabel.setWrapText(true);
        statusLabel.getStyleClass().add("q-wbg-status");

        statusLabel.setMinHeight(Region.USE_PREF_SIZE);
        // Shown when wanted and when there is something to say; no blank line otherwise.
        statusLabel
                .visibleProperty()
                .bind(statusWanted.and(statusLabel.textProperty().isNotEmpty()));
        statusLabel.managedProperty().bind(statusLabel.visibleProperty());
        // The status goes under the row: beside it, a long status took the list's room and cut
        // the profile name.
        row.getChildren().addAll(label, combo, manageButton);
        getChildren().addAll(row, statusLabel);
        PersistentPreferences.activeBackgroundProfileProperty().addListener(new WeakChangeListener<>(activeListener));
        refreshProfiles();
    }

    /** Re-reads the profiles under the base folder and re-selects the active one. */
    public void refreshProfiles() {
        updating = true;
        try {
            List<BackgroundProfile> profiles = BackgroundProfiles.list(baseFolder.get());
            combo.getItems().clear();
            combo.getItems().add(NONE);
            combo.getItems().addAll(profiles);
        } finally {
            updating = false;
        }
        selectActive();
    }

    private void selectActive() {
        updating = true;
        try {
            String id = BackgroundProfiles.activeId();
            BackgroundProfile match = NONE;
            if (id != null) {
                for (BackgroundProfile p : combo.getItems()) {
                    if (p != NONE && p.id().equals(id)) {
                        match = p;
                    }
                }
                if (match == NONE) {
                    logger.debug("Active background profile '{}' is not under {}", id, baseFolder.get());
                }
            }
            combo.setValue(match);
        } finally {
            updating = false;
        }
    }

    /** The selected profile, or null for "(none)" or an active id that is not under the base folder. */
    public BackgroundProfile selectedProfile() {
        BackgroundProfile p = combo.getValue();
        return p == null || p == NONE ? null : p;
    }

    /** The selected profile's id, or null. */
    public String selectedId() {
        BackgroundProfile p = selectedProfile();
        return p == null ? null : p.id();
    }

    /** The selected profile's folder as a path string, or null. */
    public String selectedFolder() {
        BackgroundProfile p = selectedProfile();
        return p == null ? null : p.folder().toString();
    }

    /** Shows the background status of the active profile for this hardware (blank when unknown). */
    public void refreshStatus(String modality, String objective, String detector) {
        if (modality == null || objective == null || detector == null) {
            statusLabel.setText("");
            return;
        }
        if (selectedProfile() == null) {
            statusLabel.setText("No background profile: acquisitions run without background correction.");
            showStatusClass("q-wbg-warn-text");
            return;
        }
        CalibrationChecker.StepStatus status =
                CalibrationChecker.checkBackgroundCorrection(modality, objective, detector);
        statusLabel.setText(status.message());
        showStatusClass(
                switch (status.status()) {
                    case READY -> "q-wbg-ok-text";
                    case WARNING -> "q-wbg-warn-text";
                    default -> "q-wbg-err-text";
                });
    }

    /** Colors the status line through a qpsc.css class (follows the theme). */
    private void showStatusClass(String styleClass) {
        statusLabel.getStyleClass().removeAll("q-wbg-ok-text", "q-wbg-warn-text", "q-wbg-err-text");
        statusLabel.getStyleClass().add(styleClass);
    }

    /**
     * Puts the "Background profile:" label on its own line above the list and Manage..., and
     * lets the list take the rest of the width. For narrow windows (the Acquisition Wizard),
     * where one line left the profile name too little room.
     */
    public void setLabelAbove(boolean above) {
        getChildren().remove(label);
        row.getChildren().remove(label);
        if (above) {
            getChildren().add(0, label);
            HBox.setHgrow(combo, Priority.ALWAYS);
            combo.setMaxWidth(Double.MAX_VALUE);
        } else {
            row.getChildren().add(0, label);
            HBox.setHgrow(combo, null);
            combo.setMaxWidth(Region.USE_PREF_SIZE);
        }
    }

    /** Hides or shows the status label (Background Collection has its own status panel). */
    public void setStatusVisible(boolean visible) {
        statusWanted.set(visible);
    }
}
