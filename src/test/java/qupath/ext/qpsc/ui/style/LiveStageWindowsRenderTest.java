package qupath.ext.qpsc.ui.style;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.control.TabPane;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.liveviewer.LiveViewerWindow;
import qupath.ext.qpsc.ui.stagemap.StageMapWindow;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;

/**
 * Renders the real Live Viewer (every Stage Control tab, and the Live / Stop / banner states) and
 * the real Stage Map in QuPath light and dark, at the default size and at 80 % width, and holds
 * them to the kit's audit: no cut, short or overflowing label, body text 4.5:1, large text, icons
 * and edges 3:1. PNGs in build/qpsc-style-renders.
 *
 * <p>The windows are built the way {@code show()} builds them, minus showing them; whatever the
 * machine's microscope configuration preference points at decides what the Camera tab holds.
 */
class LiveStageWindowsRenderTest {

    static final ModalityIdentity BF = new ModalityIdentity("brightfield", "Brightfield", "ion4-md-bulb");

    @BeforeAll
    static void setUp() {
        FxSupport.startToolkit();
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory("brightfield=36:1:suggested"));
        QpscStyle.setCurrentModalityForRender(BF);
    }

    @AfterAll
    static void reset() throws Exception {
        fx(() -> {
            QpscTheme.set(Theme.LIGHT);
            QpscStyle.setCurrentModalityForRender(ModalityIdentity.NONE);
            return null;
        });
    }

    // ------------------------------------------------------------------ building the real windows

    /** A window object and the root its stage was given. */
    record Built(Object window, Region root) {}

    static Built build(Class<?> type) throws Exception {
        Constructor<?> c = type.getDeclaredConstructor();
        c.setAccessible(true);
        Object w = c.newInstance();
        Field f = type.getDeclaredField("stage");
        f.setAccessible(true);
        Stage st = (Stage) f.get(w);
        Parent root = st.getScene().getRoot();
        st.getScene().setRoot(new Group());
        return new Built(w, (Region) root);
    }

    static void call(Object target, String method, Object... args) {
        try {
            for (Method m : target.getClass().getDeclaredMethods()) {
                if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    m.invoke(target, args);
                    return;
                }
            }
            throw new NoSuchMethodException(method);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static Object get(Object target, String field) {
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Live Viewer with the Stage Control tab {@code tab} selected and {@code state} applied. */
    static Region liveViewer(int tab, Consumer<Object> state, java.util.List<Object> made) {
        try {
            Built b = build(LiveViewerWindow.class);
            made.add(b.window());
            for (Node n : b.root().lookupAll(".tab-pane")) {
                ((TabPane) n).getSelectionModel().select(tab);
            }
            state.accept(b.window());
            return b.root();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Live on, an acquisition running (Stop shown), and a part of the microscope not answering. */
    static void busyStates(Object w) {
        call(w, "updateLiveButtonStyle", true);
        Node stop = (Node) get(w, "stopAcquisitionButton");
        stop.setVisible(true);
        stop.setManaged(true);
        call(w, "showStopReady");
        Label banner = (Label) get(w, "hardwareBanner");
        banner.setText("Server connected; Stage not responding since 14:02 (3 failures)");
        banner.setVisible(true);
        banner.setManaged(true);
        // An RGB frame: the RGB Histogram box shows and the readout is at its longest.
        Object hv = get(w, "histogramView");
        Node rgb = (Node) get(hv, "rgbHistogram");
        rgb.setVisible(true);
        rgb.setManaged(true);
        Label mean = (Label) get(hv, "meanLabel");
        mean.setText("Mean: R=255.0  G=255.0  B=255.0  |  Sat: R=100.0%  G=100.0%  B=100.0%");
        Tone.ERR.apply(mean);
    }

    /** A snap fell back to an uncorrected frame, with the longest reason the gate gives. */
    static void snapNotice(Object w) {
        call(
                w,
                "setSnapCorrectionNotice",
                "No background_settings.yml matching modality=Fluorescence_20x, objective=LOCI_OBJECTIVE_OLYMPUS_20X_POL_001,"
                        + " detector=LOCI_DETECTOR_HAMAMATSU_ORCA_FLASH4_001, WB=per_angle.");
    }

    /**
     * The Camera tab's content for {@code modality}, built the way a modality switch builds it
     * but without changing the selected modality (that is a persisted preference).
     */
    static Consumer<Object> cameraFor(String modality) {
        return w -> call(get(w, "stageControlPanel"), "rebuildCameraModContent", modality);
    }

    static void dispose(java.util.List<Object> made) {
        for (Object w : made) {
            try {
                call(w, w instanceof LiveViewerWindow ? "stopAndDispose" : "dispose");
            } catch (RuntimeException ignored) {
                // Best effort: the test JVM ends anyway.
            }
        }
        made.clear();
    }

    // ------------------------------------------------------------------ audit

    /**
     * Text drawn on the Stage Map canvas (slide labels over the macro image). The canvas is data:
     * it paints its own dark ground in both themes, and its labels sit on whatever the macro
     * image shows there, so they are measured separately, not held to the chrome's rules.
     */
    static final java.util.Set<String> CANVAS_TEXT = new java.util.HashSet<>();

    /** The Stage Map canvases built; their text is collected once they have been rendered. */
    static final java.util.List<Node> CANVASES = new java.util.ArrayList<>();

    static boolean onCanvas(String finding) {
        return CANVAS_TEXT.stream().anyMatch(finding::contains);
    }

    @Test
    void liveViewerAndStageMapPassTheAuditInBothThemes() throws Exception {
        Map<String, QpscStyleRenderTest.Result> results = new LinkedHashMap<>();
        java.util.List<Object> made = new java.util.ArrayList<>();
        try {
            for (Theme t : Theme.values()) {
                String th = t.name().toLowerCase(java.util.Locale.ROOT);
                String[] tabs = {"navigate", "saved_points", "camera"};
                for (int i = 0; i < tabs.length; i++) {
                    int tab = i;
                    results.put(
                            "liveviewer_" + tabs[i] + " " + th,
                            QpscStyleRenderTest.render(
                                    "liveviewer_" + tabs[i], s -> liveViewer(tab, w -> {}, made), t, 900, 720));
                }
                for (String mod : new String[] {"Fluorescence", "lcpolscope", "ppm"}) {
                    String name = "liveviewer_camera_" + mod.toLowerCase(java.util.Locale.ROOT);
                    results.put(
                            name + " " + th,
                            QpscStyleRenderTest.render(name, s -> liveViewer(2, cameraFor(mod), made), t, 900, 720));
                }
                results.put(
                        "liveviewer_states " + th,
                        QpscStyleRenderTest.render(
                                "liveviewer_states",
                                s -> liveViewer(0, LiveStageWindowsRenderTest::busyStates, made),
                                t,
                                900,
                                720));
                results.put(
                        "liveviewer_snap_notice " + th,
                        QpscStyleRenderTest.render(
                                "liveviewer_snap_notice",
                                s -> liveViewer(0, LiveStageWindowsRenderTest::snapNotice, made),
                                t,
                                900,
                                720));
                results.put(
                        "stagemap " + th,
                        QpscStyleRenderTest.render(
                                "stagemap",
                                s -> {
                                    try {
                                        Built b = build(StageMapWindow.class);
                                        made.add(b.window());
                                        CANVASES.add((Node) get(b.window(), "canvas"));
                                        return b.root();
                                    } catch (Exception e) {
                                        throw new IllegalStateException(e);
                                    }
                                },
                                t,
                                680,
                                400));
                fx(() -> {
                    dispose(made);
                    return null;
                });
            }
        } finally {
            fx(() -> {
                dispose(made);
                return null;
            });
        }
        fx(() -> {
            for (Node c : CANVASES) {
                for (Node n : c.lookupAll("*")) {
                    if (n instanceof javafx.scene.text.Text txt && txt.getText() != null) {
                        CANVAS_TEXT.add("'" + txt.getText());
                    }
                }
            }
            return null;
        });
        StringBuilder report = new StringBuilder();
        results.forEach((k, r) -> {
            boolean any = r.offenders().stream().anyMatch(o -> !k.startsWith("stagemap") || !onCanvas(o))
                    || r.under().stream().anyMatch(u -> !k.startsWith("stagemap") || !onCanvas(u.toString()));
            if (any) {
                report.append("\n").append(k).append(" (").append(r.png()).append(")");
                r.offenders().stream()
                        .filter(o -> !k.startsWith("stagemap") || !onCanvas(o))
                        .forEach(o -> report.append("\n  ").append(o));
                r.under().stream()
                        .filter(u -> !k.startsWith("stagemap") || !onCanvas(u.toString()))
                        .forEach(u -> report.append("\n  ").append(u));
            }
        });
        assertEquals("", report.toString(), "audit findings");
    }
}
