package qupath.ext.qpsc.ui.style;

import java.net.URL;
import java.util.Locale;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.beans.value.WeakChangeListener;
import javafx.collections.ObservableList;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.state.ModalityState;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * The one way to give a scene or a node the QPSC look, and to say what a window is.
 *
 * <p>Most code never calls this: {@link QpscWindowStyler} styles every window QPSC opens. Call it
 * to change what the styler does for one window, before the window is shown:
 *
 * <ul>
 *   <li>{@link #markNeutral(Window)} - the window belongs to no modality (connection, stage map,
 *       setup wizard, bug report, calibration, workflow chain, re-stitch);
 *   <li>{@link #markModality(Window, String)} - the window is about one modality whatever the
 *       current one is;
 *   <li>{@link #markOwnCue(Window)} - the window draws its own {@link ModalityBand} or
 *       {@link ModalityStripe}, so the styler adds the stylesheet but no cue of its own;
 *   <li>{@link #mark(Window)} - the window is QPSC's even though QPSC code did not show it;
 *   <li>{@link #markWindowsShownBy(String, String)} - every window one class shows has a set
 *       modality (for helpers that show their own windows).
 * </ul>
 *
 * <p>The {@code Dialog} forms store the mark on the dialog pane, so they work before the dialog
 * has a window.
 *
 * <p>{@link #apply(Scene, ObservableValue)} is for scenes the styler never sees (snapshot renders,
 * tests). FX thread throughout.
 */
public final class QpscStyle {

    private static final Logger logger = LoggerFactory.getLogger(QpscStyle.class);

    /** Class on the root of every styled scene; every rule in qpsc.css is scoped under it. */
    public static final String ROOT_CLASS = "qpsc-root";
    /** Extra class on a popup's root (ContextMenu, Tooltip, ComboBox list). */
    public static final String POPUP_ROOT_CLASS = "qpsc-popup-root";

    static final String KEY_QPSC = "qpsc.style.window";
    static final String KEY_MODALITY = "qpsc.style.modality";
    static final String KEY_CUE = "qpsc.style.cue";
    static final String KEY_LISTENERS = "qpsc.style.listeners";
    static final String CUE_OWN = "own";
    static final String CUE_NONE = "none";

    private static final ReadOnlyObjectWrapper<ModalityIdentity> CURRENT =
            new ReadOnlyObjectWrapper<>(ModalityIdentity.NONE);
    private static boolean following;

    private QpscStyle() {}

    /** URL of qpsc.css. */
    public static String stylesheet() {
        URL url = QpscStyle.class.getResource("qpsc.css");
        if (url == null) {
            throw new IllegalStateException("qpsc.css missing from the jar");
        }
        return url.toExternalForm();
    }

    // ------------------------------------------------------------------ the current modality

    /** The modality of the current session (ModalityState), as shown on chips and bands. */
    public static ReadOnlyObjectProperty<ModalityIdentity> currentModalityProperty() {
        return CURRENT.getReadOnlyProperty();
    }

    /** Sets the shown modality directly; for renders and tests without a microscope config. */
    public static void setCurrentModalityForRender(ModalityIdentity id) {
        CURRENT.set(id == null ? ModalityIdentity.NONE : id);
        ensurePaletteEntry(CURRENT.get());
    }

    /** Starts following ModalityState (called once by the styler's install). */
    static synchronized void followModalityState() {
        if (following) {
            return;
        }
        following = true;
        try {
            var state = ModalityState.getInstance();
            update(state.modalityProperty().get());
            state.modalityProperty().addListener((obs, o, n) -> {
                if (Platform.isFxApplicationThread()) {
                    update(n);
                } else {
                    Platform.runLater(() -> update(n));
                }
            });
            // The palette is assigned in config order, so the first scope's modalities get the
            // first, most distinct suggestions.
            ModalityPalette.get()
                    .ensure(state.getValidModalities().stream()
                            .map(m -> ModalityIdentity.of(m).key())
                            .toList());
        } catch (RuntimeException | LinkageError e) {
            logger.warn("Modality cue cannot follow the selected modality: {}", e.toString());
        }
    }

    private static void update(String modalityName) {
        ModalityIdentity id = ModalityIdentity.of(modalityName);
        ensurePaletteEntry(id);
        CURRENT.set(id);
    }

    private static void ensurePaletteEntry(ModalityIdentity id) {
        if (id != null && id != ModalityIdentity.NONE) {
            ModalityPalette.get().entryFor(id.key());
        }
    }

    // ------------------------------------------------------------------ the QPSC family

    /**
     * Gives every window shown by code in {@code packagePrefix} the QPSC look, exactly as if QPSC
     * had shown it. For extensions built on QPSC (the PPM analysis extension): call once from the
     * extension's {@code installExtension}, e.g. {@code QpscStyle.registerFamilyPackage("qupath.ext.ppm.")}.
     * Only windows that code shows are affected, never QuPath's own or a third extension's.
     *
     * <p>Public API, kept stable for dependent extensions.
     *
     * @param packagePrefix a package prefix under {@code qupath.ext.}, ending in a dot
     * @throws IllegalArgumentException for any other prefix
     */
    public static void registerFamilyPackage(String packagePrefix) {
        if (packagePrefix == null
                || !packagePrefix.startsWith("qupath.ext.")
                || !packagePrefix.endsWith(".")
                || packagePrefix.length() <= "qupath.ext.".length()) {
            throw new IllegalArgumentException(
                    "Expected a package prefix such as \"qupath.ext.ppm.\", got: " + packagePrefix);
        }
        QpscWindowStyler.addFamilyPackage(packagePrefix);
    }

    // ------------------------------------------------------------------ window marks

    /** Marks a window as QPSC's, so the styler styles it however it was shown. */
    public static void mark(Window window) {
        if (window != null) {
            window.getProperties().put(KEY_QPSC, Boolean.TRUE);
        }
    }

    /** Marks a dialog as QPSC's (stored on its pane, so it works before the dialog has a window). */
    public static void mark(Dialog<?> dialog) {
        if (dialog != null && dialog.getDialogPane() != null) {
            dialog.getDialogPane().getProperties().put(KEY_QPSC, Boolean.TRUE);
        }
    }

    /** The window belongs to no modality: neutral gray cue, "No modality" chip. */
    public static void markNeutral(Window window) {
        markModality(window, (String) null);
    }

    /** The dialog belongs to no modality. */
    public static void markNeutral(Dialog<?> dialog) {
        if (dialog != null && dialog.getDialogPane() != null) {
            dialog.getDialogPane().getProperties().put(KEY_QPSC, Boolean.TRUE);
            dialog.getDialogPane().getProperties().put(KEY_MODALITY, ModalityIdentity.NONE);
        }
    }

    /**
     * The window shows one modality whatever the current one is.
     *
     * @param modalityName configured modality name; null or blank for no modality
     */
    public static void markModality(Window window, String modalityName) {
        if (window != null) {
            ModalityIdentity id = ModalityIdentity.of(modalityName);
            ensurePaletteEntry(id);
            window.getProperties().put(KEY_QPSC, Boolean.TRUE);
            window.getProperties().put(KEY_MODALITY, id);
        }
    }

    /** The window draws its own band or stripe; the styler adds the stylesheet and no cue. */
    public static void markOwnCue(Window window) {
        if (window != null) {
            window.getProperties().put(KEY_QPSC, Boolean.TRUE);
            window.getProperties().put(KEY_CUE, CUE_OWN);
        }
    }

    /**
     * The dialog draws its own band or stripe (its pane's header). Stored on the dialog pane, so it
     * works before the dialog has a window: call it right after building the dialog.
     */
    public static void markOwnCue(Dialog<?> dialog) {
        if (dialog != null && dialog.getDialogPane() != null) {
            dialog.getDialogPane().getProperties().put(KEY_QPSC, Boolean.TRUE);
            dialog.getDialogPane().getProperties().put(KEY_CUE, CUE_OWN);
        }
    }

    /**
     * The dialog shows one modality whatever the current one is. Stored on the dialog pane, so it
     * works before the dialog has a window.
     *
     * @param modalityName configured modality name; null or blank for no modality
     */
    public static void markModality(Dialog<?> dialog, String modalityName) {
        if (dialog != null && dialog.getDialogPane() != null) {
            ModalityIdentity id = ModalityIdentity.of(modalityName);
            ensurePaletteEntry(id);
            dialog.getDialogPane().getProperties().put(KEY_QPSC, Boolean.TRUE);
            dialog.getDialogPane().getProperties().put(KEY_MODALITY, id);
        }
    }

    /**
     * Every window that code in {@code classPrefix} shows gets {@code modalityName}'s cue, unless
     * the window or its dialog pane carries a modality mark of its own. For a class that builds and
     * shows its windows itself, where the caller cannot reach the window to mark it: e.g. a copy of
     * a helper shared between extensions, such as PPM's {@code ApposeEnvLocation}, whose Alerts are
     * about the environment, not the microscope's current modality. "Shows" means the first stack
     * frame at {@code show()} that is not framework code (see {@link QpscWindowStyler}), so a
     * helper's windows are matched whichever thread or call path reached it. Call once, e.g. from
     * {@code installExtension}.
     *
     * <p>Public API, kept stable for dependent extensions.
     *
     * @param classPrefix a fully qualified class name (or package prefix) under {@code qupath.ext.};
     *     it also matches the class's nested and lambda classes
     * @param modalityName configured modality name; null or blank for the neutral "No modality" cue
     * @throws IllegalArgumentException for a prefix outside {@code qupath.ext.}
     */
    public static void markWindowsShownBy(String classPrefix, String modalityName) {
        if (classPrefix == null
                || !classPrefix.startsWith("qupath.ext.")
                || classPrefix.length() <= "qupath.ext.".length()) {
            throw new IllegalArgumentException(
                    "Expected a class name such as \"qupath.ext.ppm.service.ApposeEnvLocation\", got: " + classPrefix);
        }
        ModalityIdentity id = ModalityIdentity.of(modalityName);
        ensurePaletteEntry(id);
        QpscWindowStyler.addCallerModality(classPrefix, id);
    }

    /** Whether the window (or its dialog pane) asked for no cue from the styler, or draws its own. */
    static Object cueMark(Window window, DialogPane pane) {
        Object c = window.getProperties().get(KEY_CUE);
        if (c == null && pane != null) {
            c = pane.getProperties().get(KEY_CUE);
        }
        return c;
    }

    /** Whether the window or its dialog pane carries a modality mark. */
    static boolean hasModalityMark(Window window, DialogPane pane) {
        return window.getProperties().containsKey(KEY_MODALITY)
                || (pane != null && pane.getProperties().containsKey(KEY_MODALITY));
    }

    /** True if the window carries any QPSC mark. */
    public static boolean isMarked(Window window) {
        return window != null && Boolean.TRUE.equals(window.getProperties().get(KEY_QPSC));
    }

    // ------------------------------------------------------------------ applying

    /**
     * Gives a scene the stylesheets and its root the QPSC classes, following the theme and the
     * modality. Idempotent. Never touches the root's inline style.
     *
     * @param scene    the scene
     * @param modality what to show; null to follow the current modality
     */
    public static void apply(Scene scene, ObservableValue<ModalityIdentity> modality) {
        if (scene == null) {
            return;
        }
        addStylesheets(scene);
        if (scene.getRoot() != null) {
            applyClasses(scene.getRoot(), modality);
        }
    }

    /** Adds qpsc.css and the palette sheet (in that order) to a scene and keeps the palette current. */
    static void addStylesheets(Scene scene) {
        ObservableList<String> sheets = scene.getStylesheets();
        String main = stylesheet();
        if (!sheets.contains(main)) {
            sheets.add(main);
        }
        ModalityPalette palette = ModalityPalette.get();
        String current = palette.stylesheetProperty().get();
        sheets.removeIf(s -> s.startsWith("data:text/css") && !s.equals(current) && isPaletteSheet(scene, s));
        if (!sheets.contains(current)) {
            sheets.add(current);
        }
        scene.getProperties().put("qpsc.style.palette", current);
        if (!scene.getProperties().containsKey(KEY_LISTENERS)) {
            ChangeListener<String> l = (obs, o, n) -> {
                int i = scene.getStylesheets().indexOf(o);
                if (i >= 0) {
                    scene.getStylesheets().set(i, n);
                } else if (!scene.getStylesheets().contains(n)) {
                    scene.getStylesheets().add(n);
                }
                scene.getProperties().put("qpsc.style.palette", n);
            };
            scene.getProperties().put(KEY_LISTENERS, l);
            palette.stylesheetProperty().addListener(new WeakChangeListener<>(l));
        }
    }

    private static boolean isPaletteSheet(Scene scene, String sheet) {
        return sheet.equals(scene.getProperties().get("qpsc.style.palette"));
    }

    /**
     * Puts the root, theme and modality classes on a node and keeps them current. Idempotent: a
     * second call replaces what the node follows.
     *
     * @param node     usually a scene root
     * @param modality what to show; null to follow the current modality
     */
    public static void applyClasses(Node node, ObservableValue<ModalityIdentity> modality) {
        ObservableValue<ModalityIdentity> source = modality != null ? modality : currentModalityProperty();
        if (!node.getStyleClass().contains(ROOT_CLASS)) {
            node.getStyleClass().add(ROOT_CLASS);
        }
        Object old = node.getProperties().get(KEY_LISTENERS);
        if (old instanceof Followers f) {
            f.detach();
        }
        Followers f = new Followers(node, source);
        node.getProperties().put(KEY_LISTENERS, f);
    }

    /** Sets the modality class on a node (and removes any other). */
    static void setModalityClass(Node node, ModalityIdentity id) {
        node.getStyleClass().removeIf(c -> c.startsWith("qpsc-mod-"));
        node.getStyleClass().add((id == null ? ModalityIdentity.NONE : id).cssClass());
    }

    static void setThemeClass(Node node, Theme theme) {
        node.getStyleClass().removeIf(c -> c.startsWith("qpsc-theme-"));
        node.getStyleClass().add("qpsc-theme-" + theme.name().toLowerCase(Locale.ROOT));
    }

    /** The modality a window shows: its own mark, its dialog pane's, or the current one. */
    @SuppressWarnings("unchecked")
    static ObservableValue<ModalityIdentity> modalityFor(Window window, DialogPane pane) {
        Object m = window.getProperties().get(KEY_MODALITY);
        if (m == null && pane != null) {
            m = pane.getProperties().get(KEY_MODALITY);
        }
        if (m instanceof ModalityIdentity id) {
            return new ReadOnlyObjectWrapper<>(id);
        }
        if (m instanceof ObservableValue<?> ov) {
            return (ObservableValue<ModalityIdentity>) ov;
        }
        return currentModalityProperty();
    }

    /**
     * Theme and modality listeners for one node, held by the node itself (in its properties) and
     * registered weakly, so a closed window is not kept alive by the global properties.
     */
    private static final class Followers {
        private final ObservableValue<ModalityIdentity> modality;
        private final ChangeListener<ModalityIdentity> onModality;
        private final ChangeListener<Theme> onTheme;
        private final WeakChangeListener<ModalityIdentity> weakModality;
        private final WeakChangeListener<Theme> weakTheme;

        Followers(Node node, ObservableValue<ModalityIdentity> modality) {
            this.modality = modality;
            this.onModality = (obs, o, n) -> setModalityClass(node, n);
            this.onTheme = (obs, o, n) -> setThemeClass(node, n);
            setModalityClass(node, modality.getValue());
            setThemeClass(node, QpscTheme.get());
            this.weakModality = new WeakChangeListener<>(onModality);
            this.weakTheme = new WeakChangeListener<>(onTheme);
            modality.addListener(weakModality);
            QpscTheme.themeProperty().addListener(weakTheme);
        }

        void detach() {
            modality.removeListener(weakModality);
            QpscTheme.themeProperty().removeListener(weakTheme);
        }
    }

    /** The DialogPane a window shows, if it is a dialog. */
    static DialogPane dialogPaneOf(Scene scene) {
        if (scene == null || scene.getRoot() == null) {
            return null;
        }
        Parent root = scene.getRoot();
        if (root instanceof DialogPane dp) {
            return dp;
        }
        for (Node n : root.getChildrenUnmodifiable()) {
            if (n instanceof DialogPane dp) {
                return dp;
            }
        }
        return null;
    }
}
