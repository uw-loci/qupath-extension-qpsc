package qupath.ext.qpsc.controller.workflow;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.util.List;
import org.junit.jupiter.api.Test;
import qupath.lib.images.servers.WrappedBufferedImageServer;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;
import qupath.lib.roi.interfaces.ROI;

/**
 * The alignment check chooses its points where the slide image shows tissue. On 2026-12-16 its
 * first point was the region's centroid, which on a curved strip of tissue is blank glass: every
 * run focused on nothing there before moving on.
 */
class AlignmentTissuePointsTest {

    private static final int GLASS = 245;
    private static final int TISSUE = 120;

    /** 2000 x 2000 glass with tissue along the left and bottom edges: an L-shaped strip. */
    private static WrappedBufferedImageServer lShapedTissue() {
        var img = new BufferedImage(2000, 2000, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2000; y++) {
            for (int x = 0; x < 2000; x++) {
                boolean tissue = x < 300 || y > 1700;
                int v = tissue ? TISSUE + ((x / 7 + y / 5) % 3) * 10 : GLASS;
                img.setRGB(x, y, (v << 16) | (v << 8) | v);
            }
        }
        return new WrappedBufferedImageServer("strip", img);
    }

    private static boolean onTissue(double[] p) {
        return p[0] < 300 || p[1] > 1700;
    }

    @Test
    void theCentroidOfAStripIsGlassSoItIsNotChosen() {
        var server = lShapedTissue();
        ROI region = ROIs.createRectangleROI(0, 0, 2000, 2000, ImagePlane.getDefaultPlane());
        assertFalse(onTissue(AlignmentVerification.candidatePoints(region).get(0)), "the old first point is glass");

        List<double[]> points = AlignmentVerification.tissuePoints(server, region, 200, 150);

        assertEquals(3, points.size());
        for (double[] p : points) {
            assertTrue(onTissue(p), "point (" + p[0] + ", " + p[1] + ") is on tissue");
        }
        for (int i = 0; i < points.size(); i++) {
            for (int j = i + 1; j < points.size(); j++) {
                double d = Math.hypot(points.get(i)[0] - points.get(j)[0], points.get(i)[1] - points.get(j)[1]);
                assertTrue(d >= 400 - 1e-6, "points are two fields apart, got " + d);
            }
        }
    }

    @Test
    void withNoTissueAnywhereTheShapeBasedPointsAreUsed() {
        var img = new BufferedImage(1000, 1000, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 1000; y++) {
            for (int x = 0; x < 1000; x++) {
                img.setRGB(x, y, (GLASS << 16) | (GLASS << 8) | GLASS);
            }
        }
        ROI region = ROIs.createRectangleROI(0, 0, 1000, 1000, ImagePlane.getDefaultPlane());

        List<double[]> points =
                AlignmentVerification.tissuePoints(new WrappedBufferedImageServer("glass", img), region, 200, 150);

        assertEquals(AlignmentVerification.candidatePoints(region).get(0)[0], points.get(0)[0]);
    }

    @Test
    void theCheckUsesTheTissuePoints() throws Exception {
        String src = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/qupath/ext/qpsc/controller/workflow/AlignmentVerification.java"));
        int verify = src.indexOf("public static Verdict verify(");
        String body = src.substring(verify, src.indexOf("for (double[] centre : points)", verify));
        assertTrue(body.contains("tissuePoints(slideServer(gui), annotation.getROI(), patchW, patchH)"), body);
    }
}
