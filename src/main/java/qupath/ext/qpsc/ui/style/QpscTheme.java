package qupath.ext.qpsc.ui.style;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.Scene;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Whether QuPath is showing a light or a dark theme, followed live.
 *
 * <p>Read by resolving {@code -fx-background} on a probe node, the same color QuPath's themes
 * define, and splitting at the brightness Modena's own ladders use (49 %). That covers user
 * themes too, which may not say which they are. QuPath's {@code QuPathStyleManager} only tells us
 * WHEN the theme changed. FX thread only.
 */
public final class QpscTheme {

    private static final Logger logger = LoggerFactory.getLogger(QpscTheme.class);

    private static final ReadOnlyObjectWrapper<Theme> THEME = new ReadOnlyObjectWrapper<>(Theme.LIGHT);

    private static boolean listening;

    private QpscTheme() {}

    /** The current theme. Changes on the FX thread when QuPath's theme changes. */
    public static ReadOnlyObjectProperty<Theme> themeProperty() {
        return THEME.getReadOnlyProperty();
    }

    /** The current theme. */
    public static Theme get() {
        return THEME.get();
    }

    /** Sets the theme directly; for renders and tests that load the theme stylesheets themselves. */
    public static void set(Theme theme) {
        THEME.set(theme == null ? Theme.LIGHT : theme);
    }

    /** Starts following QuPath's theme preference. Idempotent; FX thread. */
    static void follow() {
        refresh();
        if (listening) {
            return;
        }
        listening = true;
        try {
            qupath.lib.gui.prefs.QuPathStyleManager.selectedStyleProperty()
                    .addListener((obs, o, n) -> Platform.runLater(QpscTheme::refresh));
            qupath.lib.gui.prefs.QuPathStyleManager.fontProperty()
                    .addListener((obs, o, n) -> Platform.runLater(QpscTheme::refresh));
        } catch (LinkageError | RuntimeException e) {
            logger.warn(
                    "Cannot follow QuPath theme changes; QPSC windows keep the theme found at startup: {}",
                    e.toString());
        }
    }

    /** Re-reads the theme from the active stylesheets. FX thread. */
    public static void refresh() {
        Theme found = probe();
        if (found != null && found != THEME.get()) {
            logger.info("QPSC windows follow the {} theme", found.name().toLowerCase(java.util.Locale.ROOT));
        }
        if (found != null) {
            THEME.set(found);
        }
    }

    /** Resolves -fx-background through the user-agent stylesheets in force; null if it cannot. */
    static Theme probe() {
        try {
            Region r = new Region();
            r.setStyle("-fx-background-color: -fx-background;");
            new Scene(new StackPane(r));
            r.applyCss();
            if (r.getBackground() == null || r.getBackground().getFills().isEmpty()) {
                return fromColorScheme();
            }
            Paint p = r.getBackground().getFills().get(0).getFill();
            if (!(p instanceof Color c)) {
                return fromColorScheme();
            }
            return isDark(c) ? Theme.DARK : Theme.LIGHT;
        } catch (RuntimeException e) {
            logger.debug("Theme probe failed: {}", e.toString());
            return fromColorScheme();
        }
    }

    /** Modena's ladder brightness: 0.3 R + 0.59 G + 0.11 B on the stored components. */
    static boolean isDark(Color c) {
        return 0.3 * c.getRed() + 0.59 * c.getGreen() + 0.11 * c.getBlue() < 0.495;
    }

    private static Theme fromColorScheme() {
        try {
            var scheme = qupath.lib.gui.prefs.QuPathStyleManager.getStyleColorScheme();
            if (scheme == null) {
                return null;
            }
            return scheme == javafx.application.ColorScheme.DARK ? Theme.DARK : Theme.LIGHT;
        } catch (LinkageError | RuntimeException e) {
            return null;
        }
    }
}
