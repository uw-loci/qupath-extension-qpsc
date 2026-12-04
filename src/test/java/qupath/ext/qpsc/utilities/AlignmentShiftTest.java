package qupath.ext.qpsc.utilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.lib.projects.Project;
import qupath.lib.projects.Projects;

/** One click on the Stage Map moves the scanner preset, and optionally the slide's own alignment. */
class AlignmentShiftTest {

    @TempDir
    Path tmp;

    @Test
    void movingAPresetMovesEveryMacroPixelAndTheAnchorByTheSameAmountAndKeepsABackup() throws Exception {
        AffineTransformManager mgr = new AffineTransformManager(tmp.toString());
        AffineTransform t = new AffineTransform(81.0, 0, 0, -81.0, -20000, 15000);
        mgr.savePreset(new AffineTransformManager.TransformPreset(
                "Ocus40_to_LCPolScope",
                "LCPolScope",
                "Ocus40",
                t,
                "made by hand",
                null,
                1.0,
                0.0,
                false,
                true,
                "Ocus40",
                300.0,
                120.0,
                4300.0,
                5280.0,
                900,
                300,
                81.0));

        mgr.shiftPreset("Ocus40_to_LCPolScope", 30300.0, -250.0, "Stage Map click");

        AffineTransformManager reloaded = new AffineTransformManager(tmp.toString());
        var moved = reloaded.getTransform("Ocus40_to_LCPolScope");
        double[] before = {300, 120};
        double[] after = new double[2];
        t.transform(before, 0, after, 0, 1);
        double[] now = new double[2];
        moved.getTransform().transform(before, 0, now, 0, 1);
        assertEquals(after[0] + 30300.0, now[0], 1e-6);
        assertEquals(after[1] - 250.0, now[1], 1e-6);
        assertEquals(81.0, moved.getTransform().getScaleX(), 1e-12);
        assertEquals(4300.0 + 30300.0, moved.getStageAnchorX(), 1e-9);
        assertEquals(5280.0 - 250.0, moved.getStageAnchorY(), 1e-9);
        assertEquals(Boolean.TRUE, moved.getFlipMacroY());
        assertTrue(
                moved.getNotes().startsWith("made by hand") && moved.getNotes().endsWith("Stage Map click"));
        try (var files = Files.list(tmp)) {
            assertEquals(
                    1,
                    files.filter(p -> p.getFileName().toString().contains(".before-shift-"))
                            .count());
        }
    }

    @Test
    void movingASlideAlignmentMovesItsTransformCentreAndFocusPointsAndDropsTheSurface() throws Exception {
        File dir = tmp.resolve("proj").toFile();
        assertTrue(dir.mkdirs());
        Project<BufferedImage> project = Projects.createProject(dir, BufferedImage.class);
        Path alignments = Files.createDirectories(dir.toPath().resolve("alignmentFiles"));
        Files.writeString(
                alignments.resolve("S1_alignment.json"),
                "{\"sampleName\":\"S1\",\"transform\":[0.25,0,0,0.25,-8000,-12000],"
                        + "\"slideCentreStageUm\":[6200,-3300],"
                        + "\"focusPoints\":{\"objective\":\"10x\",\"points\":[[100,200,-25.5]]},"
                        + "\"focusSurface\":{\"a\":0.001}}");

        assertTrue(AffineTransformManager.shiftSlideAlignment(project, "S1", 1000, -50));

        String json = Files.readString(alignments.resolve("S1_alignment.json"));
        var data = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        var t = data.getAsJsonArray("transform");
        assertEquals(0.25, t.get(0).getAsDouble(), 1e-12);
        assertEquals(-7000, t.get(4).getAsDouble(), 1e-9);
        assertEquals(-12050, t.get(5).getAsDouble(), 1e-9);
        var centre = data.getAsJsonArray("slideCentreStageUm");
        assertEquals(7200, centre.get(0).getAsDouble(), 1e-9);
        assertEquals(-3350, centre.get(1).getAsDouble(), 1e-9);
        assertTrue(json.contains("1100.0") && json.contains("150.0") && json.contains("-25.5"), json);
        assertFalse(json.contains("focusSurface"), json);
        assertFalse(AffineTransformManager.shiftSlideAlignment(project, "nobody", 1, 1));
    }
}
