package qupath.ext.qpsc.controller.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** A chain step's tiles are cleaned up only when its stitch succeeded. */
class ChainStitchFailureKeepsTilesTest {

    @Test
    void aFailedStitchFutureIsReportedWithItsReason() {
        assertEquals(
                "no tiles", ChainStitcher.await(CompletableFuture.failedFuture(new IOException("no tiles")), "step"));
        assertNull(ChainStitcher.await(CompletableFuture.completedFuture(null), "step"));
    }

    @Test
    void aFailureWithoutAMessageIsStillAFailure() {
        assertNotNull(ChainStitcher.await(CompletableFuture.failedFuture(new CancellationException()), "step"));
        assertNotNull(ChainStitcher.await(CompletableFuture.failedFuture(new IllegalStateException()), "step"));
    }

    @Test
    void tilesAreCleanedUpOnlyAfterAStitch() {
        AtomicBoolean cleaned = new AtomicBoolean();
        assertNull(WorkflowChainRunner.stitchThenCleanUp(() -> null, () -> cleaned.set(true), 1));
        assertTrue(cleaned.get(), "a stitched step's tiles follow the tile handling setting");

        cleaned.set(false);
        assertEquals("no tiles", WorkflowChainRunner.stitchThenCleanUp(() -> "no tiles", () -> cleaned.set(true), 1));
        assertFalse(cleaned.get(), "a failed stitch must keep its tiles");
    }

    @Test
    void aStitcherThatThrowsWithoutAMessageKeepsTheTiles() {
        AtomicBoolean cleaned = new AtomicBoolean();
        String error = WorkflowChainRunner.stitchThenCleanUp(
                () -> {
                    throw new CancellationException();
                },
                () -> cleaned.set(true),
                1);
        assertNotNull(error, "a stitcher that threw is a failure");
        assertFalse(cleaned.get(), "a stitcher that threw must keep its tiles");
    }
}
