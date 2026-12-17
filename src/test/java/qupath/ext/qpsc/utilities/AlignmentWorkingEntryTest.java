package qupath.ext.qpsc.utilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.qpsc.utilities.AffineTransformManager.SavedAlignment;
import qupath.ext.qpsc.utilities.AffineTransformManager.SlideAlignmentResult;
import qupath.ext.qpsc.utilities.AffineTransformManager.WorkingEntry;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.projects.Projects;

/** A per-slide alignment file records the entry it was built on; a file without it loads as before. */
class AlignmentWorkingEntryTest {

    @TempDir
    Path tmp;

    @Test
    void aSavedAlignmentRecordsItsWorkingEntryAndKeepsItWhenTheFileIsRewritten() throws Exception {
        File dir = tmp.resolve("proj").toFile();
        assertTrue(dir.mkdirs());
        Project<BufferedImage> project = Projects.createProject(dir, BufferedImage.class);
        Path image = tmp.resolve("Slide_1.png");
        assertTrue(ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", image.toFile()));
        ProjectImageEntry<BufferedImage> entry;
        try (ImageServer<BufferedImage> server = ImageServers.buildServer(image.toUri())) {
            entry = project.addImage(server.getBuilder());
        }
        entry.setImageName("Slide_1.png (rotated 270) (Camera View)");
        ImageMetadataManager.setRotationDeg(entry, 270);
        entry.getMetadata().put(ImageMetadataManager.LP_BAKED_PARITY_X, "1");

        AffineTransformManager.saveSlideAlignment(
                project,
                "Slide_1",
                "ppm",
                new AffineTransform(2, 0, 0, -2, 100, 200),
                null,
                true,
                false,
                AffineTransformManager.PIXEL_FRAME_MACRO,
                "OBJ",
                "DET",
                null,
                entry);

        WorkingEntry expected = new WorkingEntry(entry.getID(), entry.getImageName(), 270, true, false);
        assertEquals(expected, only(dir).result().getWorkingEntry());

        assertTrue(AffineTransformManager.shiftSlideAlignment(project, "Slide_1", 5, 7));
        SlideAlignmentResult moved = only(dir).result();
        assertEquals(expected, moved.getWorkingEntry(), "a rewrite of the file keeps the record");
        assertEquals(105, moved.getTransform().getTranslateX(), 1e-9);
    }

    @Test
    void aFileFromBeforeTheFieldLoadsAsItDidWithNoEntry() throws Exception {
        File dir = tmp.resolve("old").toFile();
        File alignmentDir = new File(dir, "alignmentFiles");
        assertTrue(alignmentDir.mkdirs());
        Files.writeString(
                alignmentDir.toPath().resolve("Slide_1_Scope_alignment.json"),
                "{\"sampleName\":\"Slide_1\",\"microscope\":\"Scope\",\"modality\":\"ppm\",\"pixelFrame\":\"macro\","
                        + "\"flipMacroX\":true,\"flipMacroY\":false,\"flipFrameVerified\":true,\"objective\":\"OBJ\","
                        + "\"transform\":[2.0,0.0,0.0,-2.0,100.0,200.0]}",
                StandardCharsets.UTF_8);

        SavedAlignment saved = only(dir);

        assertNull(saved.result().getWorkingEntry(), "nothing is inferred for an old file");
        assertEquals("Scope", saved.microscope());
        assertEquals(new AffineTransform(2, 0, 0, -2, 100, 200), saved.result().getTransform());
        assertEquals(Boolean.TRUE, saved.result().getFlipMacroX());
        assertEquals(Boolean.FALSE, saved.result().getFlipMacroY());
        assertTrue(saved.result().isFlipFrameVerified());
        assertEquals(AffineTransformManager.PIXEL_FRAME_MACRO, saved.result().getPixelFrame());
        assertEquals("OBJ", saved.result().getObjective());
    }

    @Test
    void anIncompleteRecordCountsAsNotRecorded() {
        assertNull(WorkingEntry.fromJson(java.util.Map.of("name", "x", "rotationDeg", 270.0)));
        assertNull(WorkingEntry.fromJson("Slide_1"));
        assertNotNull(WorkingEntry.fromJson(
                java.util.Map.of("id", "3", "name", "x", "rotationDeg", 270.0, "flipX", true, "flipY", false)));
    }

    private static SavedAlignment only(File projectDir) {
        List<SavedAlignment> all = AffineTransformManager.listSavedAlignments(projectDir);
        assertEquals(1, all.size(), all.toString());
        return all.get(0);
    }
}
