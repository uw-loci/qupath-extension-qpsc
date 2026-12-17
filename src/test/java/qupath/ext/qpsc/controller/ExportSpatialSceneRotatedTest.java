package qupath.ext.qpsc.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.ImageServers;
import qupath.lib.images.servers.RotatedImageServer;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.projects.Projects;
import qupath.lib.regions.RegionRequest;

/**
 * The spatial scene export on a slide whose working image is a rotated, possibly mirrored,
 * companion of the base, with the slide alignment saved in the companion's pixels.
 *
 * <p>Every base pixel has a unique color, so "the same tissue" is checked by comparing colors
 * read from the two images, not by repeating the transform under test.
 */
class ExportSpatialSceneRotatedTest {

    private static final int BASE_W = 400;
    private static final int BASE_H = 300;
    private static final String SCOPE = "TestScope";

    /** Working-image pixels to stage microns, as the alignment file records it. */
    private static final AffineTransform WORKING_TO_STAGE = new AffineTransform(2.0, 0, 0, -2.0, 1000, 5000);

    @TempDir
    Path tmp;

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

    /** The base pixel that has this color. */
    private static int[] basePixelOf(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return new int[] {r | ((b >> 4) << 8), g | ((b & 0xF) << 8)};
    }

    @ParameterizedTest(name = "rotated {0}, mirror X={1} Y={2}")
    @CsvSource({
        "90,false,false", "90,true,false", "90,false,true", "90,true,true",
        "180,false,false", "180,true,false", "180,false,true", "180,true,true",
        "270,false,false", "270,true,false", "270,false,true", "270,true,true"
    })
    void aRotatedWorkingImageIsExportedAndPointsLandOnTheSameTissue(int rotation, boolean flipX, boolean flipY)
            throws Exception {
        File dir = tmp.resolve("proj").toFile();
        assertTrue(dir.mkdirs());
        Project<BufferedImage> project = Projects.createProject(dir, BufferedImage.class);

        BufferedImage baseImage = new BufferedImage(BASE_W, BASE_H, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < BASE_H; y++) for (int x = 0; x < BASE_W; x++) baseImage.setRGB(x, y, colorAt(x, y));
        Path baseFile = tmp.resolve("Slide_1.png");
        assertTrue(ImageIO.write(baseImage, "png", baseFile.toFile()));
        ProjectImageEntry<BufferedImage> base;
        try (ImageServer<BufferedImage> server = ImageServers.buildServer(baseFile.toUri())) {
            base = project.addImage(server.getBuilder());
        }
        base.setImageName("Slide_1.png");

        RotatedImageServer.Rotation turn =
                switch (rotation) {
                    case 90 -> RotatedImageServer.Rotation.ROTATE_90;
                    case 180 -> RotatedImageServer.Rotation.ROTATE_180;
                    default -> RotatedImageServer.Rotation.ROTATE_270;
                };
        ProjectImageEntry<BufferedImage> companion =
                QPProjectFunctions.createRotatedFlippedDuplicate(project, base, turn, flipX, flipY, "Slide_1");
        assertNotNull(companion);
        if (flipX) companion.getMetadata().put(ImageMetadataManager.LP_BAKED_PARITY_X, "1");
        if (flipY) companion.getMetadata().put(ImageMetadataManager.LP_BAKED_PARITY_Y, "1");
        ImageMetadataManager.setCameraView(companion, true);
        assertEquals(rotation, ImageMetadataManager.getRotationDeg(companion));
        project.syncChanges();

        ImageData<BufferedImage> companionData = companion.readImageData();
        ImageServer<BufferedImage> companionServer = companionData.getServer();
        BufferedImage companionImage;
        try {
            companionImage = companionServer.readRegion(RegionRequest.createInstance(companionServer));
        } finally {
            QPProjectFunctions.closeServerChain(companionServer);
        }

        File alignmentDir = new File(dir, "alignmentFiles");
        assertTrue(alignmentDir.mkdirs());
        double[] m = new double[6];
        WORKING_TO_STAGE.getMatrix(m);
        String alignment = "{\"sampleName\":\"Slide_1\",\"microscope\":\"" + SCOPE + "\",\"pixelFrame\":\"macro\","
                + "\"flipMacroX\":" + flipX + ",\"flipMacroY\":" + flipY + ",\"transform\":["
                + m[0] + "," + m[1] + "," + m[2] + "," + m[3] + "," + m[4] + "," + m[5] + "]}";
        Files.writeString(
                alignmentDir.toPath().resolve("Slide_1_" + SCOPE + "_alignment.json"),
                alignment,
                StandardCharsets.UTF_8);

        ExportSpatialSceneWorkflow.Result result = ExportSpatialSceneWorkflow.export(project);

        assertEquals(List.of(), result.skipped(), "nothing is left out");
        assertEquals(1, result.files().size());
        List<Map<String, Object>> transforms = transformsIn(result.files().get(0));
        Map<String, Object> companionToBase =
                named(transforms, companion.getImageName() + " -> " + base.getImageName());
        Map<String, Object> baseToStage = startingWith(transforms, base.getImageName() + " -> ");

        int cw = companionImage.getWidth();
        int ch = companionImage.getHeight();
        for (int[] q : new int[][] {{0, 0}, {cw - 1, ch - 1}, {37, 91}, {cw - 1, 0}, {120, 250 % ch}}) {
            int[] expected = basePixelOf(companionImage.getRGB(q[0], q[1]));
            double[] center = {q[0] + 0.5, q[1] + 0.5};

            double[] onBase = apply(companionToBase, center);
            assertEquals(expected[0], (int) Math.floor(onBase[0]), "companion (" + q[0] + ", " + q[1] + ") base x");
            assertEquals(expected[1], (int) Math.floor(onBase[1]), "companion (" + q[0] + ", " + q[1] + ") base y");

            double[] stageWanted = new double[2];
            WORKING_TO_STAGE.transform(center, 0, stageWanted, 0, 1);
            double[] stage = apply(baseToStage, new double[] {expected[0] + 0.5, expected[1] + 0.5});
            assertEquals(stageWanted[0], stage[0], 1e-6, "stage x of the tissue at companion pixel " + q[0]);
            assertEquals(stageWanted[1], stage[1], 1e-6, "stage y of the tissue at companion pixel " + q[1]);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> transformsIn(Path file) throws Exception {
        Map<String, Object> doc = new Gson()
                .fromJson(
                        Files.readString(file, StandardCharsets.UTF_8),
                        new TypeToken<Map<String, Object>>() {}.getType());
        Map<String, Object> attributes = (Map<String, Object>) doc.get("attributes");
        Map<String, Object> ome = (Map<String, Object>) attributes.get("ome");
        Map<String, Object> scene = (Map<String, Object>) ome.get("scene");
        return (List<Map<String, Object>>) scene.get("coordinateTransformations");
    }

    private static Map<String, Object> named(List<Map<String, Object>> transforms, String name) {
        return transforms.stream()
                .filter(t -> name.equals(t.get("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no transform named '" + name + "' in "
                        + transforms.stream().map(t -> t.get("name")).toList()));
    }

    private static Map<String, Object> startingWith(List<Map<String, Object>> transforms, String prefix) {
        return transforms.stream()
                .filter(t -> String.valueOf(t.get("name")).startsWith(prefix))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no transform starting with '" + prefix + "'"));
    }

    /** Applies an exported affine, or a sequence of them in list order, to a point. */
    @SuppressWarnings("unchecked")
    private static double[] apply(Map<String, Object> transform, double[] point) {
        if ("sequence".equals(transform.get("type"))) {
            double[] p = point;
            for (Map<String, Object> step : (List<Map<String, Object>>) transform.get("transformations")) {
                p = apply(step, p);
            }
            return p;
        }
        List<List<Double>> a = (List<List<Double>>) transform.get("affine");
        return new double[] {
            a.get(0).get(0) * point[0] + a.get(0).get(1) * point[1] + a.get(0).get(2),
            a.get(1).get(0) * point[0] + a.get(1).get(1) * point[1] + a.get(1).get(2)
        };
    }
}
