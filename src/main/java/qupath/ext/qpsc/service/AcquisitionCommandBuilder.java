package qupath.ext.qpsc.service;

import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.config.ObjectiveUtils;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.ChannelExposure;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;

/**
 * Centralized builder for acquisition commands for socket-based communication.
 *
 * This builder creates properly formatted messages for the microscope server,
 * supporting different imaging modalities without requiring Python to read
 * configuration files.
 *
 * @author Mike Nelson
 * @version 2.0
 */
public class AcquisitionCommandBuilder {
    private static final Logger logger = LoggerFactory.getLogger(AcquisitionCommandBuilder.class);

    // Required parameters
    private String yamlPath;
    private String projectsFolder;
    private String sampleLabel;
    private String scanType;
    private String regionName;

    // Optional parameters for repeated acquisitions (e.g., rotation angles)
    private List<AngleExposure> angleExposures;

    // Optional per-channel acquisition sequence (widefield immunofluorescence).
    // When set, takes precedence over angleExposures: the builder emits
    // --channels and --channel-exposures instead of --angles/--exposures.
    // Channel-based and angle-based modalities are mutually exclusive.
    private List<ChannelExposure> channelExposures;

    // Optional per-channel intensity overrides. Keys are channel ids, values
    // are the runtime intensity for that channel's declared intensity_property.
    // Only present channels are overridden; absent channels keep their YAML
    // defaults. Emitted as the --channel-intensities CLI flag.
    private Map<String, Double> channelIntensityOverrides = Map.of();

    // Optional focus channel id. When set, the Python server applies that
    // channel's hardware state before the autofocus snap so AF runs against
    // a representative frame. The Java side has already moved this channel
    // to position 0 in channelExposures, so the first acquired image is
    // also the AF reference -- avoiding a hardware switch between AF and
    // the first capture. Emitted as the --focus-channel CLI flag.
    private String focusChannelId;
    private String afChannelId;
    private Double afChannelExposureMs;
    private Double afChannelIntensity;

    /**
     * True when this acquisition is one slide of a multi-slide batch. Emitted as
     * {@code --batch-acquire}, and it changes exactly one thing on the server: where
     * the stage is parked once the region finishes. See
     * {@code _cleanup_acquisition} in the command server's workflow.py.
     */
    private boolean batchAcquire;

    // Marks this as a non-rotation modality (brightfield, fluorescence, laser
    // scanning without angles). When true, the builder omits --angles entirely
    // and sends --exposures from the first entry in angleExposures so the
    // Python single-image path can apply it. Rotation angles are not sent.
    private boolean nonRotation = false;

    // Optional autofocus strategy override. When set, the Python server's v2
    // YAML loader picks this strategy name instead of whatever the per-modality
    // binding in autofocus_<scope>.yml declared. Emitted as --af-strategy. Null
    // means "use the YAML default" (the on-dialog "Default (from config)" option).
    private String afStrategy;

    // When true, emits --af-benchmark: every tile runs BOTH sweep and
    // streaming autofocus (timed, neither result applied) so the two
    // mechanisms can be compared inside a real acquisition loop. The
    // server writes af_benchmark.csv to the acquisition output folder.
    private boolean afBenchmark = false;

    // Background correction parameters
    private boolean backgroundCorrectionEnabled = false;
    private String backgroundCorrectionMethod;
    private String backgroundCorrectionFolder;
    private List<Double> backgroundCorrectionDisabledAngles = new ArrayList<>();
    private String flatfieldFolder;
    // The background profile the folder above was resolved under; recorded by the server.
    private String backgroundProfile;

    // White balance mode: "camera_awb", "simple", "per_angle", "off"
    // Single source of truth -- no separate boolean fields.
    private String wbMode = null;
    // Background profile folder holding white_balance.yml for wbMode; null = scope-wide.
    private String wbFolder;

    // Autofocus parameters
    private Integer autofocusNTiles;
    private Integer autofocusNSteps;
    private Double autofocusSearchRange;

    // "The sample is already in focus." Skips ONLY the pre-acquisition search;
    // per-tile autofocus and drift correction still run. Distinct from the
    // global disable-all-autofocus preference, which kills both.
    private boolean sampleAlreadyInFocus;

    // Hardware parameters
    private String objective;
    private String detector;
    private Double pixelSize;

    // Image processing pipeline
    private List<String> processingSteps = new ArrayList<>();
    private boolean debayerEnabled = false;

    // Optional parameters for laser scanning
    private Double laserPower;
    private Integer laserWavelength;
    private Double dwellTime;
    private Integer averaging;

    // Optional parameters for Z-stack
    private boolean zStackEnabled;
    private Double zStart;
    private Double zEnd;
    private Double zStep;
    private Double zCenter;
    private Double zPixelSize; // Z pixel size in um (for OME-TIFF metadata)
    private String zProjection; // Projection type: "max", "min", "sum", "mean", "std", "edf"

    // Extended-depth-of-field tuning. Only meaningful when zProjection is
    // "edf"; every other projection has nothing to tune. Null = omit the flag
    // and take the server-side default, which keeps command lines
    // byte-identical for callers that never touch EDF.
    private String edfMetric = null;
    private Integer edfWindow = null;
    private Integer edfIndexSmooth = null;

    // Loop-order toggle for the per-tile snap loop. Null = omit the flag and
    // let the server fall back to its per-modality default (z-inner for
    // widefield channels, angle-inner for PPM). Values: "z", "channel", "angle".
    private String innerAxis = null;

    // LC-PolScope background drift correction for this run. Null = omit the flags and let the
    // server's reconstruction.drift_correction YAML block decide.
    private Boolean backgroundDrift;
    private double backgroundDriftIntervalMin;

    // Optional parameters for time-lapse.
    // Defaults: timepoints=1, intervalSec=0 (single snap, no interval).
    // buildSocketMessage emits --timepoints when > 1 and --interval when > 0.
    private int timepoints = 1;
    private double intervalSec = 0.0;
    // Time projection ("mean", "max", "min", "sum", "std"); null keeps every timepoint.
    private String timeProjection;
    private String timeOrder;

    // Optional output format selector for the Z/T/single-point refactor.
    // Null = unset; buildSocketMessage emits --output-format only when set.
    private OutputFormat outputFormat = null;

    // Z-focus hint from prediction model (tilt correction)
    private Double hintZ;
    private java.util.List<double[]> zReference;
    private Double zLimit;

    // Birefringence minimum intensity threshold (dark region noise suppression)
    private Integer birefMinIntensity;

    // Opt-in: capture PPM angle frames at the camera's higher-bit PixelFormat so
    // the birefringence is computed from high-precision inputs (null/false = the
    // 8-bit path, no flag emitted).
    private Boolean ppmHighBitDepth;
    private String displayColormap;
    private Double displayCeilingNm;

    // Preferred first AF tile index (from WSI tissue scoring)
    private Integer preferredAfTile;
    private Integer focusSurveyPoints;
    private List<Integer> focusSurveyTiles;
    // The autofocus allow-list: every tile the WSI shows holding tissue. null = unscored (not
    // sent); empty = scored and nothing qualified (sent as "none").
    private List<Integer> afTissueTiles;

    /**
     * Private constructor - use static builder() method
     */
    private AcquisitionCommandBuilder() {}

    /**
     * Creates a new command builder instance
     */
    public static AcquisitionCommandBuilder builder() {
        return new AcquisitionCommandBuilder();
    }

    // Required parameter setters

    public AcquisitionCommandBuilder yamlPath(String yamlPath) {
        this.yamlPath = yamlPath;
        return this;
    }

    public AcquisitionCommandBuilder projectsFolder(String projectsFolder) {
        this.projectsFolder = projectsFolder;
        return this;
    }

    public AcquisitionCommandBuilder sampleLabel(String sampleLabel) {
        this.sampleLabel = sampleLabel;
        return this;
    }

    public AcquisitionCommandBuilder scanType(String scanType) {
        this.scanType = scanType;
        return this;
    }

    public AcquisitionCommandBuilder regionName(String regionName) {
        this.regionName = regionName;
        return this;
    }

    // Optional parameter setters

    /**
     * Sets the angle-exposure pairs for multi-angle acquisition sequences.
     *
     * <p>This method configures the rotation angles and their associated decimal exposure times
     * for modalities that require multiple acquisitions at different polarizer or rotation positions.
     * The angles and exposures are formatted into separate comma-separated lists in the socket message.</p>
     *
     * @param angleExposures list of angle-exposure pairs with decimal precision exposure times
     * @return this builder instance for method chaining
     * @see AngleExposure
     */
    public AcquisitionCommandBuilder angleExposures(List<AngleExposure> angleExposures) {
        this.angleExposures = angleExposures;
        return this;
    }

    /**
     * Sets the per-channel acquisition sequence for multi-channel widefield
     * modalities (e.g. immunofluorescence). When set, the builder emits
     * {@code --channels} and {@code --channel-exposures} in place of
     * {@code --angles}/{@code --exposures}. Channel-based and angle-based
     * acquisition are mutually exclusive; if both are provided, the channel
     * path takes precedence and angles are silently ignored.
     *
     * @param channelExposures ordered list of channel-id/exposure pairs
     * @return this builder instance for method chaining
     * @see ChannelExposure
     */
    public AcquisitionCommandBuilder channelExposures(List<ChannelExposure> channelExposures) {
        this.channelExposures = channelExposures;
        return this;
    }

    /**
     * Sets per-channel intensity overrides for a channel-based acquisition.
     *
     * <p>Each entry maps a channel id to the runtime intensity for that
     * channel's declared {@code intensity_property}. The Python server reads
     * the {@code intensity_property} pointer from the YAML and writes the
     * override value there before snapping, replacing the library default for
     * that channel only. Channels not present in the map keep their YAML
     * defaults, so an empty or null map is equivalent to "no overrides".
     *
     * @param overrides channel-id to intensity-value map, may be null or empty
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder channelIntensityOverrides(Map<String, Double> overrides) {
        this.channelIntensityOverrides = overrides == null ? Map.of() : overrides;
        return this;
    }

    /**
     * Sets the focus channel id for a multi-channel widefield acquisition.
     *
     * <p>The Python server uses this to apply the named channel's hardware
     * order: the Java side moves this channel to position 0 in
     * {@code channelExposures} so it is the first image acquired after the
     * focus attempt. It does NOT change which channel autofocus itself runs
     * under -- the acquisition loop leaves the last acquired channel on the
     * light path. Use {@link #dedicatedFocusChannel(String, Double, Double)}
     * for that.
     *
     * @param channelId focus-channel id, or {@code null} to skip the flag
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder focusChannel(String channelId) {
        this.focusChannelId = channelId;
        return this;
    }

    /**
     * Sets a dedicated autofocus channel. The server applies this channel's hardware
     * state and exposure before every focus attempt -- the pre-acquisition search and
     * each per-tile AF -- then the acquisition loop re-applies each acquired channel as
     * usual, so the focus channel never appears in an acquired image.
     *
     * <p>Unlike {@link #focusChannel(String)} (which only reorders the acquired
     * channels), this channel does NOT have to be one of the acquired channels: focusing
     * on a bright, well-covered stain while imaging dim ones is the main use.
     *
     * @param channelId channel to focus on, or {@code null} to leave AF behavior alone
     * @param exposureMs focus exposure in ms, or {@code null} for the channel's own
     * @param intensity focus illumination intensity, or {@code null} for the channel's own
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder dedicatedFocusChannel(String channelId, Double exposureMs, Double intensity) {
        this.afChannelId = channelId;
        this.afChannelExposureMs = exposureMs;
        this.afChannelIntensity = intensity;
        return this;
    }

    /**
     * Marks this acquisition as one slide of a multi-slide batch.
     *
     * <p>The server parks the stage at the end of every acquisition. For an interactive
     * single-slide run that target is the position the operator started from, which is
     * what they expect to come back to. In a batch there is no such position: the
     * server captures "start" from wherever the stage happens to be, so each slide
     * inherits the previous one's start and the whole batch drives back to a point on
     * whichever slide the setup pass finished on. Setting this makes the server park on
     * the region it just acquired instead.
     *
     * @param batchAcquire true for a multi-slide batch acquisition
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder batchAcquire(boolean batchAcquire) {
        this.batchAcquire = batchAcquire;
        return this;
    }

    /**
     * Sets the autofocus strategy override for this acquisition. When non-null,
     * the Python server's v2 YAML loader uses this strategy name instead of
     * the per-modality binding from {@code autofocus_<scope>.yml}.
     *
     * <p>Valid values match the keys in the YAML {@code strategies:} library
     * (typically {@code dense_texture}, {@code sparse_signal}, {@code dark_field},
     * {@code manual_only}) or any custom strategy declared in the library.
     * Unknown strategies fall back to {@code dense_texture} with a warning
     * in the server log.
     *
     * @param strategyName strategy library key, or {@code null} to use the YAML default
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder afStrategy(String strategyName) {
        this.afStrategy = strategyName;
        return this;
    }

    /**
     * Enables the autofocus method benchmark for this acquisition.
     *
     * <p>When enabled, every tile runs both the sweep drift-check and the
     * streaming autofocus, times each, and applies neither result -- the
     * stage stays at the pre-AF Z. The server writes per-tile timings to
     * {@code af_benchmark.csv} in the acquisition output folder. Emitted as
     * {@code --af-benchmark}.
     *
     * @param enabled {@code true} to run the benchmark instead of normal AF
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder afBenchmark(boolean enabled) {
        this.afBenchmark = enabled;
        return this;
    }

    /**
     * Marks the acquisition as non-rotation (brightfield, fluorescence, etc.).
     *
     * <p>When set, the builder emits only {@code --exposures} using the first
     * entry in the {@code angleExposures} list and omits {@code --angles}
     * entirely. The Python single-image path takes the tile at the current
     * stage position without any rotation stage movement.
     *
     * @param nonRotation {@code true} if this is a single-snap modality
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder nonRotation(boolean nonRotation) {
        this.nonRotation = nonRotation;
        return this;
    }

    /**
     * Sets the BaSiC flat-field profile folder, the alternative to background correction.
     *
     * @param folder the folder, or null for none
     */
    public AcquisitionCommandBuilder flatfieldFolder(String folder) {
        this.flatfieldFolder = folder;
        return this;
    }

    /** The background correction method that saves tiles raw, as written in the config and on the wire. */
    public static final String BACKGROUND_METHOD_NONE = "none";

    /**
     * Checks a background correction method before it is sent to the server.
     *
     * @param method the method; null or blank leaves the server's default, "divide"
     * @return null when it can be sent, else a sentence saying why not
     */
    public static String unsupportedBackgroundMethod(String method) {
        if (method == null || method.isBlank() || "divide".equals(method) || BACKGROUND_METHOD_NONE.equals(method)) {
            return null;
        }
        return "Background correction method '" + method + "' is not supported; the methods are 'divide'"
                + " and 'none' (tiles saved raw)."
                + " Change background_correction.<modality>.method in the imageprocessing config.";
    }

    /**
     * Configure background correction
     * @param enabled Whether background correction is enabled
     * @param method Correction method: "divide", or "none" for raw tiles; anything else is refused when the
     *     message is built
     * @param folder Path to background images folder
     */
    public AcquisitionCommandBuilder backgroundCorrection(boolean enabled, String method, String folder) {
        this.backgroundCorrectionEnabled = enabled;
        this.backgroundCorrectionMethod = method;
        this.backgroundCorrectionFolder = folder;
        if (enabled && !processingSteps.contains("background_correction")) {
            processingSteps.add("background_correction");
        }
        return this;
    }

    /**
     * Configure background correction with specific angles to disable
     * @param enabled Whether background correction is enabled
     * @param method Correction method: "divide", the only one; anything else is refused when the message is built
     * @param folder Path to background images folder
     * @param disabledAngles List of angles where background correction should be disabled
     */
    public AcquisitionCommandBuilder backgroundCorrection(
            boolean enabled, String method, String folder, List<Double> disabledAngles) {
        this.backgroundCorrectionEnabled = enabled;
        this.backgroundCorrectionMethod = method;
        this.backgroundCorrectionFolder = folder;
        this.backgroundCorrectionDisabledAngles = new ArrayList<>(disabledAngles);
        if (enabled && !processingSteps.contains("background_correction")) {
            processingSteps.add("background_correction");
        }
        return this;
    }

    /**
     * Asks for raw tiles: background correction on with method "none" and no background folder,
     * which the server reads as "apply no flat-field correction and record the tiles as
     * uncorrected".
     */
    public AcquisitionCommandBuilder rawTiles() {
        this.backgroundCorrectionEnabled = true;
        this.backgroundCorrectionMethod = BACKGROUND_METHOD_NONE;
        this.backgroundCorrectionFolder = null;
        this.backgroundProfile = null;
        processingSteps.remove("background_correction");
        return this;
    }

    /**
     * Names the background profile the background folder came from. Sent as {@code --bg-profile}
     * so the server records it with the acquisition; it changes nothing about the correction.
     *
     * @param profileId the profile id, or null to send nothing
     */
    public AcquisitionCommandBuilder backgroundProfile(String profileId) {
        this.backgroundProfile = (profileId == null || profileId.isBlank()) ? null : profileId;
        return this;
    }

    /**
     * Configure white balance mode.
     * Valid modes: "camera_awb", "simple", "per_angle", "off".
     *
     * @param mode White balance mode string
     */
    /**
     * The active background profile's folder for the white balance mode, whose
     * {@code white_balance.yml} the server applies instead of the scope-wide calibration.
     * Null (the default) sends nothing.
     */
    public AcquisitionCommandBuilder wbFolder(String folder) {
        this.wbFolder = folder;
        return this;
    }

    public AcquisitionCommandBuilder wbMode(String mode) {
        this.wbMode = mode;
        if (!"off".equals(mode) && !processingSteps.contains("white_balance")) {
            processingSteps.add("white_balance");
        }
        return this;
    }

    /**
     * Configure autofocus parameters
     * @param nTiles Number of tiles for autofocus grid
     * @param nSteps Number of Z steps for focus search
     * @param searchRange Search range in microns
     */
    public AcquisitionCommandBuilder autofocus(int nTiles, int nSteps, double searchRange) {
        this.autofocusNTiles = nTiles;
        this.autofocusNSteps = nSteps;
        this.autofocusSearchRange = searchRange;
        return this;
    }

    /**
     * Configure hardware parameters
     * @param objective Objective identifier (e.g., "LOCI_OBJECTIVE_OLYMPUS_20X_POL_001")
     * @param detector Detector identifier (e.g., "LOCI_DETECTOR_JAI_001")
     * @param pixelSize Pixel size in microns
     */
    public AcquisitionCommandBuilder hardware(String objective, String detector, double pixelSize) {
        this.objective = objective;
        this.detector = detector;
        this.pixelSize = pixelSize;
        return this;
    }

    /**
     * Enable debayering in the processing pipeline
     */
    public AcquisitionCommandBuilder enableDebayer(boolean enable) {
        this.debayerEnabled = enable;
        if (enable && !processingSteps.contains("debayer")) {
            processingSteps.add(0, "debayer"); // Debayer should be first
        }
        return this;
    }

    /**
     * Set custom processing pipeline order
     * @param steps List of processing steps in order (e.g., ["debayer", "background_correction"])
     */
    public AcquisitionCommandBuilder processingPipeline(List<String> steps) {
        this.processingSteps = new ArrayList<>(steps);
        return this;
    }

    public AcquisitionCommandBuilder laserPower(double laserPower) {
        this.laserPower = laserPower;
        return this;
    }

    public AcquisitionCommandBuilder laserWavelength(int wavelength) {
        this.laserWavelength = wavelength;
        return this;
    }

    public AcquisitionCommandBuilder dwellTime(double dwellTime) {
        this.dwellTime = dwellTime;
        return this;
    }

    public AcquisitionCommandBuilder averaging(int averaging) {
        this.averaging = averaging;
        return this;
    }

    public AcquisitionCommandBuilder enableZStack(double start, double end, double step) {
        this.zStackEnabled = true;
        this.zStart = start;
        this.zEnd = end;
        this.zStep = step;
        return this;
    }

    /** Set Z pixel size in micrometers for OME-TIFF metadata. */
    public AcquisitionCommandBuilder zPixelSize(double zPixelSizeUm) {
        this.zPixelSize = zPixelSizeUm;
        return this;
    }

    /**
     * Set the extended-depth-of-field tuning, used only when the projection is
     * {@code "edf"}. Any argument may be null to leave that setting at the
     * server default.
     *
     * @param metric sharpness map: "tenengrad", "modified_laplacian" or "variance"
     * @param window local averaging window for the sharpness map, in pixels
     * @param indexSmooth median-filter size for the chosen-plane map; 0 disables
     */
    public AcquisitionCommandBuilder edfSettings(String metric, Integer window, Integer indexSmooth) {
        this.edfMetric = metric;
        this.edfWindow = window;
        this.edfIndexSmooth = indexSmooth;
        return this;
    }

    /**
     * Stage Z every stack is centered on. Leave unset to center each stack on the Z the stage
     * is at when the tile's images start. The server applies it only when autofocus is off.
     */
    public AcquisitionCommandBuilder zStackCenter(double centerUm) {
        this.zCenter = centerUm;
        return this;
    }

    /** Set Z-stack projection type ("max", "min", "sum", "mean", "std", "edf"). Default: "max". */
    public AcquisitionCommandBuilder zProjection(String projection) {
        this.zProjection = projection;
        return this;
    }

    /**
     * Set the per-tile snap-loop inner axis. Allowed values: "z", "channel",
     * "angle". Pass {@code null} (the default) to omit the flag and let the
     * server fall back to its per-modality default (z-inner for widefield
     * channels, angle-inner for PPM) -- this preserves byte-identical command
     * lines for callers that don't care.
     */
    public AcquisitionCommandBuilder innerAxis(String innerAxis) {
        this.innerAxis = innerAxis;
        return this;
    }

    /**
     * LC-PolScope only: switches the background drift correction on or off for this run,
     * overriding the YAML's {@code reconstruction.drift_correction}. On measures the leftover
     * retardance on the glass in every tile and, every {@code intervalMin} minutes (0 = never),
     * at the spot where the background was collected; the server writes corrected copies
     * ({@code driftcorr_*}) beside the original images. Emits {@code --bg-drift on|off} and,
     * when on, {@code --bg-drift-interval-min}.
     *
     * @param on true to correct the drift in this run
     * @param intervalMin minutes between visits to the background spot; 0 = tile glass only
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder backgroundDrift(boolean on, double intervalMin) {
        this.backgroundDrift = on;
        this.backgroundDriftIntervalMin = Math.max(0.0, intervalMin);
        return this;
    }

    /**
     * Configures time-lapse acquisition parameters.
     *
     * <p>Defaults are {@code timepoints=1, intervalSec=0} (single snap, no
     * wait) which leaves non-time-lapse acquisitions unchanged. Interval
     * semantics follow the "start at {@code t0 + n*dt}" rule: if an
     * acquisition takes longer than the interval, a warning is emitted and
     * the next timepoint starts after the previous completes.
     *
     * <p>{@link #buildSocketMessage()} emits {@code --timepoints} only when above 1 and
     * {@code --interval} only when above 0.
     *
     * @param timepoints number of timepoints (must be >= 1; 1 disables time-lapse)
     * @param intervalSec interval between timepoint starts, in seconds
     *                    (must be >= 0; ignored when {@code timepoints == 1})
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder timeLapse(int timepoints, double intervalSec) {
        this.timepoints = timepoints;
        this.intervalSec = intervalSec;
        return this;
    }

    /**
     * Reduces a time-lapse's timepoints to one image per tile on the server, the way a Z
     * projection reduces planes.
     *
     * <p>{@code buildSocketMessage} emits {@code --t-projection} only with more than one
     * timepoint and a projection other than "none"; without it every timepoint is kept,
     * in {@code t{tt}/} folders, for a time-series mosaic.
     *
     * @param projection "mean", "max", "min", "sum", "std", or null / "none" to keep every timepoint
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder timeProjection(String projection) {
        this.timeProjection = projection;
        return this;
    }

    /** The time projection, or null when every timepoint is kept. */
    public String getTimeProjection() {
        return timeProjection;
    }

    /**
     * Where the timepoint loop sits: "region" (every timepoint visits every position, the
     * default), "position" (each position's timepoints back to back) or "plane" (each Z
     * plane's timepoints back to back; needs the Z projection "none"). {@code --t-order} is
     * emitted only with more than one timepoint and an order other than "region".
     *
     * @param order a {@link qupath.ext.qpsc.model.TimeLapseOrder} code, or null for "region"
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder timeOrder(String order) {
        this.timeOrder = order;
        return this;
    }

    /** The time order code, or null for the default ("region"). */
    public String getTimeOrder() {
        return timeOrder;
    }

    /**
     * Selects the OME-TIFF output granularity for the acquisition.
     *
     * <p>See {@link OutputFormat} for the available layouts. Null is a valid
     * value meaning "let the server pick a modality-appropriate default".
     *
     * <p>{@link #buildSocketMessage()} emits {@code --output-format} only when a format is set.
     *
     * @param fmt the desired output format, or {@code null} to use the default
     * @return this builder instance for method chaining
     */
    public AcquisitionCommandBuilder outputFormat(OutputFormat fmt) {
        this.outputFormat = fmt;
        return this;
    }

    /**
     * Sets a predicted Z-focus hint from the tilt correction model.
     *
     * <p>When provided, the server will move to this Z position before starting
     * autofocus, giving the autofocus algorithm a better starting point based
     * on the predicted sample tilt at this XY location.</p>
     *
     * @param z Predicted Z-focus position in micrometers
     * @return this builder for method chaining
     */
    /**
     * Declares that the sample is already in focus at the current Z, so the server
     * should adopt that Z rather than running the pre-acquisition autofocus search.
     *
     * <p>This is deliberately narrower than the "disable all autofocus" preference:
     * per-tile autofocus, drift checks and the manual-focus fallback all still run.
     * Only the up-front search -- which drives to the first diagonal AF position,
     * a place the operator never focused, and sweeps there -- is skipped.
     *
     * @param alreadyInFocus true to skip the pre-acquisition autofocus search
     * @return this builder
     */
    public AcquisitionCommandBuilder sampleAlreadyInFocus(boolean alreadyInFocus) {
        this.sampleAlreadyInFocus = alreadyInFocus;
        return this;
    }

    public AcquisitionCommandBuilder hintZ(double z) {
        this.hintZ = z;
        return this;
    }

    /**
     * The reference points as the server reads them: "x,y,z;x,y,z" in um.
     *
     * @param points stage {x, y, z} in um
     * @return the argument, or null when there is no usable point
     */
    static String zReferenceArgument(java.util.List<double[]> points) {
        if (points == null) {
            return null;
        }
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (double[] p : points) {
            if (p != null && p.length >= 3 && Double.isFinite(p[0]) && Double.isFinite(p[1]) && Double.isFinite(p[2])) {
                parts.add(String.format(Locale.ROOT, "%.1f,%.1f,%.2f", p[0], p[1], p[2]));
            }
        }
        return parts.isEmpty() ? null : String.join(";", parts);
    }

    /**
     * The slide's reference focus points, measured during setup: the server keeps each tile's
     * autofocus within a band around the Z they predict there.
     *
     * @param points stage {x, y, z} in um; null or empty sends nothing
     * @return this builder
     */
    public AcquisitionCommandBuilder zReference(java.util.List<double[]> points) {
        this.zReference = points;
        return this;
    }

    /**
     * The mounted insert's sample-side Z limit, which no autofocus in the run may pass.
     *
     * @param zUm the limit in um, or null when the insert declares none
     * @return this builder
     */
    public AcquisitionCommandBuilder zLimit(Double zUm) {
        this.zLimit = zUm;
        return this;
    }

    /**
     * Sets the minimum intensity threshold for birefringence dark-region noise suppression.
     *
     * <p>Pixels whose combined intensity (I+ + I-) falls below this threshold
     * are zeroed in the birefringence output to suppress read-noise artifacts.</p>
     *
     * @param threshold minimum combined intensity value (default 10)
     * @return this builder for method chaining
     */
    public AcquisitionCommandBuilder birefMinIntensity(int threshold) {
        this.birefMinIntensity = threshold;
        return this;
    }

    /**
     * Enables opt-in high-bit-depth capture for PPM angle frames.
     *
     * <p>When enabled, the command server switches the camera to its higher-bit
     * PixelFormat for the PPM angle snaps so the (already 16-bit) birefringence
     * image is computed from genuinely high-precision inputs instead of 8-bit.
     * When not set (or false), no flag is emitted and the acquisition follows the
     * 8-bit path.</p>
     *
     * @param enabled whether to request high-bit-depth PPM capture
     * @return this builder for method chaining
     */
    public AcquisitionCommandBuilder ppmHighBitDepth(boolean enabled) {
        this.ppmHighBitDepth = enabled;
        return this;
    }

    /**
     * LC-PolScope: the color map of the display-only orientation color image for this run
     * ({@code uniform}, {@code ppm} or {@code hsv}), sent as {@code --display-colormap}; it
     * overrides {@code reconstruction.display_colormap}. Null or blank sends nothing.
     */
    public AcquisitionCommandBuilder displayColormap(String colormap) {
        this.displayColormap = (colormap == null || colormap.isBlank()) ? null : colormap;
        return this;
    }

    /**
     * LC-PolScope: the retardance shown at full brightness in the orientation color image for
     * this run, sent as {@code --display-ceiling-nm}; it overrides
     * {@code reconstruction.display_retardance_ceiling_nm}. Null, or anything not above 0,
     * sends nothing.
     */
    public AcquisitionCommandBuilder displayCeilingNm(Double ceilingNm) {
        this.displayCeilingNm = (ceilingNm == null || !(ceilingNm > 0) || ceilingNm.isInfinite()) ? null : ceilingNm;
        return this;
    }

    /**
     * Sets the preferred tile index for the first autofocus position,
     * determined by scoring WSI tissue content at each tile location.
     *
     * @param tileIndex Index of the tile with best tissue for autofocus
     * @return this builder for method chaining
     */
    /**
     * How many focus points to measure before the tile loop, for the pre-scan focus
     * survey. Zero or unset leaves the flag off the command line entirely.
     */
    public AcquisitionCommandBuilder focusSurvey(int points) {
        this.focusSurveyPoints = points > 0 ? points : null;
        return this;
    }

    /**
     * Which tiles the survey should visit, chosen from the macro image for tissue
     * content and geometric spread. Optional: without it the server spreads its own
     * points over the tile grid and relies on its per-point tissue check.
     */
    public AcquisitionCommandBuilder focusSurveyTiles(List<Integer> tileIndices) {
        this.focusSurveyTiles = (tileIndices == null || tileIndices.isEmpty()) ? null : List.copyOf(tileIndices);
        return this;
    }

    public AcquisitionCommandBuilder preferredAfTile(int tileIndex) {
        this.preferredAfTile = tileIndex;
        return this;
    }

    /**
     * Every tile the macro image shows holding tissue, in acquisition order: the server's
     * autofocus allow-list. It never starts a focus search on a tile outside it -- not a planned
     * one, not a forced one, not a deferred one.
     *
     * <p>An empty list means scoring ran and no tile qualified; that is sent as
     * {@code --af-tissue-tiles none}, so the server can say so and search only the preferred
     * tile. Do not call this when scoring did not run: an absent flag leaves the server on its
     * distance-only planning, exactly as before.
     *
     * <p>Without it the server cannot tell glass from tissue (its own texture gate reads both
     * alike on the Flash4), so a sparse region gets many searches on bare glass. Each finds a
     * noise peak 44-63 um away and the nearest-seed logic spreads those Zs across the mosaic.
     */
    public AcquisitionCommandBuilder afTissueTiles(List<Integer> tileIndices) {
        this.afTissueTiles = tileIndices == null ? List.of() : List.copyOf(tileIndices);
        return this;
    }

    // ---- Inspection accessors used by the MDA writer integration ---------
    // These read-only accessors let MdaRequestBuilder turn an already-configured
    // command builder back into an MdaWriteRequest without duplicating the
    // upstream resolution logic. Reflection was rejected per project policy.

    /** Returns the per-channel acquisition sequence, or null if not set. */
    public List<ChannelExposure> getChannelExposures() {
        return channelExposures;
    }

    /** Returns the per-angle acquisition sequence, or null if not set. */
    public List<AngleExposure> getAngleExposures() {
        return angleExposures;
    }

    /** Returns the raw scan-type string (e.g. {@code "PPM"}, {@code "Fluorescence"}). */
    public String getScanType() {
        return scanType;
    }

    /** Returns true if Z-stack acquisition was enabled via {@link #enableZStack(double, double, double)}. */
    public boolean isZStackEnabled() {
        return zStackEnabled;
    }

    /** Returns the Z-stack start position in micrometers, or null if Z-stack disabled. */
    public Double getZStart() {
        return zStart;
    }

    /** Returns the Z-stack end position in micrometers, or null if Z-stack disabled. */
    public Double getZEnd() {
        return zEnd;
    }

    /** Returns the Z-stack step size in micrometers, or null if Z-stack disabled. */
    public Double getZStep() {
        return zStep;
    }

    /** Returns the per-tile snap-loop inner axis ({@code "z"}, {@code "channel"}, {@code "angle"}), or null. */
    public String getInnerAxis() {
        return innerAxis;
    }

    /** Returns the number of timepoints (>= 1; 1 disables time-lapse). */
    public int getTimepoints() {
        return timepoints;
    }

    /** Returns the inter-timepoint interval in seconds. */
    public double getIntervalSec() {
        return intervalSec;
    }

    /**
     * Gets the enhanced scan type that includes magnification from the objective.
     * If no objective is set, magnification cannot be extracted, or scan type is already enhanced,
     * returns the original scanType.
     *
     * @return Enhanced scan type with magnification (e.g., "ppm_20x_1")
     */
    public String getModalityFolder() {
        if (objective == null) {
            logger.debug("No objective set, using original scan type: {}", scanType);
            return scanType;
        }

        // Check if scan type is already enhanced (contains magnification pattern like "10x", "20x")
        if (scanType != null && scanType.matches(".*\\d+x.*")) {
            logger.debug("Scan type already enhanced, using as-is: {}", scanType);
            return scanType;
        }

        return ObjectiveUtils.createEnhancedFolderName(scanType, objective);
    }

    /**
     * Validates that all required parameters are set
     */
    private void validate() {
        List<String> missing = new ArrayList<>();

        if (yamlPath == null || yamlPath.isEmpty()) missing.add("yamlPath");
        if (projectsFolder == null || projectsFolder.isEmpty()) missing.add("projectsFolder");
        if (sampleLabel == null || sampleLabel.isEmpty()) missing.add("sampleLabel");
        if (scanType == null || scanType.isEmpty()) missing.add("scanType");
        if (regionName == null || regionName.isEmpty()) missing.add("regionName");

        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing required parameters: " + String.join(", ", missing));
        }
    }

    /**
     * Builds the message string for socket communication
     * @return Message string with flag-based format
     */
    /** Safe Z for the Stage Map's insert and the active modality, or null when none is declared. */
    private static Double safeZForMountedInsert(String yamlPath) {
        try {
            String insertId = qupath.ext.qpsc.preferences.PersistentPreferences.getStageMapInsert();
            String modality = qupath.ext.qpsc.state.ModalityState.getInstance().getModality();
            return qupath.ext.qpsc.config.MicroscopeConfigManager.getInstance(yamlPath)
                    .getSafeZUm(insertId, modality);
        } catch (RuntimeException e) {
            logger.warn("Could not resolve the safe Z for the acquisition: {}", e.getMessage());
            return null;
        }
    }

    public String buildSocketMessage() {
        validate();

        List<String> args = new ArrayList<>();

        // Add required parameters with flags (use enhanced scan type with magnification)
        String modalityFolder = getModalityFolder();
        args.addAll(Arrays.asList(
                "--yaml", yamlPath,
                "--projects", projectsFolder,
                "--sample", sampleLabel,
                "--scan-type", modalityFolder,
                "--region", regionName));

        // Add hardware parameters (should be before optional params)
        if (objective != null && detector != null && pixelSize != null) {
            args.addAll(Arrays.asList(
                    "--objective", objective,
                    "--detector", detector,
                    "--pixel-size", String.valueOf(pixelSize)));
        }

        if (batchAcquire) {
            args.add("--batch-acquire");
        }

        // Dedicated focus channel: autofocus applies this channel itself. Emitted
        // regardless of whether it is one of the acquired channels -- focusing on a
        // bright channel while imaging dim ones is the point of the option.
        if (afChannelId != null && !afChannelId.isBlank()) {
            args.add("--af-channel");
            args.add(afChannelId);
            if (afChannelExposureMs != null && afChannelExposureMs > 0) {
                args.add("--af-channel-exposure");
                args.add(String.valueOf(afChannelExposureMs));
            }
            if (afChannelIntensity != null) {
                args.add("--af-channel-intensity");
                args.add(String.valueOf(afChannelIntensity));
            }
            logger.info(
                    "Dedicated focus channel: {} (exposure {} ms, intensity {})",
                    afChannelId,
                    afChannelExposureMs,
                    afChannelIntensity);
        }

        // Defensive: catch upstream regressions where both resolution paths return
        // empty. A channel-based modality whose channel library failed to load would
        // otherwise silently fall through to the angle branch, emit a bogus single
        // "(0.0)" exposure, and the server would run the single-snap path.
        // Surface it as a clear build failure.
        boolean hasChannels = channelExposures != null && !channelExposures.isEmpty();
        boolean hasAngles = angleExposures != null && !angleExposures.isEmpty();
        if (!hasChannels && !hasAngles) {
            logger.warn(
                    "Building acquisition command with NO channels and NO angles -- "
                            + "upstream resolution returned both empty. Server will run the legacy "
                            + "single-snap path. scanType='{}'",
                    scanType);
        }

        // Channel-based modalities (widefield IF) take precedence over angles:
        // emit --channels and --channel-exposures, skip the angle block entirely.
        boolean channelBased = hasChannels;
        if (channelBased) {
            String channelsStr = channelExposures.stream()
                    .map(ChannelExposure::channelId)
                    .collect(Collectors.joining(",", "(", ")"));
            String channelExposuresStr = channelExposures.stream()
                    .map(ce -> String.valueOf(ce.exposureMs()))
                    .collect(Collectors.joining(",", "(", ")"));
            args.add("--channels");
            args.add(channelsStr);
            args.add("--channel-exposures");
            args.add(channelExposuresStr);
            logger.debug(
                    "Channel-based acquisition: {} channels, exposures {}",
                    channelExposures.size(),
                    channelExposuresStr);

            // Focus channel: emit only when set AND the named channel is one
            // of the acquired channels (defensive). Python uses this to apply
            // the channel's hardware state before the AF snap.
            if (focusChannelId != null && !focusChannelId.isBlank()) {
                boolean focusInList = channelExposures.stream().anyMatch(ce -> focusChannelId.equals(ce.channelId()));
                if (focusInList) {
                    args.add("--focus-channel");
                    args.add(focusChannelId);
                    logger.debug("Focus channel: {}", focusChannelId);
                } else {
                    logger.warn(
                            "Focus channel '{}' not in acquired channels {}; omitting --focus-channel flag",
                            focusChannelId,
                            channelExposures.stream()
                                    .map(ChannelExposure::channelId)
                                    .toList());
                }
            }

            // Per-channel intensity overrides. Emit only channels that actually
            // appear in the selected acquisition sequence, so the flag stays
            // tight and order-aligned with --channels.
            if (channelIntensityOverrides != null && !channelIntensityOverrides.isEmpty()) {
                List<String> intensityEntries = new ArrayList<>();
                for (ChannelExposure ce : channelExposures) {
                    Double override = channelIntensityOverrides.get(ce.channelId());
                    if (override != null) {
                        intensityEntries.add(ce.channelId() + "=" + override);
                    }
                }
                if (!intensityEntries.isEmpty()) {
                    String intensityStr = "(" + String.join(",", intensityEntries) + ")";
                    args.add("--channel-intensities");
                    args.add(intensityStr);
                    logger.debug("Channel intensity overrides: {}", intensityStr);
                }
            }
        }

        // Autofocus strategy override. Emitted regardless of channel vs angle
        // path so the Python v2 loader picks it up on both modality kinds.
        if (afStrategy != null && !afStrategy.isBlank()) {
            args.add("--af-strategy");
            args.add(afStrategy);
            logger.debug("Autofocus strategy override: {}", afStrategy);
        }

        if (backgroundDrift != null) {
            args.add("--bg-drift");
            args.add(backgroundDrift ? "on" : "off");
            if (backgroundDrift) {
                args.add("--bg-drift-interval-min");
                args.add(String.format(Locale.ROOT, "%.2f", backgroundDriftIntervalMin));
            }
        }

        // Autofocus method benchmark: every tile times sweep + streaming AF
        // and applies neither. Flag-only (no value), like --af-disabled.
        if (afBenchmark) {
            args.add("--af-benchmark");
            logger.info("Autofocus method benchmark enabled (--af-benchmark)");
        }

        // Add angle/exposure parameters (skipped when channel-based)
        if (!channelBased && angleExposures != null && !angleExposures.isEmpty()) {
            if (nonRotation) {
                // Non-rotation modality (BF, fluorescence): send only the
                // exposure from the first entry, omit --angles. Python side
                // treats empty --angles as single-image-per-tile.
                double exposureMs = angleExposures.get(0).exposureMs();
                args.add("--exposures");
                args.add("(" + exposureMs + ")");
                logger.debug("Non-rotation acquisition: sending exposure {} ms without --angles", exposureMs);
            } else {
                // Rotation modality (PPM, etc.): send both lists in lockstep.
                String anglesStr = angleExposures.stream()
                        .map(ae -> String.valueOf(ae.ticks()))
                        .collect(Collectors.joining(",", "(", ")"));
                args.add("--angles");
                args.add(anglesStr);

                String exposuresStr = angleExposures.stream()
                        .map(ae -> String.valueOf(ae.exposureMs()))
                        .collect(Collectors.joining(",", "(", ")"));
                args.add("--exposures");
                args.add(exposuresStr);
            }
        }

        // Add background correction parameters
        if (backgroundCorrectionEnabled) {
            args.addAll(Arrays.asList("--bg-correction", "true"));
            String unsupported = unsupportedBackgroundMethod(backgroundCorrectionMethod);
            if (unsupported != null) {
                throw new IllegalArgumentException(unsupported);
            }
            if (backgroundCorrectionMethod != null) {
                args.addAll(Arrays.asList("--bg-method", backgroundCorrectionMethod));
            }
            if (backgroundCorrectionFolder != null) {
                args.addAll(Arrays.asList("--bg-folder", backgroundCorrectionFolder));
            }
            if (backgroundProfile != null) {
                args.addAll(Arrays.asList("--bg-profile", backgroundProfile));
            }
            // Add disabled angles if any
            if (!backgroundCorrectionDisabledAngles.isEmpty()) {
                String disabledAnglesStr = backgroundCorrectionDisabledAngles.stream()
                        .map(angle -> String.valueOf(angle))
                        .collect(Collectors.joining(",", "(", ")"));
                args.addAll(Arrays.asList("--bg-disabled-angles", disabledAnglesStr));
            }
        }

        if (flatfieldFolder != null) {
            args.addAll(Arrays.asList("--flatfield-folder", flatfieldFolder));
        }

        // Add white balance mode (single source of truth)
        if (wbMode != null) {
            args.addAll(Arrays.asList("--wb-mode", wbMode));
        }
        // The background profile's white balance for that mode (white_balance.yml in this
        // folder); absent, the server uses the scope-wide calibration.
        if (wbFolder != null && wbMode != null && !"off".equals(wbMode)) {
            args.addAll(Arrays.asList("--wb-folder", wbFolder));
        }

        // Add autofocus parameters
        if (autofocusNTiles != null && autofocusNSteps != null && autofocusSearchRange != null) {
            args.addAll(Arrays.asList(
                    "--af-tiles", String.valueOf(autofocusNTiles),
                    "--af-steps", String.valueOf(autofocusNSteps),
                    "--af-range", String.valueOf(autofocusSearchRange)));
        } else if (qupath.ext.qpsc.preferences.AutofocusPolicy.offForAcquisition()) {
            // Explicit signal so the server skips _configure_autofocus,
            // pre-acquisition AF, and every per-tile drift check. Without
            // this, dropping the triplet just made the server fall back to
            // YAML defaults and continue running AF normally.
            args.add("--af-disabled");
        }

        // Focus surface: fit a plane through this region's autofocus results and judge
        // each new one against it. Read straight from the preference, like
        // --af-disabled above, and emitted only when opted in, so an unchanged rig's
        // command line stays byte-identical. Pointless with autofocus off -- there
        // would be no measurements to fit -- so it is not sent in that case.
        String focusSurfaceMode = QPPreferenceDialog.getFocusSurfaceMode();
        if (!"off".equals(focusSurfaceMode) && !qupath.ext.qpsc.preferences.AutofocusPolicy.offForAcquisition()) {
            args.addAll(Arrays.asList("--focus-surface", focusSurfaceMode));
        }

        // Independent of the above: the operator has already focused, so the
        // server adopts the current Z instead of driving to the first diagonal
        // AF position and sweeping for a focus it was handed. Per-tile AF is
        // untouched, so drift is still corrected.
        if (sampleAlreadyInFocus) {
            args.add("--af-skip-initial");
        }

        // Add save-raw flag if enabled in preferences
        if (QPPreferenceDialog.getSaveRawTilesProperty()) {
            args.addAll(Arrays.asList("--save-raw", "true"));
        }

        // Add processing pipeline
        if (!processingSteps.isEmpty()) {
            String pipelineStr = processingSteps.stream().collect(Collectors.joining(",", "(", ")"));
            args.addAll(Arrays.asList("--processing", pipelineStr));
        }

        // Add laser scanning parameters
        if (laserPower != null) {
            args.addAll(Arrays.asList("--laser-power", String.valueOf(laserPower)));
        }

        if (laserWavelength != null) {
            args.addAll(Arrays.asList("--laser-wavelength", String.valueOf(laserWavelength)));
        }

        if (dwellTime != null) {
            args.addAll(Arrays.asList("--dwell-time", String.valueOf(dwellTime)));
        }

        if (averaging != null && averaging > 1) {
            args.addAll(Arrays.asList("--averaging", String.valueOf(averaging)));
        }

        // Add Z-stack parameters
        if (zStackEnabled) {
            args.add("--z-stack");
            args.addAll(Arrays.asList("--z-start", String.valueOf(zStart)));
            args.addAll(Arrays.asList("--z-end", String.valueOf(zEnd)));
            args.addAll(Arrays.asList("--z-step", String.valueOf(zStep)));
            if (zCenter != null) {
                args.addAll(Arrays.asList("--z-center", String.valueOf(zCenter)));
            }
        }
        if (zPixelSize != null) {
            args.addAll(Arrays.asList("--z-pixel-size", String.valueOf(zPixelSize)));
        }
        if (zStackEnabled && zProjection != null && !zProjection.isEmpty()) {
            args.addAll(Arrays.asList("--z-projection", zProjection));
            // EDF tuning rides along only with EDF. Emitting it for other
            // projections would be noise the server ignores, and would break
            // the byte-identical guarantee for unrelated callers.
            if ("edf".equals(zProjection)) {
                if (edfMetric != null && !edfMetric.isEmpty()) {
                    args.addAll(Arrays.asList("--edf-metric", edfMetric));
                }
                if (edfWindow != null) {
                    args.addAll(Arrays.asList("--edf-window", String.valueOf(edfWindow)));
                }
                if (edfIndexSmooth != null) {
                    args.addAll(Arrays.asList("--edf-index-smooth", String.valueOf(edfIndexSmooth)));
                }
            }
        }
        // Loop-order toggle: only emit when explicitly set. Omission keeps
        // wire-format byte-identical with pre-toggle builds for callers that
        // don't care about loop ordering.
        if (innerAxis != null && !innerAxis.isEmpty()) {
            args.addAll(Arrays.asList("--inner-axis", innerAxis));
        }

        // Add Z-focus hint from tilt prediction model
        if (hintZ != null) {
            args.addAll(Arrays.asList("--hint-z", String.format(Locale.ROOT, "%.2f", hintZ)));
        }
        String reference = zReferenceArgument(zReference);
        if (reference != null) {
            args.addAll(Arrays.asList("--z-reference", reference));
        }
        if (zLimit != null && Double.isFinite(zLimit)) {
            args.addAll(Arrays.asList("--z-limit", String.format(Locale.ROOT, "%.2f", zLimit)));
        }

        // The server retracts to the safe Z at the end of each acquisition, but its YAML
        // cannot say which insert is mounted, so send the value for this insert and modality
        // (falling back to the scope-level stage.safe_z_um, as getSafeZUm does).
        Double safeZ = safeZForMountedInsert(yamlPath);
        if (safeZ != null) {
            args.addAll(Arrays.asList("--safe-z", String.format(Locale.ROOT, "%.2f", safeZ)));
        }

        // Add birefringence minimum intensity threshold
        if (birefMinIntensity != null) {
            args.addAll(Arrays.asList("--biref-min-intensity", String.valueOf(birefMinIntensity)));
        }

        // Add opt-in high-bit-depth PPM capture flag (only when explicitly enabled)
        if (Boolean.TRUE.equals(ppmHighBitDepth)) {
            args.addAll(Arrays.asList("--ppm-high-bit-depth", "true"));
        }

        if (displayColormap != null) {
            args.addAll(Arrays.asList("--display-colormap", displayColormap));
        }
        if (displayCeilingNm != null) {
            args.addAll(Arrays.asList(
                    "--display-ceiling-nm", String.format(java.util.Locale.ROOT, "%.3f", displayCeilingNm)));
        }

        // Add preferred AF tile from WSI tissue scoring
        if (preferredAfTile != null) {
            args.addAll(Arrays.asList("--preferred-af-tile", String.valueOf(preferredAfTile)));
        }

        // The autofocus allow-list. Absent when the macro image was not scored; "none" when it
        // was and no tile qualified, so the server can tell the two apart.
        if (afTissueTiles != null) {
            args.addAll(Arrays.asList(
                    "--af-tissue-tiles",
                    afTissueTiles.isEmpty()
                            ? "none"
                            : afTissueTiles.stream().map(String::valueOf).collect(Collectors.joining(","))));
        }

        // Pre-scan focus survey. Only emitted when opted in, so an unchanged rig's
        // command line is byte-identical.
        if (focusSurveyPoints != null) {
            args.addAll(Arrays.asList("--focus-survey", String.valueOf(focusSurveyPoints)));
            if (focusSurveyTiles != null) {
                args.addAll(Arrays.asList(
                        "--focus-survey-tiles",
                        focusSurveyTiles.stream().map(String::valueOf).collect(Collectors.joining(","))));
            }
        }

        // Add time-lapse + output-format flags (Z-stack + time-lapse refactor).
        // Only emit when non-default so existing single-snap command lines
        // remain byte-identical to pre-refactor output. Python side applies
        // the same defaults (timepoints=1, interval=0, output_format='ome-per-t')
        // when the flags are absent.
        if (timepoints > 1) {
            args.addAll(Arrays.asList("--timepoints", String.valueOf(timepoints)));
        }
        if (intervalSec > 0.0) {
            args.addAll(Arrays.asList("--interval", String.valueOf(intervalSec)));
        }
        if (timepoints > 1 && timeProjection != null && !"none".equals(timeProjection)) {
            args.addAll(Arrays.asList("--t-projection", timeProjection));
        }
        if (timepoints > 1 && timeOrder != null && !"region".equals(timeOrder)) {
            args.addAll(Arrays.asList("--t-order", timeOrder));
        }
        if (outputFormat != null) {
            args.addAll(Arrays.asList("--output-format", outputFormat.toWireValue()));
        }

        // Join with spaces, properly quoting arguments
        String message = args.stream()
                .map(arg -> {
                    // For Windows paths, replace backslashes with forward slashes
                    if (arg.contains("\\")) {
                        arg = arg.replace("\\", "/");
                    }

                    // Quote arguments that contain spaces or special characters
                    if (arg.contains(" ") || arg.contains("(") || arg.contains(")") || arg.contains(",")) {
                        return "\"" + arg + "\"";
                    }
                    return arg;
                })
                .collect(Collectors.joining(" "));

        logger.info("Built socket message: {}", message);
        return message;
    }
}
