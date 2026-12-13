package qupath.ext.qpsc.utilities;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;
import qupath.lib.images.servers.WrappedBufferedImageServer;
import qupath.lib.regions.RegionRequest;

/** A region that reaches past the image edge reads as zeros there, on every QuPath 0.7.x. */
class RegionReadsTest {

    private static WrappedBufferedImageServer grayServer(int width, int height, int value) {
        var img = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        var raster = img.getRaster();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                raster.setSample(x, y, 0, value);
            }
        }
        return new WrappedBufferedImageServer("gray", img);
    }

    @Test
    void aRegionPastTheRightAndTopEdgesIsZeroThere() throws Exception {
        var server = grayServer(40, 30, 200);
        var request = RegionRequest.createInstance(server.getPath(), 1.0, 30, -5, 20, 10);

        BufferedImage img = RegionReads.readRegionPadded(server, request);

        assertEquals(20, img.getWidth());
        assertEquals(10, img.getHeight());
        var r = img.getRaster();
        assertEquals(0, r.getSample(0, 0, 0), "above the image");
        assertEquals(200, r.getSample(0, 5, 0), "inside the image");
        assertEquals(200, r.getSample(9, 9, 0), "last column inside");
        assertEquals(0, r.getSample(10, 9, 0), "past the right edge");
    }

    @Test
    void aDownsampledRegionKeepsTheRequestedSize() throws Exception {
        var server = grayServer(40, 30, 90);
        var request = RegionRequest.createInstance(server.getPath(), 2.0, -10, 0, 40, 20);

        BufferedImage img = RegionReads.readRegionPadded(server, request);

        assertEquals(20, img.getWidth());
        assertEquals(10, img.getHeight());
        assertEquals(0, img.getRaster().getSample(4, 3, 0));
        assertEquals(90, img.getRaster().getSample(5, 3, 0));
    }

    @Test
    void aRegionInsideTheImageIsReadUnchanged() throws Exception {
        var server = grayServer(40, 30, 77);
        var request = RegionRequest.createInstance(server.getPath(), 1.0, 0, 0, 40, 30);

        BufferedImage img = RegionReads.readRegionPadded(server, request);

        assertEquals(40, img.getWidth());
        assertEquals(77, img.getRaster().getSample(39, 29, 0));
    }

    @Test
    void aRegionEntirelyOutsideIsAllZeros() throws Exception {
        var server = grayServer(40, 30, 77);
        var request = RegionRequest.createInstance(server.getPath(), 1.0, 100, 100, 8, 6);

        BufferedImage img = RegionReads.readRegionPadded(server, request);

        assertEquals(8, img.getWidth());
        assertEquals(6, img.getHeight());
        assertEquals(0, img.getRaster().getSample(7, 5, 0));
    }

    @Test
    void aDownsampledReadOverTheEdgeKeepsTheInsidePixelsAtScale() throws Exception {
        var img = new BufferedImage(41, 10, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < 10; y++) {
            for (int x = 0; x < 41; x++) {
                img.getRaster().setSample(x, y, 0, 5 * x);
            }
        }
        var server = new WrappedBufferedImageServer("ramp", img);
        BufferedImage inside = server.readRegion(RegionRequest.createInstance(server.getPath(), 2.0, 0, 0, 40, 10));

        BufferedImage padded =
                RegionReads.readRegionPadded(server, RegionRequest.createInstance(server.getPath(), 2.0, 0, 0, 42, 10));

        assertEquals(21, padded.getWidth());
        for (int x = 0; x < inside.getWidth(); x++) {
            assertEquals(
                    inside.getRaster().getSample(x, 2, 0),
                    padded.getRaster().getSample(x, 2, 0),
                    "column " + x + " is sampled at the requested scale");
        }
    }
}
