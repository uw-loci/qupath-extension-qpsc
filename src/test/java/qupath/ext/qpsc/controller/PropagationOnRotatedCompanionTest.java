package qupath.ext.qpsc.controller;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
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
 * Propagation between an unrotated base and a sub-image acquired from its
 * "(rotated 270) (Camera View)" companion, in a real project.
 *
 * <p>Every base pixel has a unique color and the sub-image is cut from the companion's own
 * pixels, so "the object landed on the same tissue" is checked by comparing colors, not by
 * repeating the transform under test.
 */
class PropagationOnRotatedCompanionTest {

    private static final int BASE_W = 400;
    private static final int BASE_H = 300;
    /** Where the sub-image's tiles sit on the companion, in companion pixels. */
    private static final int RX = 60, RY = 150, RW = 120, RH = 90;

    private static final int SCALE = 2;

    @TempDir
    Path tmp;

    private Project<BufferedImage> project;
    private ProjectImageEntry<BufferedImage> base;
    private ProjectImageEntry<BufferedImage> companion;
    private ProjectImageEntry<BufferedImage> sub;
    private BufferedImage baseImage;
    private BufferedImage subImage;

    /** An image file left open keeps it locked on Windows, where the project could not be deleted. */
    @AfterEach
    void noImageFileIsLeftOpen() throws IOException {
        Path fds = Path.of("/proc/self/fd");
        if (!Files.isDirectory(fds)) return;
        List<String> open = new ArrayList<>();
        try (Stream<Path> links = Files.list(fds)) {
            for (Path link : (Iterable<Path>) links::iterator) {
                try {
                    Path target = Files.readSymbolicLink(link);
                    if (target.startsWith(tmp) && target.toString().endsWith(".png")) open.add(target.toString());
                } catch (IOException gone) {
                    // the descriptor closed while listing
                }
            }
        }
        assertEquals(List.of(), open, "image files still open after the test");
    }

    private static int colorAt(int x, int y) {
        return ((x & 0xFF) << 16) | ((y & 0xFF) << 8) | (((x >> 8) << 4) | (y >> 8));
    }

    private void buildProject() throws Exception {
        File dir = tmp.resolve("proj").toFile();
        assertTrue(dir.mkdirs());
        project = Projects.createProject(dir, BufferedImage.class);

        baseImage = new BufferedImage(BASE_W, BASE_H, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < BASE_H; y++) for (int x = 0; x < BASE_W; x++) baseImage.setRGB(x, y, colorAt(x, y));
        Path baseFile = tmp.resolve("Slide_1.png");
        assertTrue(ImageIO.write(baseImage, "png", baseFile.toFile()));
        try (ImageServer<BufferedImage> server = ImageServers.buildServer(baseFile.toUri())) {
            base = project.addImage(server.getBuilder());
        }
        base.setImageName("Slide_1.png");

        companion = QPProjectFunctions.createRotatedFlippedDuplicate(
                project, base, RotatedImageServer.Rotation.ROTATE_270, true, true, "Slide_1");
        assertNotNull(companion);
        companion.getMetadata().put(ImageMetadataManager.LP_BAKED_PARITY_X, "1");
        companion.getMetadata().put(ImageMetadataManager.LP_BAKED_PARITY_Y, "1");
        ImageMetadataManager.setCameraView(companion, true);
        assertEquals(270, ImageMetadataManager.getRotationDeg(companion));

        // The sub-image is the companion's own pixels in the tile rectangle, enlarged.
        ImageData<BufferedImage> companionData = companion.readImageData();
        BufferedImage crop;
        ImageServer<BufferedImage> companionServer = companionData.getServer();
        try {
            assertEquals(BASE_H, companionServer.getWidth(), "the companion is the base turned on its side");
            crop = companionServer.readRegion(
                    RegionRequest.createInstance(companionServer.getPath(), 1.0, RX, RY, RW, RH));
        } finally {
            QPProjectFunctions.closeServerChain(companionServer);
        }
        subImage = new BufferedImage(RW * SCALE, RH * SCALE, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < RH * SCALE; y++) {
            for (int x = 0; x < RW * SCALE; x++) {
                subImage.setRGB(x, y, crop.getRGB(x / SCALE, y / SCALE) & 0xFFFFFF);
            }
        }
        Path subFile = tmp.resolve("Slide_1_pos1.png");
        assertTrue(ImageIO.write(subImage, "png", subFile.toFile()));
        try (ImageServer<BufferedImage> server = ImageServers.buildServer(subFile.toUri())) {
            sub = project.addImage(server.getBuilder());
        }
        sub.setImageName("Slide_1_pos1.png");
        sub.getMetadata().put(ImageMetadataManager.BASE_IMAGE, "Slide_1");
        sub.getMetadata().put(ImageMetadataManager.ORIGINAL_IMAGE_ID, companion.getID());
        sub.getMetadata().put(ImageMetadataManager.ANNOTATION_NAME, "pos1");

        // Two tile detections on the companion that together cover the rectangle.
        PathObject left = PathObjects.createDetectionObject(
                ROIs.createRectangleROI(RX, RY, RW / 2.0, RH, ImagePlane.getDefaultPlane()));
        left.setName("0_pos1");
        left.getMeasurements().put("TileNumber", 0.0);
        PathObject right = PathObjects.createDetectionObject(
                ROIs.createRectangleROI(RX + RW / 2.0, RY, RW / 2.0, RH, ImagePlane.getDefaultPlane()));
        right.setName("1_pos1");
        right.getMeasurements().put("TileNumber", 1.0);
        ImageData<BufferedImage> withTiles = companion.readImageData();
        try {
            withTiles.getHierarchy().addObjects(List.of(left, right));
            companion.saveImageData(withTiles);
        } finally {
            PropagationMapping.close(withTiles);
        }
        project.syncChanges();
    }

    private PropagationMapping.Context context() throws Exception {
        return new PropagationMapping.Context(
                project, "Slide_1", PropagationMapping.ImageFacts.read(base), List.of(base, companion));
    }

    @Test
    void mappingPairsEachSubPixelWithTheBasePixelOfTheSameColor() throws Exception {
        buildProject();

        PropagationMapping mapping = PropagationMapping.resolve(context(), sub);

        assertEquals(PropagationMapping.Source.TILE_DETECTIONS, mapping.source());
        for (int[] s : new int[][] {{37, 91}, {0, 0}, {RW * SCALE - 1, RH * SCALE - 1}, {200, 10}}) {
            double[] p = {s[0] + 0.5, s[1] + 0.5};
            mapping.subToBase().transform(p, 0, p, 0, 1);
            assertEquals(
                    subImage.getRGB(s[0], s[1]) & 0xFFFFFF,
                    baseImage.getRGB((int) Math.floor(p[0]), (int) Math.floor(p[1])) & 0xFFFFFF,
                    "sub pixel (" + s[0] + ", " + s[1] + ") and the base pixel it maps to show the same tissue");
        }
        assertEquals(270, ImageMetadataManager.getSourceRoiRotationDeg(sub), "the rectangle is recorded with its turn");
    }

    @Test
    void forwardPropagationPutsABaseAnnotationOnTheSameTissueInTheSubImage() throws Exception {
        buildProject();
        // Base pixel shown at sub pixel (100, 60).
        PropagationMapping mapping = PropagationMapping.resolve(context(), sub);
        double[] target = {100.5, 60.5};
        mapping.subToBase().transform(target, 0, target, 0, 1);
        PathObject onBase = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(target[0] - 4, target[1] - 4, 8, 8, ImagePlane.getDefaultPlane()));
        onBase.setName("marker");

        List<PathObject> added = ForwardPropagationWorkflow.propagateForward(mapping, List.of(onBase), sub, false);

        assertEquals(1, added.size());
        int sx = (int) Math.floor(added.get(0).getROI().getCentroidX());
        int sy = (int) Math.floor(added.get(0).getROI().getCentroidY());
        int bx = (int) Math.floor(onBase.getROI().getCentroidX());
        int by = (int) Math.floor(onBase.getROI().getCentroidY());
        assertEquals(baseImage.getRGB(bx, by) & 0xFFFFFF, subImage.getRGB(sx, sy) & 0xFFFFFF);
        ImageData<BufferedImage> saved = sub.readImageData();
        try {
            assertEquals(1, saved.getHierarchy().getAnnotationObjects().size(), "saved on the sub-image");
        } finally {
            PropagationMapping.close(saved);
        }
    }

    @Test
    void backPropagationReachesTheBaseAndItsRotatedCompanion() throws Exception {
        buildProject();
        PropagationMapping.Context ctx = context();
        PropagationMapping mapping = PropagationMapping.resolve(ctx, sub);
        PathObject onSub =
                PathObjects.createAnnotationObject(ROIs.createRectangleROI(97, 57, 7, 7, ImagePlane.getDefaultPlane()));
        // Centroid (100.5, 60.5): the middle of sub pixel (100, 60), clear of pixel edges.
        onSub.setName("marker");
        int subColor = subImage.getRGB(100, 60) & 0xFFFFFF;

        ForwardPropagationWorkflow.FanOutResult result = ForwardPropagationWorkflow.propagateBackFanOut(
                project, base, List.of(base, companion), ctx.base(), mapping, List.of(onSub), sub);

        assertEquals(2, result.siblingsUpdated);
        PathObject onBase = result.writtenByEntry.get(base).get(0);
        assertEquals(
                subColor,
                baseImage.getRGB((int) Math.floor(onBase.getROI().getCentroidX()), (int)
                                Math.floor(onBase.getROI().getCentroidY()))
                        & 0xFFFFFF);

        PathObject onCompanion = result.writtenByEntry.get(companion).get(0);
        ImageData<BufferedImage> companionData = companion.readImageData();
        ImageServer<BufferedImage> server = companionData.getServer();
        try {
            int cx = (int) Math.floor(onCompanion.getROI().getCentroidX());
            int cy = (int) Math.floor(onCompanion.getROI().getCentroidY());
            BufferedImage px = server.readRegion(RegionRequest.createInstance(server.getPath(), 1.0, cx, cy, 1, 1));
            assertEquals(subColor, px.getRGB(0, 0) & 0xFFFFFF, "the companion copy sits on the same tissue");
        } finally {
            QPProjectFunctions.closeServerChain(server);
        }
    }

    @Test
    void groupHoldsTheBaseItsRotatedCompanionAndTheSubImage() throws Exception {
        buildProject();

        var groups = ForwardPropagationWorkflow.buildGroups(project);

        assertEquals(1, groups.size());
        assertEquals("Slide_1", groups.get(0).getBaseName());
        assertEquals(List.of(base, companion), groups.get(0).getSiblings());
        assertEquals(List.of(sub), groups.get(0).getSubAcquisitions());
    }

    @Test
    void rectangleStampedWithoutTheParentsTurnIsReplaced() throws Exception {
        buildProject();
        // What a stamp taken with the mirror alone looks like: no rotation recorded.
        ImageMetadataManager.setSourceRoiPx(sub, 10, 10, 50, 50, true, true, 0);

        PropagationMapping mapping = PropagationMapping.resolve(context(), sub);

        assertEquals(PropagationMapping.Source.TILE_DETECTIONS, mapping.source());
        assertEquals(270, ImageMetadataManager.getSourceRoiRotationDeg(sub));
    }
}
