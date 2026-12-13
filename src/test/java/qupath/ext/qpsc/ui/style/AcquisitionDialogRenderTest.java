package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.geometry.Bounds;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Pane;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;

/**
 * Renders the real Bounded Acquisition and Acquire from Existing Image dialogs (the bundled demo
 * microscope, long sample name and projects folder, the hardest modality color) in QuPath light
 * and dark, at the default 880 x 700 and at 80 % width, with every rail section shown in turn,
 * and holds each render to the style audit: nothing cut, short or overflowing, body text 4.5:1,
 * large text, icons and edges 3:1, and every button of the button bar inside the window. PNGs go
 * to build/qpsc-style-renders/acq_*.png.
 *
 * <p>The test JVM keeps its preferences under build/test-prefs (build.gradle.kts), so setting the
 * microscope config here does not touch the QuPath used by hand.
 */
class AcquisitionDialogRenderTest {

    static final String LONG_SAMPLE = "MH_FNA2_PDAC_patient017_blockB3_section12_rescan";
    static final String LONG_FOLDER = "/data/QPSC_Projects/2026-12_JoVE_collagen_liver_multimodal_comparison";

    /** Height left for the window on a 1366 x 768 screen with a 40 px taskbar and the title bar. */
    static final double SHORT_SCREEN_HEIGHT = 768 - 40 - 32;

    @TempDir
    static Path configDir;

    @BeforeAll
    static void setUp() throws Exception {
        FxSupport.startToolkit();
        // The modality panels, as the extension registers them at start.
        qupath.ext.qpsc.ModalityUis.registerAll();
        for (String f :
                List.of("config_Demo.yml", "resources_LOCI.yml", "autofocus_Demo.yml", "imageprocessing_Demo.yml")) {
            try (InputStream in =
                    MicroscopeConfigManager.class.getResourceAsStream("/qupath/ext/qpsc/templates/demo/" + f)) {
                Files.copy(in, configDir.resolve(f));
            }
        }
        String config = configDir.resolve("config_Demo.yml").toString();
        QPPreferenceDialog.setMicroscopeConfigFileProperty(config);
        MicroscopeConfigManager.getInstance(config).reload(config);
        PersistentPreferences.setLastSampleName(LONG_SAMPLE);
        Field folder = QPPreferenceDialog.class.getDeclaredField("projectsFolderProperty");
        folder.setAccessible(true);
        ((javafx.beans.property.StringProperty) folder.get(null)).set(LONG_FOLDER);
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory(QpscStyleRenderTest.PALETTE));
        fx(() -> {
            QpscStyle.setCurrentModalityForRender(QpscStyleRenderTest.HARD);
            return null;
        });
    }

    @AfterAll
    static void reset() throws Exception {
        fx(() -> {
            QpscTheme.set(Theme.LIGHT);
            QpscStyle.setCurrentModalityForRender(ModalityIdentity.NONE);
            return null;
        });
    }

    /** Builds one of the two dialogs without showing it and returns its builder. */
    static Object newBuilder(boolean bounded) throws Exception {
        if (bounded) {
            Class<?> c =
                    Class.forName("qupath.ext.qpsc.ui.acquisition.UnifiedAcquisitionController$UnifiedDialogBuilder");
            Constructor<?> k = c.getDeclaredConstructor();
            k.setAccessible(true);
            return k.newInstance();
        }
        Class<?> c = Class.forName(
                "qupath.ext.qpsc.ui.acquisition.ExistingImageAcquisitionController$ConsolidatedDialogBuilder");
        Constructor<?> k = c.getDeclaredConstructor(String.class, List.class, boolean.class, boolean.class);
        k.setAccessible(true);
        PathObject annotation = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(0, 0, 5000, 3000, ImagePlane.getDefaultPlane()));
        return k.newInstance(LONG_SAMPLE, new ArrayList<>(List.of(annotation)), false, false);
    }

    static Object field(Object o, String name) throws Exception {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                // the superclass
            }
        }
        throw new NoSuchFieldException(name);
    }

    /** The built dialog's pane, taken out of the dialog's own scene. */
    static DialogPane build(Object builder) throws Exception {
        Method m = builder.getClass().getDeclaredMethod("build");
        m.setAccessible(true);
        Dialog<?> d = (Dialog<?>) m.invoke(builder);
        DialogPane pane = d.getDialogPane();
        Parent parent = pane.getParent();
        if (parent instanceof Pane p) {
            p.getChildren().remove(pane);
        } else if (pane.getScene() != null && pane.getScene().getRoot() == pane) {
            pane.getScene().setRoot(new Group());
        }
        return pane;
    }

    /**
     * The longest real preview values (a PPM time-lapse Z-stack; the demo microscope has no field
     * of view to compute them from), so the pinned tiles and the Summary page are measured full.
     *
     * @param placeholder text for every figure instead, or null for the real values
     */
    static void fillPreview(Object builder, String placeholder) throws Exception {
        String[][] values = {
            {"previewRegionLabel", "12.40 x 9.30 mm"},
            {"previewFOVLabel", "666 x 499 um (LOCI_OBJECTIVE_OLYMPUS_10X_001)"},
            {"previewTileGridLabel", "21 x 21 = 441 tiles (10% overlap)"},
            {"previewAnglesLabel", "4 (ppm modality), Z-planes: 11, Timepoints: 10"},
            {"previewTotalImagesLabel", "194,040"},
            {"previewTimeLabel", "~14.5 hours (based on previous acquisitions)"},
            {"previewCompletionLabel", "Wed Dec 16, 04:30"},
            {"previewStorageLabel", "~758.0 GB"},
            {"previewTilesLabel", "441 tiles x 4 angles x 11 Z-planes x 10 timepoints = 194,040 images"},
            {"previewAnnotationsLabel", "12 regions selected"}
        };
        for (String[] v : values) {
            try {
                ((javafx.scene.control.Label) field(builder, v[0])).setText(placeholder != null ? placeholder : v[1]);
            } catch (NoSuchFieldException absent) {
                // a field only the other dialog has
            }
        }
    }

    /**
     * Real objective and detector items ("name (id)") instead of the demo's short ids: the
     * friendly name and LOCI id of a real scope were wider than the combo.
     */
    @SuppressWarnings("unchecked")
    static void longHardwareNames(Object builder) throws Exception {
        for (String[] v : new String[][] {
            {"objectiveBox", "10x Olympus (LOCI_OBJECTIVE_OLYMPUS_10X_001)"},
            {"detectorBox", "MicroPublisher 6 (LOCI_DETECTOR_TELEDYNE_001)"}
        }) {
            var box = (javafx.scene.control.ComboBox<String>) field(builder, v[0]);
            box.getItems().add(v[1]);
            box.setValue(v[1]);
        }
    }

    /**
     * Shown texts whose boxes cover each other: wrapped values in a flow of tiles overlapped on
     * the Summary page in a real QuPath, which the label rules cannot see.
     */
    static List<String> overlaps(javafx.scene.layout.Region root) {
        List<javafx.scene.control.Labeled> shown = new ArrayList<>();
        for (Node n : root.lookupAll("*")) {
            if (n instanceof javafx.scene.control.Labeled l
                    && l.getText() != null
                    && !l.getText().isBlank()
                    && l.getWidth() > 0
                    && StyleAudit.shown(l)) {
                shown.add(l);
            }
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < shown.size(); i++) {
            for (int j = i + 1; j < shown.size(); j++) {
                var a = shown.get(i);
                var b = shown.get(j);
                if (isAncestor(a, b) || isAncestor(b, a)) {
                    continue;
                }
                Bounds ba = visible(a);
                Bounds bb = visible(b);
                if (ba == null || bb == null) {
                    continue;
                }
                double w = Math.min(ba.getMaxX(), bb.getMaxX()) - Math.max(ba.getMinX(), bb.getMinX());
                double h = Math.min(ba.getMaxY(), bb.getMaxY()) - Math.max(ba.getMinY(), bb.getMinY());
                if (w > 2 && h > 2) {
                    out.add("OVERLAP '" + StyleAudit.take(a.getText(), 30) + "' and '"
                            + StyleAudit.take(b.getText(), 30) + "'");
                }
            }
        }
        return out;
    }

    /** The part of a node's box inside every scroll pane above it; null when none of it shows. */
    static Bounds visible(Node n) {
        Bounds b = n.localToScene(n.getLayoutBounds());
        double x0 = b.getMinX(), y0 = b.getMinY(), x1 = b.getMaxX(), y1 = b.getMaxY();
        for (Node p = n.getParent(); p != null; p = p.getParent()) {
            if (p instanceof javafx.scene.control.ScrollPane) {
                Bounds v = p.localToScene(p.getLayoutBounds());
                x0 = Math.max(x0, v.getMinX());
                y0 = Math.max(y0, v.getMinY());
                x1 = Math.min(x1, v.getMaxX());
                y1 = Math.min(y1, v.getMaxY());
            }
        }
        return x1 - x0 > 0 && y1 - y0 > 0 ? new javafx.geometry.BoundingBox(x0, y0, x1 - x0, y1 - y0) : null;
    }

    static boolean isAncestor(Node a, Node b) {
        for (Node p = b.getParent(); p != null; p = p.getParent()) {
            if (p == a) {
                return true;
            }
        }
        return false;
    }

    /** Renders every rail section of one dialog at one width and returns what the audit found. */
    static List<String> audit(String name, boolean bounded, Theme theme, double w, double h) throws Exception {
        Object builder = fx(() -> newBuilder(bounded));
        DialogPane pane = fx(() -> build(builder));
        // The builder queues its first validation and the preview on the FX thread.
        Thread.sleep(400);
        FxSupport.flush();
        return fx(() -> {
            List<String> out = new ArrayList<>();
            // As AcquisitionRailLayout.size() sets it on a screen this tall. A detached DialogPane
            // shorter than its preferred height collapses to its minimum (its layoutChildren
            // follows the dialog's own scene), which a shown dialog does not do.
            pane.setPrefHeight(h);
            Scene scene = FxSupport.themedScene(pane, theme, w, h);
            Object layout = field(builder, "layout");
            SectionRail rail = (SectionRail) field(layout, "rail");
            @SuppressWarnings("unchecked")
            javafx.scene.control.ComboBox<String> modalityBox =
                    (javafx.scene.control.ComboBox<String>) field(builder, "modalityBox");
            // Every section with the first modality, then the hardware and modality sections with
            // each other modality, whose panels differ.
            List<String[]> shots = new ArrayList<>();
            List<String> modalities = new ArrayList<>(modalityBox.getItems());
            for (SectionRail.Section s : rail.getSections()) {
                shots.add(new String[] {modalities.get(0), s.titleProperty().get()});
            }
            for (String m : modalities.subList(1, modalities.size())) {
                shots.add(new String[] {m, "Hardware Configuration"});
                shots.add(new String[] {m, "Modality-Specific Options"});
                shots.add(new String[] {m, "Z-Stack Options"});
            }
            longHardwareNames(builder);
            for (String[] shot : shots) {
                modalityBox.setValue(shot[0]);
                SectionRail.Section s = rail.getSections().stream()
                        .filter(x -> x.titleProperty().get().equals(shot[1]))
                        .findFirst()
                        .orElseThrow();
                rail.select(s);
                // The preview changes after the section is laid out, as it does a moment after
                // the window opens: a flow that kept its old row heights overlapped its tiles.
                fillPreview(builder, "--");
                FxSupport.settle(pane, w, h);
                fillPreview(builder, null);
                FxSupport.settle(pane, w, h);
                pane.snapshot(null, null);
                FxSupport.settle(pane, w, h);
                WritableImage img = FxSupport.snapshot(pane);
                String section = s.titleProperty().get();
                String tag = name + "_" + shot[0].toLowerCase(Locale.ROOT).replaceAll("[^a-z]+", "-") + "_"
                        + section.toLowerCase(Locale.ROOT).replaceAll("[^a-z]+", "-") + "_"
                        + theme.name().toLowerCase(Locale.ROOT) + "_" + (int) w + "x" + (int) h;
                FxSupport.writePng(img, FxSupport.renderDir().resolve(tag + ".png"));
                for (String f : StyleAudit.scan(pane, w)) {
                    out.add(tag + ": " + f);
                }
                for (String f : overlaps(pane)) {
                    out.add(tag + ": " + f);
                }
                for (StyleAudit.Finding f : StyleAudit.measure(pane, img)) {
                    if (f.under()) {
                        out.add(tag + ": " + f);
                    }
                }
                for (ButtonType t : pane.getButtonTypes()) {
                    Node b = pane.lookupButton(t);
                    Bounds bb = b.localToScene(b.getBoundsInLocal());
                    if (bb.getMaxY() > h + 0.5 || bb.getMaxX() > w + 0.5 || bb.getHeight() < 1) {
                        out.add(tag + ": BUTTON '" + t.getText() + "' outside the window at " + bb);
                    }
                }
            }
            scene.setRoot(new Group());
            return out;
        });
    }

    static List<String> auditBothThemes(String name, boolean bounded) throws Exception {
        List<String> all = new ArrayList<>();
        for (Theme t : Theme.values()) {
            all.addAll(audit(name, bounded, t, 880, 700));
            all.addAll(audit(name, bounded, t, Math.floor(880 * 0.8), 700));
        }
        all.addAll(audit(name, bounded, Theme.LIGHT, 880, SHORT_SCREEN_HEIGHT));
        return all;
    }

    @Test
    void boundedAcquisitionPassesTheAudit() throws Exception {
        assertEquals("", String.join("\n", auditBothThemes("acq_bounded", true)));
    }

    @Test
    void existingImageAcquisitionPassesTheAudit() throws Exception {
        assertEquals("", String.join("\n", auditBothThemes("acq_existing", false)));
    }
}
