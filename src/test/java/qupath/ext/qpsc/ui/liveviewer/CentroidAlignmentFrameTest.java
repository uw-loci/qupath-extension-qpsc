package qupath.ext.qpsc.ui.liveviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.controller.PropagationMapping;
import qupath.ext.qpsc.utilities.AffineTransformManager.WorkingEntry;

/**
 * Go to Centroid with a slide alignment built on another entry than the one open: the centroid
 * must reach the stage position of the same tissue, through the rotation as well as the mirror.
 */
class CentroidAlignmentFrameTest {

    private static final int BASE_W = 4000;
    private static final int BASE_H = 3000;

    /** Working-entry pixels to stage microns, as saved. */
    private static final AffineTransform RAW = new AffineTransform(0.25, 0, 0, -0.25, 10000, 20000);

    private static final WorkingEntry ROTATED =
            new WorkingEntry("7", "Slide (rotated 270) (Camera View)", 270, true, true);

    /** Where the alignment puts the tissue at a base pixel: base -> working entry -> stage. */
    private static Point2D stageOfBasePixel(double x, double y) {
        Point2D onWorking = PropagationMapping.baseToWorking(270, true, true, BASE_W, BASE_H)
                .transform(new Point2D.Double(x, y), null);
        return RAW.transform(onWorking, null);
    }

    @Test
    void aCentroidOnTheBaseReachesTheTissueWhenTheAlignmentWasBuiltOnARotatedEntry() {
        AffineTransform t = StageControlPanel.alignmentForOpenEntry(
                RAW, true, true, ROTATED, "1", false, 0, new boolean[] {false, false}, BASE_W, BASE_H);

        Point2D wanted = stageOfBasePixel(1200, 700);
        Point2D got = t.transform(new Point2D.Double(1200, 700), null);
        assertEquals(wanted.getX(), got.getX(), 1e-6, "stage x");
        assertEquals(wanted.getY(), got.getY(), 1e-6, "stage y");
    }

    @Test
    void theEntryTheAlignmentWasBuiltOnUsesTheSavedTransformAsIs() {
        AffineTransform t = StageControlPanel.alignmentForOpenEntry(
                RAW, true, true, ROTATED, "7", true, 270, new boolean[] {true, true}, BASE_H, BASE_W);
        assertEquals(RAW, t);
    }

    @Test
    void anotherCompanionIsTakenThroughTheBaseToTheRecordedEntry() {
        // Open: a 90-degree companion with no mirror. Its pixel showing base (1200, 700):
        Point2D onOpen = PropagationMapping.baseToWorking(90, false, false, BASE_W, BASE_H)
                .transform(new Point2D.Double(1200, 700), null);
        AffineTransform t = StageControlPanel.alignmentForOpenEntry(
                RAW, true, true, ROTATED, "9", true, 90, new boolean[] {false, false}, BASE_H, BASE_W);

        Point2D wanted = stageOfBasePixel(1200, 700);
        Point2D got = t.transform(onOpen, null);
        assertEquals(wanted.getX(), got.getX(), 1e-6, "stage x");
        assertEquals(wanted.getY(), got.getY(), 1e-6, "stage y");
    }

    @Test
    void anOlderFileKeepsTheMirrorOnlyRule() {
        AffineTransform mirrored = StageControlPanel.alignmentForOpenEntry(
                RAW, true, false, null, "1", false, 0, new boolean[] {false, false}, BASE_W, BASE_H);
        Point2D got = mirrored.transform(new Point2D.Double(1200, 700), null);
        Point2D wanted = RAW.transform(new Point2D.Double(BASE_W - 1200, 700), null);
        assertEquals(wanted.getX(), got.getX(), 1e-6);
        assertEquals(wanted.getY(), got.getY(), 1e-6);

        assertSame(
                RAW,
                StageControlPanel.alignmentForOpenEntry(
                        RAW, true, false, null, "2", true, 0, new boolean[] {true, false}, BASE_W, BASE_H));
    }
}
