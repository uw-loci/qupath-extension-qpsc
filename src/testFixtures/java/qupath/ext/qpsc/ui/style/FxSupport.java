package qupath.ext.qpsc.ui.style;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.Assumptions;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;
import qupath.lib.gui.QuPathGUI;

/**
 * JavaFX plumbing for the style tests: toolkit, FX-thread calls, QuPath themes, PNGs. A test
 * fixture (src/testFixtures), usable from any package and from extensions built on QPSC.
 */
public final class FxSupport {

    private FxSupport() {}

    public static void startToolkit() {
        try {
            CountDownLatch started = new CountDownLatch(1);
            Platform.startup(started::countDown);
            Assumptions.assumeTrue(started.await(10, TimeUnit.SECONDS), "JavaFX toolkit did not start");
        } catch (IllegalStateException alreadyRunning) {
            // Started by another test in this JVM.
        } catch (UnsupportedOperationException | InterruptedException noDisplay) {
            Assumptions.abort("No JavaFX toolkit available: " + noDisplay);
        }
        Platform.setImplicitExit(false);
    }

    /** Runs on the FX thread and returns the result; rethrows what it threw. */
    public static <T> T fx(Callable<T> c) throws Exception {
        AtomicReference<T> out = new AtomicReference<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                out.set(c.call());
            } catch (Throwable t) {
                err.set(t);
            } finally {
                done.countDown();
            }
        });
        if (!done.await(30, TimeUnit.SECONDS)) {
            throw new AssertionError("FX call timed out");
        }
        if (err.get() instanceof Exception e) {
            throw e;
        }
        if (err.get() != null) {
            throw new AssertionError(err.get());
        }
        return out.get();
    }

    /** Lets queued runLater work (the styler's follow-ups) run. */
    public static void flush() throws Exception {
        fx(() -> null);
        fx(() -> null);
    }

    /**
     * A scene with QuPath's own main.css (plus dark.css for the dark theme), the QPSC sheets and
     * the root classes, the way a real QPSC window ends up.
     */
    public static Scene themedScene(Parent root, Theme theme, double w, double h) {
        QpscTheme.set(theme);
        Scene s = new Scene(root, w, h);
        s.getStylesheets().add(QuPathGUI.class.getResource("/css/main.css").toExternalForm());
        if (theme == Theme.DARK) {
            s.getStylesheets().add(QuPathGUI.class.getResource("/css/dark.css").toExternalForm());
            // In QuPath dark.css is a user-agent sheet on top of Modena; as an author sheet its .root
            // block is what defines -fx-background here, so nothing else changes.
        }
        QpscStyle.apply(s, null);
        return s;
    }

    public static void settle(Region root, double w, double h) {
        for (int i = 0; i < 4; i++) {
            root.resize(w, h);
            root.applyCss();
            root.layout();
        }
    }

    /** Where render PNGs go: build/qpsc-style-renders, or QPSC_STYLE_RENDERS when set. */
    public static Path renderDir() throws Exception {
        String env = System.getenv("QPSC_STYLE_RENDERS");
        Path dir = env != null ? Path.of(env) : Path.of("build", "qpsc-style-renders");
        Files.createDirectories(dir);
        return dir;
    }

    public static WritableImage snapshot(Region root) {
        SnapshotParameters p = new SnapshotParameters();
        return root.snapshot(p, null);
    }

    public static void writePng(WritableImage img, Path file) throws Exception {
        int w = (int) img.getWidth();
        int h = (int) img.getHeight();
        var buffered = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var reader = img.getPixelReader();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                buffered.setRGB(x, y, reader.getArgb(x, y));
            }
        }
        javax.imageio.ImageIO.write(buffered, "png", new File(file.toString()));
    }
}
