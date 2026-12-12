package qupath.ext.qpsc.ui.style;

import java.util.Locale;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * Status line at the bottom of a main window: connection state (icon plus words, never a bare
 * colored dot), stage position, and "modality | objective". Wraps onto a second line when the
 * window is narrow instead of cutting any item.
 *
 * <p>The owner feeds it: {@link #setConnection}, {@link #setStagePosition}, {@link #objectiveProperty()}.
 * Stage position is never guessed: unknown shows "Stage position unknown".
 */
public class StatusFooter extends FlowPane {

    /** Connection state as the footer shows it. */
    public enum Connection {
        CONNECTED("ion4-md-checkmark-circle", "q-ok-icon"),
        CONNECTING("ion4-md-sync", "q-warn-icon"),
        DISCONNECTED("ion4-md-close-circle", "q-err-icon");

        final String icon;
        final String styleClass;

        Connection(String icon, String styleClass) {
            this.icon = icon;
            this.styleClass = styleClass;
        }
    }

    private final FontIcon connIcon = new FontIcon("ion4-md-close-circle");
    private final Label connText = new Label("Not connected");
    private final Label stage = new Label("Stage position unknown");
    private final Label right = new Label();
    private final ObjectProperty<Connection> connection = new SimpleObjectProperty<>(Connection.DISCONNECTED);
    private final StringProperty objective = new SimpleStringProperty("");

    /** A footer whose modality follows the current modality. */
    public StatusFooter() {
        this(QpscStyle.currentModalityProperty());
    }

    /** A footer that shows {@code modality}. */
    public StatusFooter(ObservableValue<ModalityIdentity> modality) {
        super(18, 2);
        getStyleClass().add("q-footer");
        connIcon.getStyleClass().add("q-icon-sm");
        HBox conn = new HBox(6, connIcon, connText);
        conn.setAlignment(Pos.CENTER_LEFT);
        conn.setMinWidth(Region.USE_PREF_SIZE);
        for (Label l : new Label[] {connText, stage, right}) {
            l.setMinWidth(Region.USE_PREF_SIZE);
            l.setMnemonicParsing(false);
        }
        right.textProperty()
                .bind(Bindings.createStringBinding(
                        () -> {
                            ModalityIdentity m = modality.getValue();
                            String name = m == null ? ModalityIdentity.NONE.label() : m.label();
                            String obj = objective.get();
                            return obj == null || obj.isBlank() ? name : name + " | " + obj;
                        },
                        modality,
                        objective));
        getChildren().addAll(conn, stage, right);
        // A small preferred wrap length: the parent hands the real width down when it lays out.
        setPrefWrapLength(100);
        setMinWidth(0);
        setConnection(Connection.DISCONNECTED, "Not connected");
    }

    /** Shows the connection state with its own words ("Connected (127.0.0.1:5000)"). */
    public void setConnection(Connection state, String text) {
        connection.set(state);
        connIcon.getStyleClass().removeAll("q-ok-icon", "q-warn-icon", "q-err-icon");
        connIcon.getStyleClass().add(state.styleClass);
        connIcon.setIconLiteral(state.icon);
        connText.setText(text);
    }

    /** Stage position in micrometers; any null shows "Stage position unknown". */
    public void setStagePosition(Double x, Double y, Double z) {
        if (x == null || y == null) {
            stage.setText("Stage position unknown");
            return;
        }
        String s = String.format(Locale.ROOT, "Stage  X %.1f   Y %.1f", x, y);
        if (z != null) {
            s += String.format(Locale.ROOT, "   Z %.2f", z);
        }
        stage.setText(s + " um");
    }

    public ObjectProperty<Connection> connectionProperty() {
        return connection;
    }

    /** Objective name shown after the modality; empty shows the modality alone. */
    public StringProperty objectiveProperty() {
        return objective;
    }
}
