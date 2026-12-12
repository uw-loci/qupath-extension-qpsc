package qupath.ext.qpsc.ui.acquisition;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.ui.style.SectionRail;

/**
 * The rail of the acquisition dialogs says what each section needs. A Z-stack or time-lapse left
 * switched on must show without opening its section: a time-lapse left on over a whole slide on
 * 2026-11-13 took 17 hours. The collapsed TitledPanes showed it with a blue title bar; the rail
 * shows "On".
 */
class AcquisitionRailLayoutTest {

    @BeforeAll
    static void startToolkit() {
        try {
            CountDownLatch started = new CountDownLatch(1);
            Platform.startup(started::countDown);
            Assumptions.assumeTrue(started.await(10, TimeUnit.SECONDS), "JavaFX toolkit did not start");
        } catch (IllegalStateException alreadyRunning) {
            // Another test in this JVM started it.
        } catch (UnsupportedOperationException | InterruptedException noDisplay) {
            Assumptions.abort("No JavaFX toolkit available: " + noDisplay);
        }
    }

    private static <T> T onFx(Callable<T> work) throws Exception {
        AtomicReference<T> out = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                out.set(work.call());
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        return out.get();
    }

    private record Fixture(
            AcquisitionRailLayout layout,
            AcquisitionRailLayout.Entry project,
            AcquisitionRailLayout.Entry timeLapse,
            AcquisitionRailLayout.Entry refinement,
            AcquisitionRailLayout.Entry modality,
            CheckBox timeLapseOn) {}

    private static Fixture fixture() {
        AcquisitionRailLayout layout = new AcquisitionRailLayout(new Dialog<>(), "Bounded Acquisition", "sub", null);
        var project = layout.addSection(
                "Project & Sample",
                "ion4-md-folder",
                new VBox(new Label("Sample Name:")),
                AcquisitionRailLayout.Kind.REQUIRED,
                "sampleName");
        project.summary = () -> "sample01, new project in /data";
        CheckBox on = new CheckBox("Enable time-lapse acquisition");
        var timeLapse = layout.addSection(
                "Time-Lapse Options", "ion4-md-time", new VBox(on), AcquisitionRailLayout.Kind.OPTIONAL);
        timeLapse.on = on::isSelected;
        timeLapse.summary = () -> on.isSelected() ? "10 timepoints" : "Off";
        boolean[] manual = {true};
        var refinement =
                layout.addSection("Refinement", "ion4-md-git-compare", new VBox(), AcquisitionRailLayout.Kind.REQUIRED);
        refinement.notApplicable = () -> manual[0] ? "Not used" : null;
        var modality = layout.addSection(
                "Modality-Specific Options", "ion4-md-options", new VBox(), AcquisitionRailLayout.Kind.REQUIRED);
        modality.notApplicable = () -> "";
        layout.addSummarySection();
        return new Fixture(layout, project, timeLapse, refinement, modality, on);
    }

    /** The text of the state label inside a rail item (hidden ones count as empty). */
    private static String railWords(AcquisitionRailLayout layout, String title) {
        for (Node item : layout.rail.lookupAll(".q-rail-item")) {
            boolean match = false;
            String words = "";
            for (Node n : ((javafx.scene.Parent) item).getChildrenUnmodifiable()) {
                if (n instanceof Labeled l && title.equals(l.getText())) {
                    match = true;
                }
                if (n.getStyleClass().contains("q-rail-state") && n.isVisible() && n instanceof Labeled l) {
                    words = l.getText();
                }
            }
            if (match) {
                return words;
            }
        }
        throw new AssertionError("no rail item " + title);
    }

    @Test
    void aTimeLapseSwitchedOnSaysOnInTheRail() throws Exception {
        String[] words = onFx(() -> {
            Fixture f = fixture();
            f.layout().refresh(Map.of());
            String off = railWords(f.layout(), "Time-Lapse Options");
            f.timeLapseOn().setSelected(true);
            f.layout().refresh(Map.of());
            String on = railWords(f.layout(), "Time-Lapse Options");
            return new String[] {
                off, on, f.timeLapse().section.stateProperty().get().name()
            };
        });
        assertEquals("Off", words[0]);
        assertEquals("On", words[1]);
        assertEquals("NONE", words[2], "On is words, not a check mark");
    }

    @Test
    void aSectionWithAnErrorIsMarkedAndTheErrorOpensIt() throws Exception {
        Object[] r = onFx(() -> {
            Fixture f = fixture();
            Map<String, String> errors = new LinkedHashMap<>();
            errors.put("sampleName", "Sample name is empty");
            f.layout().refresh(errors);
            SectionRail.State marked = f.project().section.stateProperty().get();
            String words = railWords(f.layout(), "Project & Sample");
            f.layout().select(f.timeLapse());
            AcquisitionRailLayout.Entry owner = f.layout().entryForError("sampleName");
            f.layout().select(owner);
            boolean shown = f.layout().rail.selectedProperty().get() == f.project().section;
            f.layout().refresh(Map.of());
            return new Object[] {
                marked, words, shown, f.project().section.stateProperty().get()
            };
        });
        assertEquals(SectionRail.State.ATTENTION, r[0]);
        assertEquals("Fix", r[1]);
        assertEquals(true, r[2], "the error's section opens");
        assertEquals(SectionRail.State.DONE, r[3], "a complete section gets its check mark back");
    }

    @Test
    void aSectionThatDoesNotApplySaysSoOrShowsNothing() throws Exception {
        Object[] r = onFx(() -> {
            Fixture f = fixture();
            f.layout().refresh(Map.of());
            return new Object[] {
                railWords(f.layout(), "Refinement"),
                f.refinement().section.stateProperty().get(),
                f.modality().section.stateProperty().get()
            };
        });
        assertEquals("Not used", r[0]);
        assertEquals(SectionRail.State.OFF, r[1]);
        assertEquals(SectionRail.State.NONE, r[2], "no check mark for a modality without options");
    }

    @Test
    void theSummaryListsEverySectionsKeyValue() throws Exception {
        List<String> lines = onFx(() -> {
            Fixture f = fixture();
            f.timeLapseOn().setSelected(true);
            var summary = f.layout().entries().get(f.layout().entries().size() - 1);
            f.layout().select(summary);
            f.layout().refresh(Map.of());
            VBox card = (VBox) summary.section.getContent();
            return card.lookupAll("*").stream()
                    .filter(n -> n instanceof Labeled)
                    .map(n -> ((Labeled) n).getText())
                    .toList();
        });
        assertTrue(lines.contains("Project & Sample"), lines.toString());
        assertTrue(lines.contains("sample01, new project in /data"), lines.toString());
        assertTrue(lines.contains("10 timepoints"), lines.toString());
    }

    @Test
    void longChoicesWrapAndShortLabelsKeepTheirWidth() throws Exception {
        Object[] r = onFx(() -> {
            CheckBox longBox = new CheckBox("Sample is already in focus (skip initial focus search)");
            Label label = new Label("Center X (um):");
            Hyperlink link = new Hyperlink("Quick Start Guide");
            AcquisitionRailLayout.keepLabelsWhole(new VBox(longBox, label, link));
            return new Object[] {longBox.isWrapText(), label.getMinWidth(), link.getMinWidth()};
        });
        assertEquals(true, r[0]);
        assertEquals(javafx.scene.layout.Region.USE_PREF_SIZE, (double) r[1]);
        assertEquals(javafx.scene.layout.Region.USE_PREF_SIZE, (double) r[2]);
    }
}
