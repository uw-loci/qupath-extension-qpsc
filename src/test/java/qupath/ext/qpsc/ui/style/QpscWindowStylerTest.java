package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.*;
import static qupath.ext.qpsc.ui.style.FxSupport.flush;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.util.ArrayList;
import java.util.List;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import other.extension.ForeignWindows;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;
import qupath.ext.qpsc.ui.style.QpscWindowStyler.Creator;

/**
 * The window hook styles QPSC's windows, through every way QPSC shows one, and nothing else.
 * Shows real windows: run with a display (CI uses xvfb-run; locally DISPLAY=:99).
 */
class QpscWindowStylerTest {

    static final ModalityIdentity PPM = new ModalityIdentity("ppm", "PPM", "ion4-md-aperture");
    static final ModalityIdentity LCP = new ModalityIdentity("lcpolscope", "LC-PolScope", "ion4-md-contrast");

    private final List<Window> opened = new ArrayList<>();

    @BeforeAll
    static void setUp() throws Exception {
        FxSupport.startToolkit();
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory("ppm=330:0:user;lcpolscope=138:0:suggested"));
        fx(() -> {
            QpscWindowStyler.install(false);
            return null;
        });
    }

    @AfterAll
    static void tearDown() throws Exception {
        fx(() -> {
            QpscWindowStyler.uninstall();
            return null;
        });
    }

    @BeforeEach
    void reset() throws Exception {
        fx(() -> {
            QpscTheme.set(Theme.LIGHT);
            QpscStyle.setCurrentModalityForRender(PPM);
            return null;
        });
    }

    @AfterEach
    void closeAll() throws Exception {
        fx(() -> {
            for (Window w : opened) {
                w.hide();
            }
            return null;
        });
        opened.clear();
    }

    private Stage stage(String title, Parent root) {
        Stage s = new Stage();
        s.setTitle(title);
        s.setScene(new Scene(root, 320, 200));
        opened.add(s);
        return s;
    }

    private static boolean hasSheet(Scene scene) {
        return scene.getStylesheets().contains(QpscStyle.stylesheet());
    }

    // ------------------------------------------------------------------ who showed it

    @Test
    void firstApplicationFrameDecides() {
        String self = QpscWindowStyler.class.getName();
        assertEquals(
                Creator.QPSC,
                QpscWindowStyler.creatorOf(List.of(
                        self + "$1",
                        "javafx.stage.Window",
                        "qupath.fx.dialogs.Dialogs",
                        "qupath.ext.qpsc.ui.UserErrors")));
        assertEquals(
                Creator.OTHER,
                QpscWindowStyler.creatorOf(List.of(
                        "javafx.stage.Stage",
                        "qupath.lib.gui.commands.ProjectCommands",
                        "qupath.ext.qpsc.QpscExtension")),
                "QuPath's own window opened from a QPSC menu action is QuPath's");
        assertEquals(
                Creator.OTHER,
                QpscWindowStyler.creatorOf(
                        List.of("javafx.stage.Stage", "qupath.ext.dialogmanager.Foo", "qupath.ext.qpsc.X")));
        assertEquals(Creator.NONE, QpscWindowStyler.creatorOf(List.of("javafx.stage.Stage", "com.sun.glass.ui.Foo")));
        assertEquals(
                Creator.QPSC,
                QpscWindowStyler.creatorOf(List.of("javafx.stage.Stage", "qupath.ext.qpsc.ui.Foo$$Lambda/0x1")));
    }

    @Test
    void registeredFamilyPackageCountsAsQpsc() {
        List<String> ppmStack =
                List.of("javafx.stage.Stage", "qupath.ext.ppm.ui.PPMHueRangePanel", "qupath.ext.ppm.SetupPPM");
        assertEquals(Creator.OTHER, QpscWindowStyler.creatorOf(ppmStack));
        QpscStyle.registerFamilyPackage("qupath.ext.ppm.");
        try {
            assertEquals(Creator.QPSC, QpscWindowStyler.creatorOf(ppmStack));
            assertEquals(
                    Creator.OTHER, QpscWindowStyler.creatorOf(List.of("javafx.stage.Stage", "qupath.ext.ppmx.Foo")));
        } finally {
            QpscWindowStyler.removeFamilyPackage("qupath.ext.ppm.");
        }
        assertThrows(IllegalArgumentException.class, () -> QpscStyle.registerFamilyPackage("qupath."));
        assertThrows(IllegalArgumentException.class, () -> QpscStyle.registerFamilyPackage("qupath.ext.ppm"));
    }

    // ------------------------------------------------------------------ creation paths

    @Test
    void stageShownByQpscCodeIsStyledAndKeepsItsInlineStyleAndTitle() throws Exception {
        fx(() -> {
            VBox root = new VBox(new Label("Body"));
            root.setStyle("-fx-padding: 7;");
            Stage s = stage("QPSC Style Test - Stage", root);
            s.show();
            Scene scene = s.getScene();
            assertTrue(hasSheet(scene), "qpsc.css attached");
            assertInstanceOf(QpscWindowStyler.CueRoot.class, scene.getRoot(), "cue bar added");
            assertSame(root, ((QpscWindowStyler.CueRoot) scene.getRoot()).original);
            assertEquals("-fx-padding: 7;", root.getStyle(), "inline style untouched");
            assertEquals("QPSC Style Test - Stage", s.getTitle(), "title untouched");
            assertTrue(scene.getRoot()
                    .getStyleClass()
                    .containsAll(List.of("qpsc-root", "qpsc-mod-ppm", "qpsc-theme-light")));
            return null;
        });
    }

    @Test
    void stageShownByOtherCodeIsLeftAlone() throws Exception {
        fx(() -> {
            VBox root = new VBox(new Label("Not ours"));
            Stage s = stage("Other Extension Window", root);
            ForeignWindows.show(s);
            assertFalse(hasSheet(s.getScene()));
            assertSame(root, s.getScene().getRoot());
            assertFalse(root.getStyleClass().contains("qpsc-root"));
            return null;
        });
    }

    @Test
    void markedStageIsStyledWhoeverShowsIt() throws Exception {
        fx(() -> {
            Stage s = stage("QPSC Style Test - Marked", new VBox(new Label("Marked")));
            QpscStyle.mark(s);
            ForeignWindows.show(s);
            assertTrue(hasSheet(s.getScene()));
            return null;
        });
    }

    @Test
    void customFrameWindowGetsNoCueUnlessItOptsIn() throws Exception {
        fx(() -> {
            VBox root = new VBox(new Label("Wizard-like"));
            Stage s = stage("QPSC Style Test - Frameless", root);
            s.initStyle(StageStyle.UNDECORATED);
            s.show();
            assertSame(root, s.getScene().getRoot());
            assertFalse(hasSheet(s.getScene()));
            return null;
        });
    }

    @Test
    void alertGetsStripeHeaderWithItsHeaderTextAndChip() throws Exception {
        fx(() -> {
            Alert a = new Alert(Alert.AlertType.ERROR, "The stage did not reach the target.", ButtonType.OK);
            a.setTitle("QPSC Style Test - Error");
            a.setHeaderText("Stage move failed");
            a.initModality(Modality.NONE);
            a.show();
            opened.add(a.getDialogPane().getScene().getWindow());
            DialogPane pane = a.getDialogPane();
            assertInstanceOf(ModalityStripe.class, pane.getHeader());
            ModalityStripe stripe = (ModalityStripe) pane.getHeader();
            assertEquals("Stage move failed", stripe.titleProperty().get());
            assertEquals("PPM", stripe.chip().nameLabel().getText());
            assertTrue(hasSheet(pane.getScene()));
            assertEquals("QPSC Style Test - Error", a.getTitle());
            return null;
        });
    }

    @Test
    void qupathFxDialogsPopupIsStyled() throws Exception {
        fx(() -> {
            var d = qupath.fx.dialogs.Dialogs.builder()
                    .title("QPSC Style Test - Builder")
                    .contentText("Shown through qupath.fx.dialogs.Dialogs")
                    .buttons(ButtonType.OK)
                    .modality(Modality.NONE)
                    .build();
            d.show();
            opened.add(d.getDialogPane().getScene().getWindow());
            assertTrue(hasSheet(d.getDialogPane().getScene()));
            assertInstanceOf(ModalityStripe.class, d.getDialogPane().getHeader());
            assertEquals(
                    "QPSC Style Test - Builder",
                    ((ModalityStripe) d.getDialogPane().getHeader())
                            .titleProperty()
                            .get(),
                    "no header text: the stripe shows the window title");
            return null;
        });
    }

    @Test
    void textInputDialogIsStyled() throws Exception {
        fx(() -> {
            TextInputDialog d = new TextInputDialog("12");
            d.setTitle("QPSC Style Test - Input");
            d.initModality(Modality.NONE);
            d.show();
            opened.add(d.getDialogPane().getScene().getWindow());
            assertTrue(hasSheet(d.getDialogPane().getScene()));
            return null;
        });
    }

    @Test
    void dialogMarkedOwnCueBeforeItHasAWindowKeepsItsHeader() throws Exception {
        fx(() -> {
            javafx.scene.control.Dialog<Void> d = new javafx.scene.control.Dialog<>();
            d.setTitle("QPSC Style Test - Own Band");
            ModalityBand band = new ModalityBand("QPSC Style Test - Own Band", null);
            d.getDialogPane().setHeader(band);
            d.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
            d.initModality(Modality.NONE);
            QpscStyle.markOwnCue(d);
            d.show();
            opened.add(d.getDialogPane().getScene().getWindow());
            assertSame(band, d.getDialogPane().getHeader(), "no stripe over a dialog that draws its own band");
            assertTrue(hasSheet(d.getDialogPane().getScene()));
            return null;
        });
    }

    @Test
    void dialogMarkedWithAModalityShowsItWhateverIsCurrent() throws Exception {
        fx(() -> {
            Alert a = new Alert(Alert.AlertType.INFORMATION, "About LC-PolScope", ButtonType.OK);
            a.setTitle("QPSC Style Test - Dialog Modality");
            a.initModality(Modality.NONE);
            QpscStyle.markModality(a, "LC-PolScope");
            a.show();
            opened.add(a.getDialogPane().getScene().getWindow());
            Parent root = a.getDialogPane().getScene().getRoot();
            String key = ModalityIdentity.of("LC-PolScope").cssClass();
            assertTrue(root.getStyleClass().contains(key), root.getStyleClass() + " lacks " + key);
            assertFalse(root.getStyleClass().contains("qpsc-mod-ppm"));
            return null;
        });
    }

    @Test
    void windowsShownByARegisteredClassGetItsModality() throws Exception {
        String helper = qupath.ext.qpsc.testhelper.SharedPrompt.class.getName();
        assertThrows(IllegalArgumentException.class, () -> QpscStyle.markWindowsShownBy("other.Foo", null));
        fx(() -> {
            QpscStyle.markWindowsShownBy(helper, null);
            try {
                Alert shared = qupath.ext.qpsc.testhelper.SharedPrompt.show("QPSC Style Test - Shared Prompt");
                opened.add(shared.getDialogPane().getScene().getWindow());
                assertTrue(shared.getDialogPane()
                        .getScene()
                        .getRoot()
                        .getStyleClass()
                        .contains("qpsc-mod-none"));
                assertEquals(
                        "No modality",
                        ((ModalityStripe) shared.getDialogPane().getHeader())
                                .chip()
                                .nameLabel()
                                .getText());
                // Any other QPSC alert still shows the current modality.
                Alert ours = new Alert(Alert.AlertType.INFORMATION, "Ours", ButtonType.OK);
                ours.setTitle("QPSC Style Test - Not Shared");
                ours.initModality(Modality.NONE);
                ours.show();
                opened.add(ours.getDialogPane().getScene().getWindow());
                assertTrue(ours.getDialogPane()
                        .getScene()
                        .getRoot()
                        .getStyleClass()
                        .contains("qpsc-mod-ppm"));
            } finally {
                QpscWindowStyler.removeCallerModality(helper);
            }
            return null;
        });
    }

    /**
     * A ButtonBar fixes its buttons' width the first time it is laid out, before the stylesheet the
     * styler adds makes the default button bold: "Set up and run" showed as "Set up and..." in a
     * real QuPath (PPM's environment dialog). The styler lets the bar measure again.
     */
    @Test
    void dialogButtonsAreMeasuredWithTheStylesheet() throws Exception {
        fx(() -> {
            ButtonType run = new ButtonType("Set up and run", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
            Alert a = new Alert(
                    Alert.AlertType.CONFIRMATION, "PPM needs its Python environment.", run, ButtonType.CANCEL);
            a.setTitle("QPSC Style Test - Button Width");
            a.initModality(Modality.NONE);
            // Laid out once before it is shown, without the stylesheet (in QuPath something
            // measures dialogs before show(): the bar then fixes its widths).
            a.getDialogPane().applyCss();
            a.getDialogPane().layout();
            a.show();
            opened.add(a.getDialogPane().getScene().getWindow());
            return null;
        });
        flush();
        String shown = fx(() -> {
            Alert a = null;
            for (Window w : opened) {
                if (w instanceof Stage st && "QPSC Style Test - Button Width".equals(st.getTitle())) {
                    javafx.scene.Parent root = st.getScene().getRoot();
                    root.applyCss();
                    root.layout();
                    javafx.scene.control.Button b = (javafx.scene.control.Button) root.lookupAll(".button").stream()
                            .filter(n -> n instanceof javafx.scene.control.Button bb
                                    && "Set up and run".equals(bb.getText()))
                            .findFirst()
                            .orElseThrow();
                    return ((javafx.scene.text.Text) b.lookup(".text")).getText();
                }
            }
            return "not found";
        });
        assertEquals("Set up and run", shown);
    }

    /**
     * The PPM white balance result: a narrow monospace table, then Close, "Collect background
     * now..." and Open Folder. The bar measured again after the stylesheet needs more width than
     * the window was given, and the default button showed as "Collect back...".
     */
    @Test
    void aDialogGrowsToFitItsRemeasuredButtons() throws Exception {
        String collectLabel = "Collect background now...";
        fx(() -> {
            Alert a = new Alert(Alert.AlertType.INFORMATION);
            a.setTitle("QPSC Style Test - Button Room");
            a.setHeaderText("All Angles Converged");
            a.setContentText(
                    "Per-Channel Exposures (ms):\n" + "-".repeat(45) + "\nPositive      3.71    6.21   17.58  Yes");
            a.getDialogPane().lookup(".content.label").setStyle("-fx-font-family: monospace;");
            a.initModality(Modality.NONE);
            a.getButtonTypes().setAll(ButtonType.CLOSE);
            a.getButtonTypes().add(new ButtonType(collectLabel, javafx.scene.control.ButtonBar.ButtonData.OK_DONE));
            a.getButtonTypes().add(new ButtonType("Open Folder", javafx.scene.control.ButtonBar.ButtonData.LEFT));
            a.getDialogPane().applyCss();
            a.getDialogPane().layout();
            a.show();
            opened.add(a.getDialogPane().getScene().getWindow());
            return null;
        });
        String shown = "";
        // The window grows over a few FX events; a slow machine needs more of them.
        for (int i = 0; i < 50 && !collectLabel.equals(shown); i++) {
            flush();
            Thread.sleep(50);
            shown = fx(() -> {
                for (Window w : opened) {
                    if (w instanceof Stage st && "QPSC Style Test - Button Room".equals(st.getTitle())) {
                        javafx.scene.Parent root = st.getScene().getRoot();
                        root.applyCss();
                        root.layout();
                        javafx.scene.control.Button b = (javafx.scene.control.Button) root.lookupAll(".button").stream()
                                .filter(n -> n instanceof javafx.scene.control.Button bb
                                        && collectLabel.equals(bb.getText()))
                                .findFirst()
                                .orElseThrow();
                        return ((javafx.scene.text.Text) b.lookup(".text")).getText();
                    }
                }
                return "not found";
            });
        }
        assertEquals(collectLabel, shown);
    }

    // ------------------------------------------------------------------ live changes

    @Test
    void modalityAndThemeFollowLive() throws Exception {
        fx(() -> {
            Stage s = stage("QPSC Style Test - Live", new VBox(new Label("Live")));
            s.show();
            Parent root = s.getScene().getRoot();
            QpscStyle.setCurrentModalityForRender(LCP);
            assertTrue(root.getStyleClass().contains("qpsc-mod-lcpolscope"));
            assertFalse(root.getStyleClass().contains("qpsc-mod-ppm"));
            ModalityChip chip = (ModalityChip) root.lookup(".q-chip");
            assertEquals("LC-PolScope", chip.nameLabel().getText());
            QpscTheme.set(Theme.DARK);
            assertTrue(root.getStyleClass().contains("qpsc-theme-dark"));
            assertFalse(root.getStyleClass().contains("qpsc-theme-light"));
            return null;
        });
    }

    @Test
    void neutralWindowShowsNoModality() throws Exception {
        fx(() -> {
            Stage s = stage("QPSC Style Test - Neutral", new VBox(new Label("Connection")));
            QpscStyle.markNeutral(s);
            s.show();
            Parent root = s.getScene().getRoot();
            assertTrue(root.getStyleClass().contains("qpsc-mod-none"));
            QpscStyle.setCurrentModalityForRender(LCP);
            assertTrue(root.getStyleClass().contains("qpsc-mod-none"), "a neutral window does not follow");
            assertEquals(
                    "No modality",
                    ((ModalityChip) root.lookup(".q-chip")).nameLabel().getText());
            return null;
        });
    }

    @Test
    void popupFollowsItsOwner() throws Exception {
        fx(() -> {
            Stage ours = stage("QPSC Style Test - Popup Owner", new VBox(new Label("Owner")));
            ours.show();
            ContextMenu menu = new ContextMenu(new MenuItem("Copy"));
            menu.show(ours);
            assertTrue(hasSheet(menu.getScene()));
            assertTrue(menu.getScene().getRoot().getStyleClass().contains(QpscStyle.POPUP_ROOT_CLASS));
            menu.hide();

            Stage theirs = stage("Other Popup Owner", new VBox(new Label("Owner")));
            ForeignWindows.show(theirs);
            ContextMenu other = new ContextMenu(new MenuItem("Copy"));
            ForeignWindows.showMenu(other, theirs);
            assertFalse(hasSheet(other.getScene()));
            other.hide();
            return null;
        });
        flush();
    }
}
