package qupath.ext.qpsc.ui.liveviewer;

import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import qupath.ext.qpsc.service.microscope.FrameData;
import qupath.ext.qpsc.ui.style.Tone;

/**
 * Histogram display with min/max contrast sliders and FullRange/AutoScale buttons.
 *
 * <p>Supports two layouts (see {@link #setVertical(boolean)}):
 * <ul>
 *   <li><b>Horizontal</b> (default) -- intensity on X, bars rising from the
 *       bottom, horizontal sliders beneath. Suits a panel docked under the
 *       live image.</li>
 *   <li><b>Vertical</b> -- intensity on Y (low at the bottom), bars extending
 *       rightward, vertical sliders beside the canvas. Suits a tall panel
 *       docked on the right. The text labels and buttons stay in their normal
 *       (horizontal) orientation for readability.</li>
 * </ul>
 */
public class HistogramView extends VBox {

    // Thickness of the "count" axis of the histogram canvas (height in
    // horizontal mode, width in vertical mode). The other axis fills.
    private static final int HIST_THICKNESS = 80;
    // Label column width -- keeps histogram and sliders aligned in horizontal
    // mode. Must fit "Max: 65535" for 16-bit images.
    private static final double LABEL_WIDTH = 80;

    private final Canvas canvas;
    private final Slider minSlider;
    private final Slider maxSlider;
    private final Label minLabel;
    private final Label maxLabel;
    private final Label meanLabel;
    private final Button fullRangeBtn;
    private final Button autoScaleBtn;
    private final CheckBox alwaysAutoScale;
    private final CheckBox rgbHistogram;
    private final ContrastSettings contrastSettings;

    private boolean vertical = false;

    private int[] currentHistogram = new int[256];
    // Per-channel histograms of the last RGB frame (red, green, blue), drawn as three curves
    // when "RGB Histogram" is ticked. Null after a grayscale frame.
    private int[][] currentChannelHistograms = null;
    private int currentMaxValue = 255;

    // True while updateSlidersFromSettings() moves the sliders. Their listeners exist for the
    // operator's drags; fired by a programmatic move they rounded the range to the slider's 256
    // steps and unchecked "Always Auto-Scale" whenever the auto range moved.
    private boolean syncingSliders = false;

    // Throttling: skip histogram updates if too frequent
    private long lastHistogramUpdateMs = 0;
    private static final long HISTOGRAM_THROTTLE_MS = 200;

    public HistogramView(ContrastSettings contrastSettings) {
        this.contrastSettings = contrastSettings;

        setSpacing(2);
        setPadding(new Insets(4, 8, 4, 8));

        canvas = new Canvas(256, HIST_THICKNESS);
        // Redraw whenever the canvas is resized (its size is driven by the
        // container listeners installed in applyLayout()).
        canvas.widthProperty().addListener((obs, oldVal, newVal) -> drawHistogram());
        canvas.heightProperty().addListener((obs, oldVal, newVal) -> drawHistogram());

        meanLabel = new Label("Mean: --");
        meanLabel.getStyleClass().add("q-ls-mono");
        meanLabel.setPadding(new Insets(2, 0, 2, 0));
        // The saturation readout is long for RGB frames: wrap it rather than cut it.
        meanLabel.setWrapText(true);
        meanLabel.setMinHeight(Region.USE_PREF_SIZE);

        minLabel = new Label("Min: 0");
        minLabel.setMinWidth(LABEL_WIDTH);
        minLabel.setMaxWidth(LABEL_WIDTH);
        minSlider = new Slider(0, 255, 0);

        maxLabel = new Label("Max: 255");
        maxLabel.setMinWidth(LABEL_WIDTH);
        maxLabel.setMaxWidth(LABEL_WIDTH);
        maxSlider = new Slider(0, 255, 255);

        // --- Slider listeners ---
        minSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (syncingSliders) return;
            int min = newVal.intValue();
            int scaledMin = min * currentMaxValue / 255;
            contrastSettings.setDisplayMin(scaledMin);
            contrastSettings.setAutoScale(false);
            minLabel.setText("Min: " + scaledMin);
            drawHistogram();
        });

        maxSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (syncingSliders) return;
            int max = newVal.intValue();
            int scaledMax = max * currentMaxValue / 255;
            contrastSettings.setDisplayMax(scaledMax);
            contrastSettings.setAutoScale(false);
            maxLabel.setText("Max: " + scaledMax);
            drawHistogram();
        });

        // --- Buttons + Always Auto-Scale checkbox ---
        fullRangeBtn = new Button("Full Range");
        autoScaleBtn = new Button("Auto Scale");
        alwaysAutoScale = new CheckBox("Always Auto-Scale");
        alwaysAutoScale.setTooltip(
                new javafx.scene.control.Tooltip("When checked, every live frame and acquired tile is auto-scaled.\n"
                        + "When unchecked, your manual Min/Max sliders are preserved.\n"
                        + "Auto Scale button always does a one-shot rescale."));
        alwaysAutoScale.setSelected(contrastSettings.isAutoScale());

        // Shown only while the frames are RGB. Display only: auto-scale and the Min/Max range
        // stay on brightness, which is what the image is rendered with.
        rgbHistogram = new CheckBox("RGB Histogram");
        rgbHistogram.setTooltip(new javafx.scene.control.Tooltip(
                "Draw the red, green and blue histograms as three curves instead of one brightness"
                        + " histogram.\nAuto Scale and Always Auto-Scale still use brightness."));
        rgbHistogram.setVisible(false);
        rgbHistogram.setManaged(false);
        rgbHistogram.selectedProperty().addListener((obs, oldVal, newVal) -> drawHistogram());

        fullRangeBtn.setOnAction(e -> {
            contrastSettings.setDisplayMin(0);
            contrastSettings.setDisplayMax(currentMaxValue);
            contrastSettings.setAutoScale(false);
            alwaysAutoScale.setSelected(false);
            updateSlidersFromSettings();
            drawHistogram();
        });

        // One-shot rescale: apply auto-scale once but do NOT flip the
        // persistent autoScale flag. The "Always Auto-Scale" checkbox
        // owns the persistent flag.
        autoScaleBtn.setOnAction(e -> {
            contrastSettings.applyAutoScale(currentHistogram, currentMaxValue);
            updateSlidersFromSettings();
            drawHistogram();
        });

        alwaysAutoScale.selectedProperty().addListener((obs, oldVal, newVal) -> {
            contrastSettings.setAutoScale(newVal);
            if (newVal) {
                contrastSettings.applyAutoScale(currentHistogram, currentMaxValue);
                updateSlidersFromSettings();
                drawHistogram();
            }
        });

        // Slider drag turns off the persistent flag. Reflect that in the
        // checkbox so its state stays in sync with the underlying setting.
        minSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (!syncingSliders && alwaysAutoScale.isSelected()) alwaysAutoScale.setSelected(false);
        });
        maxSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (!syncingSliders && alwaysAutoScale.isSelected()) alwaysAutoScale.setSelected(false);
        });

        for (javafx.scene.control.Control c :
                new javafx.scene.control.Control[] {fullRangeBtn, autoScaleBtn, alwaysAutoScale, rgbHistogram}) {
            c.setMinWidth(Region.USE_PREF_SIZE);
        }
        applyLayout();
    }

    /**
     * Switches between the horizontal (below-image) and vertical (right-side)
     * layouts. The histogram bars and the min/max sliders reorient; the text
     * labels and buttons stay upright.
     */
    public void setVertical(boolean v) {
        if (this.vertical == v) {
            return;
        }
        this.vertical = v;
        applyLayout();
    }

    public boolean isVertical() {
        return vertical;
    }

    /** (Re)builds the child layout for the current orientation. */
    private void applyLayout() {
        getChildren().clear();

        if (vertical) {
            minSlider.setOrientation(Orientation.VERTICAL);
            maxSlider.setOrientation(Orientation.VERTICAL);
            minSlider.setMaxHeight(Double.MAX_VALUE);
            maxSlider.setMaxHeight(Double.MAX_VALUE);
            canvas.setWidth(HIST_THICKNESS);

            HBox histArea = new HBox(4, canvas, minSlider, maxSlider);
            histArea.setAlignment(Pos.TOP_LEFT);
            histArea.setMinHeight(0);
            VBox.setVgrow(histArea, Priority.ALWAYS);
            VBox.setVgrow(minSlider, Priority.ALWAYS);
            VBox.setVgrow(maxSlider, Priority.ALWAYS);
            // Canvas height tracks the (growing) histogram area.
            histArea.heightProperty().addListener((obs, oldVal, newVal) -> {
                double h = newVal.doubleValue();
                if (h > 0) {
                    canvas.setHeight(h);
                }
            });

            // Intensity runs low-at-bottom / high-at-top in vertical mode, so
            // put Max above the histogram and Min below it. A single bottom row
            // with both labels makes it impossible to tell which end is which.
            VBox buttons = new VBox(4, fullRangeBtn, autoScaleBtn, alwaysAutoScale, rgbHistogram);
            buttons.setPadding(new Insets(2, 0, 0, 0));

            getChildren().addAll(maxLabel, histArea, minLabel, meanLabel, buttons);
        } else {
            minSlider.setOrientation(Orientation.HORIZONTAL);
            maxSlider.setOrientation(Orientation.HORIZONTAL);
            minSlider.setMaxHeight(Region.USE_COMPUTED_SIZE);
            maxSlider.setMaxHeight(Region.USE_COMPUTED_SIZE);
            canvas.setHeight(HIST_THICKNESS);

            HBox histRow = new HBox(canvas);
            histRow.setAlignment(Pos.CENTER_LEFT);
            // Prevent the non-resizable Canvas from dictating the parent's min
            // width (otherwise the window slowly grows on every layout pass).
            histRow.setMinWidth(0);
            histRow.widthProperty().addListener((obs, oldVal, newVal) -> {
                double w = newVal.doubleValue();
                if (w > 0) {
                    canvas.setWidth(w);
                }
            });

            HBox.setHgrow(minSlider, Priority.ALWAYS);
            HBox.setHgrow(maxSlider, Priority.ALWAYS);
            HBox minRow = new HBox(4, minLabel, minSlider);
            minRow.setAlignment(Pos.CENTER_LEFT);
            HBox maxRow = new HBox(4, maxLabel, maxSlider);
            maxRow.setAlignment(Pos.CENTER_LEFT);

            // Wraps onto a second row in a narrow window instead of cutting the labels.
            javafx.scene.layout.FlowPane buttonRow =
                    new javafx.scene.layout.FlowPane(8, 4, fullRangeBtn, autoScaleBtn, alwaysAutoScale, rgbHistogram);
            buttonRow.setAlignment(Pos.CENTER);
            buttonRow.setPadding(new Insets(2, 0, 0, 0));
            buttonRow.setPrefWrapLength(100);
            buttonRow.setMinWidth(0);

            getChildren().addAll(histRow, meanLabel, minRow, maxRow, buttonRow);
        }

        drawHistogram();
    }

    /**
     * Updates the histogram from a new frame. Throttled to max ~5 Hz.
     * Auto-scale is applied only if {@link ContrastSettings#isAutoScale()} is on
     * (i.e. when "Always Auto-Scale" is checked).
     *
     * @param frame The current frame data
     */
    public void updateHistogram(FrameData frame) {
        long now = System.currentTimeMillis();
        if (now - lastHistogramUpdateMs < HISTOGRAM_THROTTLE_MS) {
            return;
        }
        lastHistogramUpdateMs = now;

        // The camera's range, not the buffer's: 4095 for a 12-bit camera in 16-bit frames.
        // Each scale keeps its own range: an 8-bit tile preview between 16-bit camera frames
        // must not clamp the operator's 16-bit range (see ContrastSettings).
        currentMaxValue = CameraBitDepth.maxValue(frame);
        contrastSettings.useScale(currentMaxValue);

        int[] histogram = new int[256];
        int bpp = frame.bytesPerPixel();
        int channels = frame.channels();
        int pixelCount = frame.pixelCount();
        byte[] raw = frame.rawPixels();

        long sumR = 0, sumG = 0, sumB = 0;
        long satR = 0, satG = 0, satB = 0;
        int[][] channelHistograms = channels == 1 ? null : new int[3][256];

        if (channels == 1) {
            // Grayscale
            for (int i = 0; i < pixelCount; i++) {
                int val;
                if (bpp == 1) {
                    val = raw[i] & 0xFF;
                } else {
                    int offset = i * 2;
                    val = ((raw[offset] & 0xFF) << 8) | (raw[offset + 1] & 0xFF);
                }
                sumR += val;
                if (val >= currentMaxValue) satR++;
                int bin = (int) ((long) val * 255 / currentMaxValue);
                bin = Math.min(bin, 255);
                histogram[bin]++;
            }
        } else {
            // RGB: luminance histogram L = 0.299*R + 0.587*G + 0.114*B
            int bytesPerSample = bpp;
            int stride = channels * bytesPerSample;
            for (int i = 0; i < pixelCount; i++) {
                int offset = i * stride;
                int r, g, b;
                if (bpp == 1) {
                    r = raw[offset] & 0xFF;
                    g = raw[offset + 1] & 0xFF;
                    b = raw[offset + 2] & 0xFF;
                } else {
                    r = ((raw[offset] & 0xFF) << 8) | (raw[offset + 1] & 0xFF);
                    g = ((raw[offset + 2] & 0xFF) << 8) | (raw[offset + 3] & 0xFF);
                    b = ((raw[offset + 4] & 0xFF) << 8) | (raw[offset + 5] & 0xFF);
                }
                sumR += r;
                sumG += g;
                sumB += b;
                if (r >= currentMaxValue) satR++;
                if (g >= currentMaxValue) satG++;
                if (b >= currentMaxValue) satB++;
                channelHistograms[0][binOf(r, currentMaxValue)]++;
                channelHistograms[1][binOf(g, currentMaxValue)]++;
                channelHistograms[2][binOf(b, currentMaxValue)]++;
                int luminance = (int) (0.299 * r + 0.587 * g + 0.114 * b);
                int bin = luminance * 255 / currentMaxValue;
                bin = Math.min(bin, 255);
                histogram[bin]++;
            }
        }

        currentHistogram = histogram;
        currentChannelHistograms = channelHistograms;
        boolean rgb = channelHistograms != null;
        if (rgbHistogram.isVisible() != rgb) {
            rgbHistogram.setVisible(rgb);
            rgbHistogram.setManaged(rgb);
        }

        // Update mean label with raw pixel means and saturation percentages
        if (pixelCount > 0) {
            if (channels == 1) {
                double satPct = 100.0 * satR / pixelCount;
                meanLabel.setText(String.format("Mean: %.1f  |  Sat: %.1f%%", (double) sumR / pixelCount, satPct));
                (satPct > 1.0 ? Tone.ERR : Tone.MUTED).apply(meanLabel);
            } else {
                double satPctR = 100.0 * satR / pixelCount;
                double satPctG = 100.0 * satG / pixelCount;
                double satPctB = 100.0 * satB / pixelCount;
                boolean anySaturated = satPctR > 1.0 || satPctG > 1.0 || satPctB > 1.0;
                meanLabel.setText(String.format(
                        "Mean: R=%.1f  G=%.1f  B=%.1f  |  Sat: R=%.1f%%  G=%.1f%%  B=%.1f%%",
                        (double) sumR / pixelCount,
                        (double) sumG / pixelCount,
                        (double) sumB / pixelCount,
                        satPctR,
                        satPctG,
                        satPctB));
                (anySaturated ? Tone.ERR : Tone.MUTED).apply(meanLabel);
            }
        }

        // Auto-scale only if "Always Auto-Scale" is on.
        if (contrastSettings.isAutoScale()) {
            contrastSettings.applyAutoScale(histogram, currentMaxValue);
        }

        // Update sliders to reflect current settings
        updateSlidersFromSettings();
        drawHistogram();
    }

    private void updateSlidersFromSettings() {
        if (currentMaxValue == 0) return;
        int sliderMin = contrastSettings.getDisplayMin() * 255 / currentMaxValue;
        int sliderMax = contrastSettings.getDisplayMax() * 255 / currentMaxValue;
        syncingSliders = true;
        try {
            minSlider.setValue(Math.max(0, Math.min(255, sliderMin)));
            maxSlider.setValue(Math.max(0, Math.min(255, sliderMax)));
        } finally {
            syncingSliders = false;
        }
        minLabel.setText("Min: " + contrastSettings.getDisplayMin());
        maxLabel.setText("Max: " + contrastSettings.getDisplayMax());
    }

    private void drawHistogram() {
        if (vertical) {
            drawHistogramVertical();
        } else {
            drawHistogramHorizontal();
        }
    }

    private void drawHistogramHorizontal() {
        double canvasWidth = canvas.getWidth();
        double h = canvas.getHeight();
        GraphicsContext gc = canvas.getGraphicsContext2D();

        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, canvasWidth, h);

        double peak = peakCount();

        int rangeMin = contrastSettings.getDisplayMin() * 255 / Math.max(1, currentMaxValue);
        int rangeMax = contrastSettings.getDisplayMax() * 255 / Math.max(1, currentMaxValue);
        double barWidth = canvasWidth / 256.0;

        // Contrast range shading
        gc.setFill(Color.rgb(40, 40, 80));
        gc.fillRect(rangeMin * barWidth, 0, (rangeMax - rangeMin) * barWidth, h);

        if (showingRgb()) {
            // Three curves on one count scale, so their heights compare.
            double rgbPeak = peakCount(currentChannelHistograms);
            for (int c = 0; c < 3; c++) {
                int[] hist = currentChannelHistograms[c];
                double[] xs = new double[258];
                double[] ys = new double[258];
                for (int i = 0; i < 256; i++) {
                    xs[i + 1] = (i + 0.5) * barWidth;
                    ys[i + 1] = h - Math.min(1.0, hist[i] / rgbPeak) * (h - 2);
                }
                xs[0] = 0;
                ys[0] = h;
                xs[257] = canvasWidth;
                ys[257] = h;
                gc.setFill(CHANNEL_FILLS[c]);
                gc.fillPolygon(xs, ys, 258);
                gc.setStroke(CHANNEL_LINES[c]);
                gc.setLineWidth(1);
                gc.strokePolyline(
                        java.util.Arrays.copyOfRange(xs, 1, 257), java.util.Arrays.copyOfRange(ys, 1, 257), 256);
            }
        } else {
            // Bars (rise from the bottom)
            gc.setFill(Color.LIGHTGRAY);
            for (int i = 0; i < 256; i++) {
                if (currentHistogram[i] > 0) {
                    double barHeight = Math.min(1.0, currentHistogram[i] / peak) * (h - 2);
                    gc.fillRect(i * barWidth, h - barHeight, Math.max(barWidth, 1), barHeight);
                }
            }
        }

        // Min/max lines
        gc.setStroke(Color.CYAN);
        gc.setLineWidth(1);
        gc.strokeLine(rangeMin * barWidth, 0, rangeMin * barWidth, h);
        gc.strokeLine(rangeMax * barWidth, 0, rangeMax * barWidth, h);
    }

    private void drawHistogramVertical() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        GraphicsContext gc = canvas.getGraphicsContext2D();

        gc.setFill(Color.BLACK);
        gc.fillRect(0, 0, w, h);

        double peak = peakCount();

        int rangeMin = contrastSettings.getDisplayMin() * 255 / Math.max(1, currentMaxValue);
        int rangeMax = contrastSettings.getDisplayMax() * 255 / Math.max(1, currentMaxValue);
        double barHeight = h / 256.0;

        // y for a bin (intensity low at the bottom, high at the top)
        // bin i occupies [yTop(i), yTop(i)+barHeight); yTop(i) = h - (i+1)*barHeight
        // Contrast range shading (a horizontal band on the intensity axis)
        double yRangeTop = h - rangeMax * barHeight;
        double yRangeBot = h - rangeMin * barHeight;
        gc.setFill(Color.rgb(40, 40, 80));
        gc.fillRect(0, yRangeTop, w, yRangeBot - yRangeTop);

        if (showingRgb()) {
            double rgbPeak = peakCount(currentChannelHistograms);
            for (int c = 0; c < 3; c++) {
                int[] hist = currentChannelHistograms[c];
                double[] xs = new double[258];
                double[] ys = new double[258];
                for (int i = 0; i < 256; i++) {
                    xs[i + 1] = Math.min(1.0, hist[i] / rgbPeak) * (w - 2);
                    ys[i + 1] = h - (i + 0.5) * barHeight;
                }
                xs[0] = 0;
                ys[0] = h;
                xs[257] = 0;
                ys[257] = 0;
                gc.setFill(CHANNEL_FILLS[c]);
                gc.fillPolygon(xs, ys, 258);
                gc.setStroke(CHANNEL_LINES[c]);
                gc.setLineWidth(1);
                gc.strokePolyline(
                        java.util.Arrays.copyOfRange(xs, 1, 257), java.util.Arrays.copyOfRange(ys, 1, 257), 256);
            }
        } else {
            // Bars (extend rightward from the left edge)
            gc.setFill(Color.LIGHTGRAY);
            for (int i = 0; i < 256; i++) {
                if (currentHistogram[i] > 0) {
                    double barLen = Math.min(1.0, currentHistogram[i] / peak) * (w - 2);
                    double y = h - (i + 1) * barHeight;
                    gc.fillRect(0, y, barLen, Math.max(barHeight, 1));
                }
            }
        }

        // Min/max lines (horizontal)
        gc.setStroke(Color.CYAN);
        gc.setLineWidth(1);
        gc.strokeLine(0, yRangeBot, w, yRangeBot);
        gc.strokeLine(0, yRangeTop, w, yRangeTop);
    }

    private static final Color[] CHANNEL_FILLS = {
        Color.rgb(230, 60, 60, 0.35), Color.rgb(60, 200, 60, 0.35), Color.rgb(70, 120, 255, 0.35)
    };
    private static final Color[] CHANNEL_LINES = {
        Color.rgb(255, 90, 90), Color.rgb(90, 230, 90), Color.rgb(110, 160, 255)
    };

    /** True when the last frame was RGB and "RGB Histogram" is ticked. */
    private boolean showingRgb() {
        return rgbHistogram.isSelected() && currentChannelHistograms != null;
    }

    /** The 0..255 histogram bin of {@code value} on a scale whose top is {@code maxValue}. */
    static int binOf(int value, int maxValue) {
        return Math.min(255, (int) ((long) value * 255 / Math.max(1, maxValue)));
    }

    /**
     * The count a full-height curve stands for when several histograms share one axis: the
     * largest of their {@link #peakCount(int[])} values.
     */
    static double peakCount(int[][] histograms) {
        double peak = 1;
        for (int[] histogram : histograms) {
            peak = Math.max(peak, peakCount(histogram));
        }
        return peak;
    }

    /**
     * The count a full-height bar stands for. Counts are drawn linearly, as Micro-Manager
     * draws them: a log scale flattened every peak into a plateau. The end bins are left out
     * of the scale because a dark corner or a clipped highlight piles thousands of pixels into
     * bin 0 or 255, which would shrink the rest of the curve to nothing; such a bin is drawn
     * full height instead.
     */
    private double peakCount() {
        return peakCount(currentHistogram);
    }

    static double peakCount(int[] histogram) {
        int peak = 0;
        for (int i = 1; i < histogram.length - 1; i++) {
            peak = Math.max(peak, histogram[i]);
        }
        if (peak == 0) {
            for (int count : histogram) {
                peak = Math.max(peak, count);
            }
        }
        return Math.max(1, peak);
    }
}
