package qupath.ext.qpsc.controller.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.qpsc.ui.WindowPlacement;

/**
 * Tiles are not deleted without asking when the server left a note that the run's derived images
 * were not computed. LC-PolScope 2026-12-05: the server said the raw states were kept "so this
 * run can be reconstructed offline" and cleanup deleted them eight minutes later.
 */
class KeepUnreconstructedTilesTest {

    private static Path runWithNote(Path tmp) throws Exception {
        Path region = Files.createDirectories(tmp.resolve("lcpolscope_20x_1").resolve("bounds"));
        Files.writeString(
                region.resolve(TileCleanupHelper.RECONSTRUCTION_NOT_RUN_FILE),
                "Retardance and orientation were not computed for this run.\nReason: Tile 0.tif is missing state"
                        + " image(s)\n");
        return region.getParent();
    }

    @Test
    void theOperatorIsAskedBeforeDeletionAndTheAnswerDecides(@TempDir Path tmp) throws Exception {
        Path run = runWithNote(tmp);
        List<List<String>> asked = new ArrayList<>();
        BiPredicate<File, List<String>> keep = (dir, reasons) -> {
            asked.add(reasons);
            return true;
        };
        assertTrue(TileCleanupHelper.operatorKeepsUnreconstructedTiles("Delete", false, run.toFile(), keep));
        assertEquals(List.of(List.of("bounds: Tile 0.tif is missing state image(s)")), asked);

        assertFalse(TileCleanupHelper.operatorKeepsUnreconstructedTiles(
                "Delete", false, run.toFile(), (dir, reasons) -> false));
    }

    @Test
    void nothingIsAskedWithoutANoteOrWhenTilesAreNotBeingDeleted(@TempDir Path tmp) throws Exception {
        BiPredicate<File, List<String>> never = (dir, reasons) -> {
            throw new AssertionError("must not ask");
        };
        Path plain =
                Files.createDirectories(tmp.resolve("plain").resolve("bounds")).getParent();
        assertFalse(TileCleanupHelper.operatorKeepsUnreconstructedTiles("Delete", false, plain.toFile(), never));
        Path run = runWithNote(tmp);
        assertFalse(TileCleanupHelper.operatorKeepsUnreconstructedTiles("Keep", false, run.toFile(), never));
        assertFalse(TileCleanupHelper.operatorKeepsUnreconstructedTiles("Zip", false, run.toFile(), never));
        assertFalse(
                TileCleanupHelper.operatorKeepsUnreconstructedTiles("Delete", true, run.toFile(), never),
                "the error and cancel path: the operator already chose");
    }

    @Test
    void thePromptIsPlacedClearOfOtherAlwaysOnTopWindows() {
        Rectangle2D screen = new Rectangle2D(0, 0, 1920, 1080);
        // Nothing in the way: centered.
        double[] at = WindowPlacement.freeSpot(520, 240, screen, List.of());
        assertEquals(700, at[0], 0.5);
        assertEquals(420, at[1], 0.5);
        // A Live Viewer over the center and a Stage Map over the top-left quarter.
        List<Rectangle2D> busy = List.of(new Rectangle2D(500, 250, 900, 600), new Rectangle2D(0, 0, 640, 500));
        at = WindowPlacement.freeSpot(520, 240, screen, busy);
        Rectangle2D placed = new Rectangle2D(at[0], at[1], 520, 240);
        for (Rectangle2D o : busy) {
            assertFalse(placed.intersects(o), "overlaps " + o);
        }
        assertTrue(screen.contains(placed));
        // No free spot: still on screen.
        at = WindowPlacement.freeSpot(520, 240, screen, List.of(screen));
        assertTrue(screen.contains(new Rectangle2D(at[0], at[1], 520, 240)));
    }
}
