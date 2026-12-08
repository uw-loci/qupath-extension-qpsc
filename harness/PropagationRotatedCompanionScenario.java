import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TextArea;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import qupath.ext.qpsc.controller.ForwardPropagationWorkflow;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.ui.alignment.PropagationManagerDialog;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.RotatedImageServer;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.projects.Projects;
import qupath.lib.regions.ImagePlane;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.ROIs;

/**
 * Real-QuPath scenario: the Propagation Manager dialog, driven by its own buttons, between an
 * unrotated base and a sub-image acquired from its "(rotated 270) (Camera View)" companion.
 *
 * <p>The base is 400 x 300; the companion is the base turned 270 degrees and mirrored on both
 * axes, so base (x, y) is companion (300 - y, x). The sub-image is the companion's rectangle
 * (60, 150, 120 x 90) enlarged twice, and two tile detections on the companion cover that
 * rectangle. Forward must put a base annotation centered on (180.25, 189.75) at sub-image
 * (100.5, 60.5); Back must put a sub-image annotation centered on (24, 34) at base (167, 228)
 * and at companion (72, 167).
 *
 * <p>Usage: tools/qp-harness/bin/qp-gui harness/PropagationRotatedCompanionScenario.java . WORKDIR
 */
public final class PropagationRotatedCompanionScenario {

    private static final int BASE_W = 400, BASE_H = 300;
    private static final int RX = 60, RY = 150, RW = 120, RH = 90, SCALE = 2;
    private static int failures;

    private static void check(boolean ok, String what) {
        if (!ok) failures++;
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + what);
    }

    private static <T> T onFx(Callable<T> c) throws Exception {
        FutureTask<T> task = new FutureTask<>(c);
        Platform.runLater(task);
        return task.get();
    }

    private static Stage dialog() {
        for (Window w : Window.getWindows()) {
            if (w instanceof Stage s && s.isShowing() && "Propagation Manager".equals(s.getTitle())) return s;
        }
        return null;
    }

    private static <T extends Node> T find(Stage stage, Class<T> type, String textStart) {
        for (Node n : stage.getScene().getRoot().lookupAll("*")) {
            if (!type.isInstance(n)) continue;
            String text = n instanceof javafx.scene.control.Labeled l ? l.getText() : "";
            if (textStart == null || (text != null && text.startsWith(textStart))) return type.cast(n);
        }
        return null;
    }

    /** Presses Select all and Propagate, then waits for the worker's closing line. */
    private static String propagate(boolean back) throws Exception {
        Stage stage = onFx(PropagationRotatedCompanionScenario::dialog);
        if (stage == null) throw new IllegalStateException("Propagation Manager is not showing");
        onFx(() -> {
            if (back) find(stage, RadioButton.class, "Back").fire();
            find(stage, Button.class, "Select all").fire();
            return null;
        });
        Thread.sleep(500);
        TextArea results = onFx(() -> find(stage, TextArea.class, null));
        int before = onFx(() -> results.getText().length());
        onFx(() -> {
            find(stage, Button.class, "Propagate").fire();
            return null;
        });
        for (int i = 0; i < 120; i++) {
            Thread.sleep(250);
            String text = onFx(results::getText).substring(before);
            if (text.contains("=== Done")) return text;
            List<String> alerts = onFx(() -> Window.getWindows().stream()
                    .filter(w -> w instanceof Stage s && s.isShowing() && s != stage && s.getTitle() != null)
                    .map(w -> ((Stage) w).getTitle())
                    .toList());
            if (alerts.stream().anyMatch(t -> !t.isEmpty() && !t.startsWith("QuPath"))) {
                throw new IllegalStateException("A dialog is blocking the run: " + alerts);
            }
        }
        throw new IllegalStateException("Propagation did not finish. Results so far:\n" + onFx(results::getText));
    }

    private static PathObject named(ProjectImageEntry<BufferedImage> entry, String name) throws Exception {
        for (PathObject o : entry.readImageData().getHierarchy().getAnnotationObjects()) {
            if (name.equals(o.getName())) return o;
        }
        return null;
    }

    private static boolean centeredAt(PathObject o, double x, double y) {
        return o != null
                && Math.abs(o.getROI().getCentroidX() - x) < 0.01
                && Math.abs(o.getROI().getCentroidY() - y) < 0.01;
    }

    private static String where(PathObject o) {
        return o == null
                ? "missing"
                : String.format("(%.2f, %.2f)", o.getROI().getCentroidX(), o.getROI().getCentroidY());
    }

    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(work);
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(180_000);
            } catch (InterruptedException e) {
                return;
            }
            System.out.println("[FAIL] scenario timed out");
            Runtime.getRuntime().halt(3);
        });
        watchdog.setDaemon(true);
        watchdog.start();

        Platform.startup(() -> {});
        QuPathGUI gui = onFx(QuPathGUI::createHiddenInstance);

        Path projectDir = Files.createDirectories(work.resolve("project-" + System.nanoTime()));
        Project<BufferedImage> project = Projects.createProject(projectDir.toFile(), BufferedImage.class);

        BufferedImage baseImage = new BufferedImage(BASE_W, BASE_H, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < BASE_H; y++) {
            for (int x = 0; x < BASE_W; x++) baseImage.setRGB(x, y, ((x & 0xFF) << 16) | ((y & 0xFF) << 8) | (x >> 8));
        }
        Path baseFile = projectDir.resolve("Slide_1.png");
        ImageIO.write(baseImage, "png", baseFile.toFile());
        ProjectImageEntry<BufferedImage> base;
        try (ImageServer<BufferedImage> server = ImageServers.buildServer(baseFile.toUri())) {
            base = project.addImage(server.getBuilder());
        }
        base.setImageName("Slide_1.png");

        ProjectImageEntry<BufferedImage> companion = QPProjectFunctions.createRotatedFlippedDuplicate(
                project, base, RotatedImageServer.Rotation.ROTATE_270, true, true, "Slide_1");
        companion.getMetadata().put(ImageMetadataManager.LP_BAKED_PARITY_X, "1");
        companion.getMetadata().put(ImageMetadataManager.LP_BAKED_PARITY_Y, "1");
        ImageMetadataManager.setCameraView(companion, true);

        BufferedImage crop;
        ImageServer<BufferedImage> companionServer = companion.readImageData().getServer();
        try {
            crop = companionServer.readRegion(
                    RegionRequest.createInstance(companionServer.getPath(), 1.0, RX, RY, RW, RH));
        } finally {
            QPProjectFunctions.closeServerChain(companionServer);
        }
        BufferedImage subImage = new BufferedImage(RW * SCALE, RH * SCALE, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < RH * SCALE; y++) {
            for (int x = 0; x < RW * SCALE; x++) subImage.setRGB(x, y, crop.getRGB(x / SCALE, y / SCALE));
        }
        Path subFile = projectDir.resolve("Slide_1_pos1.png");
        ImageIO.write(subImage, "png", subFile.toFile());
        ProjectImageEntry<BufferedImage> sub;
        try (ImageServer<BufferedImage> server = ImageServers.buildServer(subFile.toUri())) {
            sub = project.addImage(server.getBuilder());
        }
        sub.setImageName("Slide_1_pos1.png");
        sub.getMetadata().put(ImageMetadataManager.BASE_IMAGE, "Slide_1");
        sub.getMetadata().put(ImageMetadataManager.ORIGINAL_IMAGE_ID, companion.getID());
        sub.getMetadata().put(ImageMetadataManager.ANNOTATION_NAME, "pos1");

        PathObject left = PathObjects.createDetectionObject(
                ROIs.createRectangleROI(RX, RY, RW / 2.0, RH, ImagePlane.getDefaultPlane()));
        left.setName("0_pos1");
        left.getMeasurements().put("TileNumber", 0.0);
        PathObject right = PathObjects.createDetectionObject(
                ROIs.createRectangleROI(RX + RW / 2.0, RY, RW / 2.0, RH, ImagePlane.getDefaultPlane()));
        right.setName("1_pos1");
        right.getMeasurements().put("TileNumber", 1.0);
        ImageData<BufferedImage> companionData = companion.readImageData();
        companionData.getHierarchy().addObjects(List.of(left, right));
        companion.saveImageData(companionData);

        PathObject forwardMarker = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(180.25 - 2, 189.75 - 2, 4, 4, ImagePlane.getDefaultPlane()));
        forwardMarker.setName("forward-marker");
        ImageData<BufferedImage> baseData = base.readImageData();
        baseData.getHierarchy().addObject(forwardMarker);
        base.saveImageData(baseData);

        PathObject backMarker =
                PathObjects.createAnnotationObject(ROIs.createRectangleROI(20, 30, 8, 8, ImagePlane.getDefaultPlane()));
        backMarker.setName("back-marker");
        ImageData<BufferedImage> subData = sub.readImageData();
        subData.getHierarchy().addObject(backMarker);
        sub.saveImageData(subData);
        project.syncChanges();

        onFx(() -> {
            gui.setProject(project);
            return null;
        });

        // ---- Forward ----
        onFx(() -> {
            PropagationManagerDialog.show(gui, ForwardPropagationWorkflow.Direction.FORWARD);
            return null;
        });
        Thread.sleep(1500);
        String forward = propagate(false);
        System.out.println(forward);
        check(forward.contains("placed from tile detections"), "Forward: results name the tile detections as the source");
        PathObject onSub = named(sub, "forward-marker");
        check(
                centeredAt(onSub, 100.5, 60.5),
                "Forward: base annotation at (180.25, 189.75) lands at sub-image (100.5, 60.5); got " + where(onSub));
        check(
                270 == ImageMetadataManager.getSourceRoiRotationDeg(sub),
                "Forward: the source rectangle is recorded with the companion's 270 degree turn");

        // ---- Back ----
        String back = propagate(true);
        System.out.println(back);
        PathObject onBase = named(base, "back-marker");
        check(
                centeredAt(onBase, 167, 228),
                "Back: sub-image annotation at (24, 34) lands at base (167, 228); got " + where(onBase));
        PathObject onCompanion = named(companion, "back-marker");
        check(
                centeredAt(onCompanion, 72, 167),
                "Back: the copy on the rotated companion lands at (72, 167); got " + where(onCompanion));

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
