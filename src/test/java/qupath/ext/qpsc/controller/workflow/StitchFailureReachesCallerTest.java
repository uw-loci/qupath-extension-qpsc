package qupath.ext.qpsc.controller.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.SampleSetupResult;

/**
 * A stitch that fails must fail its future. Every caller decides from that future whether the
 * tiles may be deleted or zipped.
 */
class StitchFailureReachesCallerTest {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "stitch-failure-test");
        t.setDaemon(true);
        return t;
    });

    @TempDir
    Path projects;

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

    @AfterAll
    static void stop() {
        EXECUTOR.shutdownNow();
    }

    private CompletableFuture<Void> stitch(String region, List<AngleExposure> angles) {
        return StitchingHelper.performRegionStitching(
                region,
                new SampleSetupResult("Sample", projects.toFile(), "bf", "10x", "camera"),
                "bf_10x_1",
                angles,
                0.5,
                null,
                null,
                EXECUTOR,
                null,
                "Sample",
                projects.toString());
    }

    @Test
    void aSingleStitchWithNoTilesFailsItsFuture() throws Exception {
        Path tiles = Files.createDirectories(projects.resolve("Sample/bf_10x_1/bounds"));
        CompletableFuture<Void> future = stitch("bounds", List.of());
        assertThrows(CompletionException.class, future::join, "a stitch that wrote nothing completed normally");
        assertTrue(Files.isDirectory(tiles));
    }

    @Test
    void anAngleStitchWhereNoAngleStitchedFailsItsFuture() throws Exception {
        Path tiles = Files.createDirectories(projects.resolve("Sample/bf_10x_1/bounds2"));
        Files.createDirectories(tiles.resolve("7.0"));
        Files.createDirectories(tiles.resolve("-7.0"));
        CompletableFuture<Void> future =
                stitch("bounds2", List.of(new AngleExposure(7.0, 10.0), new AngleExposure(-7.0, 10.0)));
        CompletionException e = assertThrows(
                CompletionException.class, future::join, "a stitch where no angle stitched completed normally");
        assertTrue(
                String.valueOf(e.getCause().getMessage()).contains("7.0"),
                e.getCause().getMessage());
    }

    @Test
    void aJobWithAnUnstitchedTargetOrDerivedOutputSaysWhich() {
        assertNull(StitchingHelper.unstitchedText("angle", List.of("7.0", "0.0"), List.of("a.tif", "b.tif"), 2, 2));
        assertEquals(
                "1 of 2 angle(s) did not stitch (0.0)",
                StitchingHelper.unstitchedText(
                        "angle", List.of("7.0", "0.0"), java.util.Arrays.asList("a.tif", null), 0, 0));
        assertEquals(
                "1 of 2 derived output(s) did not stitch",
                StitchingHelper.unstitchedText("channel", List.of("DAPI"), List.of("a.tif"), 2, 1));
    }
}
