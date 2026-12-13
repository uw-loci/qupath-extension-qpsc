package qupath.ext.qpsc.utilities;

import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.IOException;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.regions.RegionRequest;

/** Pixel reads that tolerate requests reaching past the image edge. */
public final class RegionReads {

    private RegionReads() {}

    /**
     * Reads a region, returning zeros for any part outside the image, as QuPath 0.7.0 did.
     * QuPath 0.7.1 throws for a request that leaves the image.
     *
     * @param server the image to read
     * @param request the region; z and t must be valid planes of the image
     * @return an image the size QuPath returns for the full request
     * @throws IOException if the in-bounds part cannot be read
     */
    public static BufferedImage readRegionPadded(ImageServer<BufferedImage> server, RegionRequest request)
            throws IOException {
        int width = server.getWidth();
        int height = server.getHeight();
        if (request.getMinX() >= 0
                && request.getMinY() >= 0
                && request.getMaxX() <= width
                && request.getMaxY() <= height) {
            return server.readRegion(request);
        }
        double downsample = request.getDownsample();
        int outWidth = (int) Math.max(1, Math.round(request.getWidth() / downsample));
        int outHeight = (int) Math.max(1, Math.round(request.getHeight() / downsample));

        RegionRequest inside = request.intersect2D(0, 0, width, height);
        boolean empty = inside == null || inside.getWidth() <= 0 || inside.getHeight() <= 0;
        BufferedImage read = empty
                ? server.readRegion(
                        RegionRequest.createInstance(server.getPath(), 1.0, 0, 0, 1, 1, request.getZ(), request.getT()))
                : server.readRegion(inside);

        WritableRaster raster = read.getColorModel().createCompatibleWritableRaster(outWidth, outHeight);
        BufferedImage out = new BufferedImage(read.getColorModel(), raster, read.isAlphaPremultiplied(), null);
        if (!empty) {
            int dx = (int) Math.round((inside.getX() - request.getX()) / downsample);
            int dy = (int) Math.round((inside.getY() - request.getY()) / downsample);
            int w = Math.min(read.getWidth(), outWidth - dx);
            int h = Math.min(read.getHeight(), outHeight - dy);
            if (w > 0 && h > 0) {
                raster.setRect(dx, dy, read.getRaster().createChild(0, 0, w, h, 0, 0, null));
            }
        }
        return out;
    }
}
