package qupath.ext.qpsc.utilities;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import qupath.ext.qpsc.acquisition.TilingRequest;
import qupath.ext.qpsc.acquisition.TilingUtilities;
import qupath.lib.geom.Point2;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;
import qupath.lib.roi.interfaces.ROI;

/** A Points annotation is a list of positions: one tile centered on each point, in placing order. */
class TilingUtilitiesPointsTest {

    private static final double FRAME = 500.0;

    private static ROI points() {
        return ROIs.createPointsROI(
                List.of(new Point2(10000, 2000), new Point2(100, 300), new Point2(40000, 15000)),
                ImagePlane.getDefaultPlane());
    }

    @Test
    void eachPointGetsOneTileCenteredOnIt() {
        List<ROI> tiles = TilingUtilities.pointTiles(points(), FRAME, FRAME);
        assertEquals(3, tiles.size());
        assertEquals(10000, tiles.get(0).getCentroidX(), 1e-9);
        assertEquals(2000, tiles.get(0).getCentroidY(), 1e-9);
        assertEquals(100, tiles.get(1).getCentroidX(), 1e-9);
        assertEquals(FRAME, tiles.get(2).getBoundsWidth(), 1e-9);
    }

    @Test
    void thePreviewCountsOneTilePerPoint() {
        assertEquals(3, TilingUtilities.countAnnotationTiles(points(), FRAME, FRAME, 10.0));
    }

    @Test
    void onlyAPointsAnnotationIsAPositionList() {
        assertTrue(TilingUtilities.isPositionList(PathObjects.createAnnotationObject(points())));
        PathObject box = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(0, 0, 100, 100, ImagePlane.getDefaultPlane()));
        assertFalse(TilingUtilities.isPositionList(box));
    }

    @Test
    void aRunWithAPointsRegionKeepsItsTiles() {
        PathObject box = PathObjects.createAnnotationObject(
                ROIs.createRectangleROI(0, 0, 100, 100, ImagePlane.getDefaultPlane()));
        PathObject spots = PathObjects.createAnnotationObject(points());
        assertTrue(qupath.ext.qpsc.controller.workflow.TileCleanupHelper.keepsTilesForUnstitchedRegions(
                List.of(box, spots)));
        assertFalse(qupath.ext.qpsc.controller.workflow.TileCleanupHelper.keepsTilesForUnstitchedRegions(List.of(box)));
        assertFalse(qupath.ext.qpsc.controller.workflow.TileCleanupHelper.keepsTilesForUnstitchedRegions(null));
    }

    @Test
    void theTileFileListsThePointsInOrder(@TempDir Path dir) throws IOException {
        PathObject annotation = PathObjects.createAnnotationObject(points());
        TilingRequest request = new TilingRequest.Builder()
                .outputFolder(dir.toString())
                .modalityName("test_1")
                .frameSize(FRAME, FRAME)
                .overlapPercent(10.0)
                .annotations(List.of(annotation))
                .addBuffer(true)
                .pixelSizeUm(1.0)
                .stageInvertedAxes(true, true)
                .createDetections(false)
                .build();
        TilingUtilities.createTiles(request);
        List<String> lines =
                Files.readAllLines(dir.resolve(annotation.getName()).resolve("TileConfiguration.txt")).stream()
                        .filter(l -> l.contains(".tif"))
                        .toList();
        assertEquals(
                List.of(
                        "0.tif; ; (10000.000, 2000.000)",
                        "1.tif; ; (100.000, 300.000)",
                        "2.tif; ; (40000.000, 15000.000)"),
                lines);
    }
}
