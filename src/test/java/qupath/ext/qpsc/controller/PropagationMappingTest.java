package qupath.ext.qpsc.controller;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.utilities.AffineTransformManager;

/**
 * Geometry of the sub-image to base mapping, checked against positions worked out by hand.
 *
 * <p>The working image used throughout is the base rotated 270 degrees and then mirrored on
 * both axes, which is what a vertical slot of the four-slide holder produces on a scope whose
 * camera view is the scan turned by 180 degrees. For a base of W x H, base pixel (x, y) is
 * working pixel (H - y, x).
 */
class PropagationMappingTest {

    private static final int W = 4000;
    private static final int H = 3000;

    @Test
    void rotatedAndMirroredWorkingImagePlacesBasePixelsWhereTheRotationPutsThem() {
        AffineTransform t = PropagationMapping.baseToWorking(270, true, true, W, H);

        assertPoint(H - 700, 1200, t.transform(new Point2D.Double(1200, 700), null));
        assertPoint(H, 0, t.transform(new Point2D.Double(0, 0), null));
        assertPoint(0, W, t.transform(new Point2D.Double(W, H), null));
    }

    @Test
    void unrotatedWorkingImageIsAPlainMirror() {
        AffineTransform t = PropagationMapping.baseToWorking(0, true, false, W, H);

        assertPoint(W - 1200, 700, t.transform(new Point2D.Double(1200, 700), null));
    }

    @Test
    void alignmentBuiltOnARotatedWorkingImageMapsBasePixelsThroughTheRotation() {
        // Working image -> stage: 0.25 um/px, origin (10000, 20000) um.
        AffineTransform workingToStage = new AffineTransform(0.25, 0, 0, 0.25, 10000, 20000);
        // Sub-image: 0.5 um/px, top-left at stage (10400, 20200) um.
        AffineTransform subToStage = new AffineTransform(0.5, 0, 0, 0.5, 10400, 20200);

        AffineTransform subToBase = PropagationMapping.viaStage(
                subToStage, workingToStage, PropagationMapping.baseToWorking(270, true, true, W, H));

        // Base (1200, 700) -> working (2300, 1200) -> stage (10575, 20300) -> sub (350, 200).
        assertPoint(1200, 700, subToBase.transform(new Point2D.Double(350, 200), null));
    }

    @Test
    void tileRectangleAndAlignmentAgreeWhenTheStageHasNotMoved() {
        AffineTransform workingToStage = new AffineTransform(0.25, 0, 0, 0.25, 10000, 20000);
        AffineTransform subToStage = new AffineTransform(0.5, 0, 0, 0.5, 10400, 20200);
        int subW = 800;
        int subH = 600;
        AffineTransform b2w = PropagationMapping.baseToWorking(270, true, true, W, H);
        AffineTransform viaStage = PropagationMapping.viaStage(subToStage, workingToStage, b2w);

        // The same sub-image, as the rectangle its tiles cover on the working image.
        double[] workingRect = {1600, 800, 1600, 1200};
        AffineTransform w2b;
        try {
            w2b = b2w.createInverse();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        AffineTransform viaTiles = PropagationMapping.fromWorkingRect(workingRect, w2b, subW, subH);

        for (double[] p : new double[][] {{0, 0}, {subW, subH}, {123, 456}}) {
            Point2D a = viaStage.transform(new Point2D.Double(p[0], p[1]), null);
            Point2D b = viaTiles.transform(new Point2D.Double(p[0], p[1]), null);
            assertPoint(a.getX(), a.getY(), b);
        }
    }

    @Test
    void stampedRectangleReproducesTheTileMapping() throws Exception {
        int subW = 800;
        int subH = 600;
        AffineTransform b2w = PropagationMapping.baseToWorking(270, true, true, W, H);
        AffineTransform w2b = b2w.createInverse();
        double[] workingRect = {1600, 800, 1600, 1200};
        AffineTransform viaTiles = PropagationMapping.fromWorkingRect(workingRect, w2b, subW, subH);

        double[] baseRect = PropagationMapping.boundsOf(w2b, workingRect);
        AffineTransform viaStamp = PropagationMapping.fromStamp(baseRect, 270, true, true, W, H, subW, subH);

        for (double[] p : new double[][] {{0, 0}, {subW, subH}, {123, 456}}) {
            Point2D a = viaTiles.transform(new Point2D.Double(p[0], p[1]), null);
            assertPoint(a.getX(), a.getY(), viaStamp.transform(new Point2D.Double(p[0], p[1]), null));
        }
    }

    @Test
    void stampOnAMirroredUnrotatedParentRunsTheAxisBackwardsInsideTheRectangle() {
        // Rectangle (1000, 500, 400x300) on the base, parent mirrored in X only.
        AffineTransform t =
                PropagationMapping.fromStamp(new double[] {1000, 500, 400, 300}, 0, true, false, W, H, 800, 600);

        assertPoint(1400, 500, t.transform(new Point2D.Double(0, 0), null));
        assertPoint(1000, 800, t.transform(new Point2D.Double(800, 600), null));
    }

    @Test
    void tileRectangleThatLostTilesIsNotTheImageSize() {
        assertTrue(PropagationMapping.sameSize(1000, 800, 1010, 805));
        assertFalse(PropagationMapping.sameSize(640, 800, 1000, 800), "a missing column of tiles");
    }

    @Test
    void orientTurnsAnImageIntoTheTargetFrame() {
        // 3 x 2 image whose pixel value is 10 * y + x.
        BufferedImage img = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) for (int x = 0; x < 3; x++) img.setRGB(x, y, 10 * y + x);

        // Base (x, y) -> working (H - y, x): x' runs against source y, y' along source x.
        BufferedImage out = PropagationMapping.orient(img, PropagationMapping.baseToWorking(270, true, true, 3, 2));

        assertEquals(2, out.getWidth());
        assertEquals(3, out.getHeight());
        // Source (x=2, y=0) lands at (H - 1 - y, x) = (1, 2) in pixel indices.
        assertEquals(2, out.getRGB(1, 2) & 0xFFFFFF);
        // Source (x=0, y=1) lands at (0, 0).
        assertEquals(10, out.getRGB(0, 0) & 0xFFFFFF);

        assertSame(img, PropagationMapping.orient(img, new AffineTransform()), "no turn, no copy");
    }

    private static void assertPoint(double x, double y, Point2D actual) {
        assertEquals(x, actual.getX(), 1e-6, "x");
        assertEquals(y, actual.getY(), 1e-6, "y");
    }

    private static AffineTransformManager.SlideAlignmentResult alignmentOn(AffineTransformManager.WorkingEntry entry) {
        return new AffineTransformManager.SlideAlignmentResult(
                new AffineTransform(), true, true, AffineTransformManager.PIXEL_FRAME_MACRO, null, null, true, entry);
    }

    @Test
    void theEntryAnAlignmentRecordsDecidesItsFrameWhateverTheParentIs() {
        // The alignment was saved again on the rotated companion after this sub-image was
        // acquired from an unrotated, X-mirrored one.
        PropagationMapping.AlignmentFrame frame = PropagationMapping.alignmentFrame(
                alignmentOn(new AffineTransformManager.WorkingEntry("7", "Slide (rotated 270)", 270, true, true)),
                true,
                0,
                new boolean[] {true, false},
                "Slide (flipped X)");

        assertEquals(270, frame.rotationDeg());
        assertTrue(frame.flipX());
        assertTrue(frame.flipY());
    }

    @Test
    void anAlignmentWithNoRecordedEntryTakesItsFrameFromTheParentAsBefore() {
        PropagationMapping.AlignmentFrame frame =
                PropagationMapping.alignmentFrame(alignmentOn(null), true, 270, new boolean[] {true, true}, "Slide");
        assertEquals(270, frame.rotationDeg());
        assertTrue(frame.flipX() && frame.flipY());

        PropagationMapping.AlignmentFrame noParent =
                PropagationMapping.alignmentFrame(alignmentOn(null), false, 0, new boolean[] {false, false}, null);
        assertEquals(0, noParent.rotationDeg());
        assertTrue(noParent.flipX() && noParent.flipY(), "the mirror the file records");
    }
}
