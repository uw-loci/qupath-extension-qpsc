package qupath.ext.qpsc.ui.style;

import java.util.List;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.collections.ListChangeListener;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.DialogPane;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives every window QPSC opens the QPSC stylesheet and the modality cue, and leaves every other
 * window alone.
 *
 * <h2>Which windows are QPSC's</h2>
 * One listener on {@link Window#getWindows()} sees each window as it is shown (the list changes
 * inside {@code show()}, before the window is sized). A window is QPSC's when:
 * <ol>
 *   <li>it carries a mark ({@link QpscStyle#mark}, set by {@code QpscWindows.track} and
 *       {@code DialogOwner.own}, or on its dialog pane), or
 *   <li>the code that called {@code show()} is QPSC code: the first stack frame that is not JDK,
 *       JavaFX, ControlsFX or QuPath's dialog helpers ({@code qupath.fx}) belongs to
 *       {@code qupath.ext.qpsc}, or to a package registered with
 *       {@link QpscStyle#registerFamilyPackage} (the PPM extension registers {@code qupath.ext.ppm.}). This is what catches {@code Alert}s, {@code Dialog}s,
 *       {@code TextInputDialog}/{@code ChoiceDialog}, {@code new Stage()} and the
 *       {@code qupath.fx.dialogs.Dialogs.show*} popups without touching any call site. A window
 *       QuPath's own code shows (first frame {@code qupath.lib...}) or another extension shows is
 *       not QPSC's, even when QPSC code is further down the stack;
 *   <li>no application frame showed it at all (JavaFX opened it from an event, e.g. a
 *       ColorPicker's custom-color dialog) and its owner is a QPSC window.
 * </ol>
 * Popups (ContextMenu, Tooltip, ComboBox lists) follow their owner window.
 *
 * <h2>What it does to one</h2>
 * Adds qpsc.css and the palette sheet to the scene, and the root, theme and modality classes to
 * the scene root; never a {@code setStyle} on anything it did not build. Then the cue:
 * a {@code DialogPane} gets a {@link ModalityStripe} as its header (the old header text and alert
 * icon move into it); any other decorated Stage gets its root wrapped under a cue bar (stripe
 * plus chip). Undecorated and transparent stages (the Acquisition Wizard) and windows marked
 * {@link QpscStyle#markOwnCue} get no added cue. Titles are never changed: the Dialog Position
 * Manager keys on them.
 */
public final class QpscWindowStyler {

    private static final Logger logger = LoggerFactory.getLogger(QpscWindowStyler.class);

    static final String KEY_STYLED = "qpsc.style.styled";
    static final String KEY_WRAPPER = "qpsc.style.wrapper";
    static final String CUE_BAR_CLASS = "q-cue-bar";

    private static final List<String> FRAMEWORK = List.of(
            "java.",
            "javax.",
            "jdk.",
            "sun.",
            "com.sun.",
            "javafx.",
            "org.controlsfx.",
            "qupath.fx.",
            "qupath.lib.gui.dialogs.",
            "org.codehaus.groovy.",
            "groovy.",
            "org.slf4j.",
            "ch.qos.logback.");

    private static final String SELF = QpscWindowStyler.class.getName();
    private static final String QPSC = "qupath.ext.qpsc.";

    /** Class prefixes whose windows get a set modality (QpscStyle.markWindowsShownBy), in registration order. */
    private static final java.util.Map<String, ModalityIdentity> CALLER_MODALITY =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Package prefixes whose windows count as QPSC's: QPSC itself plus registered family members (PPM). */
    private static final java.util.List<String> FAMILY = new java.util.concurrent.CopyOnWriteArrayList<>(List.of(QPSC));

    private static boolean installed;

    private static final ListChangeListener<Window> LISTENER = change -> {
        while (change.next()) {
            if (!change.wasAdded()) {
                continue;
            }
            for (Window w : change.getAddedSubList()) {
                try {
                    onShown(w, callerClasses());
                } catch (RuntimeException e) {
                    logger.warn("Could not style window '{}': {}", describe(w), e.toString());
                }
            }
        }
    };

    private QpscWindowStyler() {}

    /**
     * Starts styling QPSC windows. Idempotent; shows nothing. Call from the extension's install.
     */
    public static void install() {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(QpscWindowStyler::install);
            return;
        }
        install(true);
    }

    /**
     * @param followSession true to follow QuPath's theme and the session's ModalityState; false
     *     for tests, which set both themselves
     */
    static void install(boolean followSession) {
        if (installed) {
            return;
        }
        installed = true;
        if (followSession) {
            QpscTheme.follow();
            QpscStyle.followModalityState();
        }
        Window.getWindows().addListener(LISTENER);
        // Windows already showing (none at startup) are styled only if marked.
        for (Window w : List.copyOf(Window.getWindows())) {
            onShown(w, List.of());
        }
        logger.info("QPSC window styling installed ({} theme)", QpscTheme.get());
    }

    /**
     * Adds a package prefix whose windows are styled like QPSC's. See
     * {@link QpscStyle#registerFamilyPackage(String)}.
     */
    static void addFamilyPackage(String prefix) {
        if (!FAMILY.contains(prefix)) {
            FAMILY.add(prefix);
            logger.info("Windows shown by {}* get the QPSC look", prefix);
        }
    }

    static void addCallerModality(String classPrefix, ModalityIdentity id) {
        CALLER_MODALITY.put(classPrefix, id);
        logger.info("Windows shown by {}* show modality '{}'", classPrefix, id.key());
    }

    static void removeCallerModality(String classPrefix) {
        CALLER_MODALITY.remove(classPrefix);
    }

    /** The modality registered for the class that showed a window, or null; the longest prefix wins. */
    static ModalityIdentity callerModality(List<String> classNames) {
        String first = firstApplicationFrame(classNames);
        if (first == null) {
            return null;
        }
        String best = null;
        for (String prefix : CALLER_MODALITY.keySet()) {
            if (first.startsWith(prefix) && (best == null || prefix.length() > best.length())) {
                best = prefix;
            }
        }
        return best == null ? null : CALLER_MODALITY.get(best);
    }

    static void removeFamilyPackage(String prefix) {
        if (!QPSC.equals(prefix)) {
            FAMILY.remove(prefix);
        }
    }

    /** Stops styling new windows (tests). Styled windows keep their look. */
    static void uninstall() {
        Window.getWindows().removeListener(LISTENER);
        installed = false;
    }

    // ------------------------------------------------------------------ deciding

    /** Class names on the current stack, innermost first. */
    static List<String> callerClasses() {
        return StackWalker.getInstance()
                .walk(s -> s.map(StackWalker.StackFrame::getClassName).toList());
    }

    /** What the first application frame says about who showed the window. */
    enum Creator {
        QPSC,
        OTHER,
        NONE
    }

    /**
     * Who showed a window, from the class names on the stack at {@code show()} (innermost first).
     * Frames of this class and of framework packages are skipped.
     */
    static Creator creatorOf(List<String> classNames) {
        String c = firstApplicationFrame(classNames);
        if (c == null) {
            return Creator.NONE;
        }
        for (String member : FAMILY) {
            if (c.startsWith(member)) {
                return Creator.QPSC;
            }
        }
        return Creator.OTHER;
    }

    /** The first class on the stack (innermost first) that is neither this class nor framework code. */
    static String firstApplicationFrame(List<String> classNames) {
        for (String c : classNames) {
            if (c.startsWith(SELF)) {
                continue;
            }
            boolean framework = false;
            for (String f : FRAMEWORK) {
                if (c.startsWith(f)) {
                    framework = true;
                    break;
                }
            }
            if (!framework) {
                return c;
            }
        }
        return null;
    }

    /** Whether a window is QPSC's, given who showed it. */
    static boolean isQpscWindow(Window w, Creator creator) {
        if (QpscStyle.isMarked(w)) {
            return true;
        }
        DialogPane pane = w.getScene() == null ? null : QpscStyle.dialogPaneOf(w.getScene());
        if (pane != null && Boolean.TRUE.equals(pane.getProperties().get(QpscStyle.KEY_QPSC))) {
            return true;
        }
        if (creator == Creator.QPSC) {
            return true;
        }
        if (creator == Creator.NONE) {
            Window owner = ownerOf(w);
            return owner != null && Boolean.TRUE.equals(owner.getProperties().get(KEY_STYLED));
        }
        return false;
    }

    private static Window ownerOf(Window w) {
        if (w instanceof Stage s) {
            return s.getOwner();
        }
        if (w instanceof PopupWindow p) {
            return p.getOwnerWindow();
        }
        return null;
    }

    // ------------------------------------------------------------------ styling

    static void onShown(Window w, List<String> stack) {
        if (w instanceof PopupWindow popup) {
            Window owner = popup.getOwnerWindow();
            while (owner instanceof PopupWindow p) {
                owner = p.getOwnerWindow();
            }
            if (owner != null && Boolean.TRUE.equals(owner.getProperties().get(KEY_STYLED))) {
                stylePopup(popup, owner);
            }
            return;
        }
        if (!(w instanceof Stage stage)) {
            return;
        }
        if (Boolean.TRUE.equals(w.getProperties().get(KEY_STYLED))) {
            restyle(stage); // shown again: the scene or root may have been replaced
            return;
        }
        if (!isQpscWindow(w, creatorOf(stack))) {
            return;
        }
        QpscStyle.mark(w);
        DialogPane pane = w.getScene() == null ? null : QpscStyle.dialogPaneOf(w.getScene());
        if (!QpscStyle.hasModalityMark(w, pane)) {
            ModalityIdentity id = callerModality(stack);
            if (id != null) {
                w.getProperties().put(QpscStyle.KEY_MODALITY, id);
            }
        }
        style(stage);
    }

    /** Styles a QPSC stage and keeps it styled if its scene or root is replaced. */
    static void style(Stage stage) {
        boolean custom = stage.getStyle() == StageStyle.TRANSPARENT || stage.getStyle() == StageStyle.UNDECORATED;
        DialogPane pane = stage.getScene() == null ? null : QpscStyle.dialogPaneOf(stage.getScene());
        if (custom && !QpscStyle.CUE_OWN.equals(QpscStyle.cueMark(stage, pane))) {
            // A custom frame (the Acquisition Wizard) draws its own header; restyling its controls
            // would fight its inline styles. It opts in with markOwnCue once converted.
            logger.debug("Skipping custom-frame window '{}'", stage.getTitle());
            return;
        }
        stage.getProperties().put(KEY_STYLED, Boolean.TRUE);
        restyle(stage);
        if (!stage.getProperties().containsKey("qpsc.style.sceneListener")) {
            javafx.beans.value.ChangeListener<Scene> onScene = (obs, o, n) -> restyle(stage);
            stage.getProperties().put("qpsc.style.sceneListener", onScene);
            stage.sceneProperty().addListener(onScene);
        }
    }

    private static void restyle(Stage stage) {
        Scene scene = stage.getScene();
        if (scene == null) {
            return;
        }
        DialogPane pane = QpscStyle.dialogPaneOf(scene);
        ObservableValue<ModalityIdentity> modality = QpscStyle.modalityFor(stage, pane);
        Object cue = QpscStyle.cueMark(stage, pane);
        boolean addCue = !QpscStyle.CUE_OWN.equals(cue) && !QpscStyle.CUE_NONE.equals(cue);
        if (pane != null) {
            if (addCue) {
                cueDialogPane(stage, pane, modality);
            }
        } else if (addCue && !(scene.getRoot() instanceof CueRoot)) {
            wrapRoot(stage, scene, modality);
        }
        QpscStyle.apply(scene, modality);
        if (pane != null) {
            remeasureButtons(pane);
        }
        if (!scene.getProperties().containsKey("qpsc.style.rootListener")) {
            javafx.beans.value.ChangeListener<Parent> onRoot = (obs, o, n) -> {
                if (!(n instanceof CueRoot)
                        && n != null
                        && !Boolean.TRUE.equals(n.getProperties().get(KEY_WRAPPER))) {
                    Platform.runLater(() -> restyle(stage));
                }
            };
            scene.getProperties().put("qpsc.style.rootListener", onRoot);
            scene.rootProperty().addListener(onRoot);
        }
    }

    /**
     * Lets a dialog's button bar measure its buttons again. A ButtonBar fixes each button's
     * width (one shared width) the first time it is laid out; a dialog measured before it is
     * shown is laid out without qpsc.css, whose bold default and fill buttons are then wider than
     * that width and show as "Set up and...".
     */
    static void remeasureButtons(DialogPane pane) {
        Node bar = pane.lookup(".button-bar");
        if (bar instanceof javafx.scene.control.ButtonBar bb) {
            for (Node b : bb.getButtons()) {
                // Only the widths the bar set itself (uniform size); a button sized by its caller keeps it.
                if (b instanceof Region r && javafx.scene.control.ButtonBar.isButtonUniformSize(b)) {
                    r.setMinWidth(Region.USE_COMPUTED_SIZE);
                    r.setPrefWidth(Region.USE_COMPUTED_SIZE);
                }
            }
            bb.requestLayout();
            Platform.runLater(() -> growToFit(pane, GROW_ROUNDS));
        }
    }

    /**
     * Widens a shown dialog whose buttons, measured again, are laid out narrower than their
     * labels need. Never shrinks it. Uses each button's laid-out width: the bar's own preferred
     * width lags behind the width it gives its uniform-size buttons, so the check repeats after
     * each growth.
     *
     * @param pane the dialog
     * @param rounds how many more times to check after a growth
     */
    /** How many times a dialog's fit is checked: before it is laid out, and after each growth. */
    private static final int GROW_ROUNDS = 8;

    static void growToFit(DialogPane pane, int rounds) {
        if (rounds <= 0) {
            return;
        }
        Window w = pane.getScene() == null ? null : pane.getScene().getWindow();
        Node barNode = pane.lookup(".button-bar");
        if (w == null || !(barNode instanceof javafx.scene.control.ButtonBar bar)) {
            return;
        }
        if (!w.isShowing() || pane.getWidth() <= 0) {
            // Not laid out yet (a slower machine): look again on the next event.
            Platform.runLater(() -> growToFit(pane, rounds - 1));
            return;
        }
        pane.applyCss();
        pane.layout();
        double widest = bar.getButtonMinWidth();
        for (Node b : bar.getButtons()) {
            if (javafx.scene.control.ButtonBar.isButtonUniformSize(b)) {
                widest = Math.max(widest, computedPrefWidth(b));
            }
        }
        double missing = 0;
        for (Node b : bar.getButtons()) {
            if (b instanceof Region r && r.isManaged() && r.getWidth() > 0) {
                double want = javafx.scene.control.ButtonBar.isButtonUniformSize(b) ? widest : computedPrefWidth(b);
                missing += Math.max(0, want - r.getWidth());
            }
        }
        if (missing > 0.5) {
            w.setWidth(w.getWidth() + Math.ceil(missing));
            Platform.runLater(() -> growToFit(pane, rounds - 1));
        }
    }

    /** A button's preferred width from its label and padding, ignoring a width set on it. */
    private static double computedPrefWidth(Node b) {
        if (b instanceof Region r) {
            double set = r.getPrefWidth();
            r.setPrefWidth(Region.USE_COMPUTED_SIZE);
            double pref = r.prefWidth(-1);
            r.setPrefWidth(set);
            return pref;
        }
        return b.prefWidth(-1);
    }

    private static void stylePopup(PopupWindow popup, Window owner) {
        Scene scene = popup.getScene();
        if (scene == null || scene.getRoot() == null) {
            return;
        }
        QpscStyle.addStylesheets(scene);
        Parent root = scene.getRoot();
        if (!root.getStyleClass().contains(QpscStyle.POPUP_ROOT_CLASS)) {
            root.getStyleClass().add(QpscStyle.POPUP_ROOT_CLASS);
        }
        Parent ownerRoot = owner.getScene() == null ? null : owner.getScene().getRoot();
        ObservableValue<ModalityIdentity> modality = QpscStyle.modalityFor(owner, null);
        QpscStyle.applyClasses(root, modality);
        if (ownerRoot != null) {
            logger.trace("Styled popup of '{}'", describe(owner));
        }
    }

    // ------------------------------------------------------------------ the cue

    /** The wrapper the styler puts around a stage's own root: cue bar on top, the root below. */
    static final class CueRoot extends VBox {
        final Parent original;

        CueRoot(Parent original, ObservableValue<ModalityIdentity> modality) {
            this.original = original;
            getProperties().put(KEY_WRAPPER, Boolean.TRUE);
            ModalityChip chip = new ModalityChip(modality);
            HBox bar = new HBox(8, chip);
            bar.getStyleClass().add(CUE_BAR_CLASS);
            bar.setAlignment(Pos.CENTER_LEFT);
            bar.setMinHeight(Region.USE_PREF_SIZE);
            getChildren().addAll(bar, original);
            VBox.setVgrow(original, Priority.ALWAYS);
        }

        Region bar() {
            return (Region) getChildren().get(0);
        }
    }

    private static void wrapRoot(Stage stage, Scene scene, ObservableValue<ModalityIdentity> modality) {
        Parent original = scene.getRoot();
        if (original == null) {
            return;
        }
        double sceneH = scene.getHeight();
        scene.setRoot(new javafx.scene.Group()); // detach, so the root can become a child
        CueRoot wrapper = new CueRoot(original, modality);
        scene.setRoot(wrapper);
        // A scene built with a fixed height gives the cue bar's height to nothing: grow the window
        // once it is shown, by at most the bar's height, so the content keeps the room it had.
        if (sceneH > 0) {
            Platform.runLater(() -> growForCue(stage, scene, wrapper));
        }
    }

    private static void growForCue(Stage stage, Scene scene, CueRoot wrapper) {
        if (!stage.isShowing() || stage.isMaximized() || stage.isFullScreen() || scene.getRoot() != wrapper) {
            return;
        }
        double barH = wrapper.bar().getHeight();
        double need = wrapper.prefHeight(scene.getWidth()) - scene.getHeight();
        if (barH > 0 && need > 1) {
            stage.setHeight(stage.getHeight() + Math.min(need, barH));
        }
    }

    /**
     * Makes a {@link ModalityStripe} the dialog pane's header. The pane's header text (or, when
     * there is none, the window title) becomes the stripe title and its graphic moves beside it,
     * both kept live. An existing custom header stays, under the stripe.
     */
    private static void cueDialogPane(Stage stage, DialogPane pane, ObservableValue<ModalityIdentity> modality) {
        if (pane.getHeader() instanceof ModalityStripe || pane.getProperties().containsKey(KEY_STYLED)) {
            return;
        }
        pane.getProperties().put(KEY_STYLED, Boolean.TRUE);
        Node customHeader = pane.getHeader();
        ModalityStripe stripe = new ModalityStripe(modality, "", null);
        stripe.titleProperty()
                .bind(Bindings.createStringBinding(
                        () -> {
                            String h = pane.getHeaderText();
                            return customHeader == null && h != null && !h.isBlank() ? h : stage.getTitle();
                        },
                        pane.headerTextProperty(),
                        stage.titleProperty()));
        showGraphic(stripe, pane.getGraphic());
        pane.graphicProperty().addListener((obs, o, n) -> showGraphic(stripe, n));
        Node header = stripe;
        if (customHeader != null) {
            header = new VBox(stripe, customHeader);
        }
        header.getStyleClass().add("q-cue-header-box");
        pane.setHeader(header);
    }

    /** Shows the dialog's graphic in the stripe; an image is copied so the pane keeps its own node. */
    private static void showGraphic(ModalityStripe stripe, Node graphic) {
        if (graphic instanceof ImageView iv) {
            ImageView copy = new ImageView();
            copy.imageProperty().bind(iv.imageProperty());
            copy.setFitWidth(iv.getFitWidth() > 0 ? iv.getFitWidth() : 32);
            copy.setFitHeight(iv.getFitHeight() > 0 ? iv.getFitHeight() : 32);
            copy.setPreserveRatio(true);
            stripe.setGraphic(copy);
        } else {
            stripe.setGraphic(graphic);
        }
    }

    private static String describe(Window w) {
        return w instanceof Stage s && s.getTitle() != null
                ? s.getTitle()
                : w.getClass().getSimpleName();
    }
}
