package qupath.ext.qpsc.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

/**
 * A modality that throws while resolving its angles must fail the returned future. Thrown
 * straight out, the exception was lost inside a dialog callback and the run stopped with no
 * message (OWS3 brightfield with no background for the hardware, 2026-12-10).
 */
class AngleResolutionFailureTest {

    @Test
    void anExceptionFromTheModalityFailsTheFuture() {
        CompletableFuture<List<String>> future = AngleResolutionService.asFuture(() -> {
            throw new IllegalStateException("no background for this hardware");
        });

        assertTrue(future.isCompletedExceptionally());
        CompletionException thrown = assertThrows(CompletionException.class, future::join);
        assertEquals("no background for this hardware", thrown.getCause().getMessage());
    }

    @Test
    void aResultIsPassedThrough() {
        assertEquals(
                List.of("a"),
                AngleResolutionService.asFuture(() -> CompletableFuture.completedFuture(List.of("a")))
                        .join());
    }
}
