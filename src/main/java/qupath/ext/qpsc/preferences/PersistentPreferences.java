package qupath.ext.qpsc.preferences;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.StringProperty;
import qupath.lib.gui.prefs.PathPrefs;

/**
 * PersistentPreferences
 *
 * <p>Helper for storing extension specific settings that should not appear
 * in the main QuPath Preferences UI.
 *   - Wraps JavaFX Properties in a singleton for easy access.
 */
public class PersistentPreferences {

    // ================== SAMPLE/PROJECT SETTINGS ==================
    private static final StringProperty slideLabelSaved =
            PathPrefs.createPersistentPreference("SlideLabel", "First_Test");

    public static String getSlideLabel() {
        return slideLabelSaved.getValue();
    }

    public static void setSlideLabel(final String slideLabel) {
        slideLabelSaved.setValue(slideLabel);
    }

    private static final StringProperty selectedScannerProperty =
            PathPrefs.createPersistentPreference("selectedScanner", "Generic");

    public static StringProperty selectedScannerProperty() {
        return selectedScannerProperty;
    }

    public static String getSelectedScanner() {
        return selectedScannerProperty.get();
    }

    public static void setSelectedScanner(String scanner) {
        selectedScannerProperty.set(scanner);
    }

    /** Last insert selected in the Stage Map (its id), so it is restored across sessions. */
    private static final StringProperty stageMapInsertProperty =
            PathPrefs.createPersistentPreference("stageMapInsert", "");

    public static String getStageMapInsert() {
        return stageMapInsertProperty.get();
    }

    public static void setStageMapInsert(String insertId) {
        stageMapInsertProperty.set(insertId == null ? "" : insertId);
    }

    /**
     * The Stage Map's "Slide in holder" captions as it last worked them out from the picture, one
     * line per microscope and insert; read and written through
     * {@code LightPathModel.knownPlacementCaptions} / {@code rememberPlacementCaptions}.
     */
    private static final StringProperty placementCaptionsProperty =
            PathPrefs.createPersistentPreference("stageMapPlacementCaptions", "");

    public static String getPlacementCaptions() {
        return placementCaptionsProperty.get();
    }

    public static void setPlacementCaptions(String store) {
        placementCaptionsProperty.set(store == null ? "" : store);
    }

    /**
     * Program QPSC runs to start the microscope command server for the demo microscope: the
     * {@code microscope-command-server} executable from the Python environment that holds the
     * QPSC packages, or the repository's {@code start_server.bat}. Empty means "whatever is on
     * the PATH". Set from the dialog that appears when the server could not be started.
     */
    private static final StringProperty serverLauncherProperty =
            PathPrefs.createPersistentPreference("qpscServerLauncher", "");

    public static String getServerLauncher() {
        return serverLauncherProperty.get();
    }

    public static void setServerLauncher(String path) {
        serverLauncherProperty.set(path == null ? "" : path);
    }

    /** The launcher preference itself, for the preferences pane. */
    public static StringProperty serverLauncherProperty() {
        return serverLauncherProperty;
    }

    /** Last "Rotate all slides" value (deg) in the Multi-Slide dialog -- slides are usually
     * mounted the same way, so it is restored across sessions. */
    private static final StringProperty multiSlideRotateAllProperty =
            PathPrefs.createPersistentPreference("multiSlideRotateAll", "0");

    public static int getMultiSlideRotateAll() {
        try {
            return Integer.parseInt(multiSlideRotateAllProperty.get());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static void setMultiSlideRotateAll(int deg) {
        multiSlideRotateAllProperty.set(Integer.toString(deg));
    }

    // ---- Multi-slide alignment-step advanced toggles (additive; default ON) ----

    /** When true, autofocus fires automatically after the stage reaches each slot, before
     * the operator aligns. Reuses the Live Viewer autofocus (honoring LiveViewerAutofocusMethod). */
    private static final BooleanProperty multiSlideAutofocusOnJumpProperty =
            PathPrefs.createPersistentPreference("multiSlideAutofocusOnJump", true);

    public static boolean isMultiSlideAutofocusOnJump() {
        return multiSlideAutofocusOnJumpProperty.get();
    }

    public static void setMultiSlideAutofocusOnJump(boolean enabled) {
        multiSlideAutofocusOnJumpProperty.set(enabled);
    }

    public static BooleanProperty multiSlideAutofocusOnJumpProperty() {
        return multiSlideAutofocusOnJumpProperty;
    }

    /** When true, an alignment step start zooms the Stage Map to the green tissue box automatically. */
    private static final BooleanProperty multiSlideZoomToTissueOnAlignStartProperty =
            PathPrefs.createPersistentPreference("multiSlideZoomToTissueOnAlignStart", true);

    public static boolean isMultiSlideZoomToTissueOnAlignStart() {
        return multiSlideZoomToTissueOnAlignStartProperty.get();
    }

    public static void setMultiSlideZoomToTissueOnAlignStart(boolean enabled) {
        multiSlideZoomToTissueOnAlignStartProperty.set(enabled);
    }

    public static BooleanProperty multiSlideZoomToTissueOnAlignStartProperty() {
        return multiSlideZoomToTissueOnAlignStartProperty;
    }

    // ================== BOUNDING BOX WORKFLOW ==================
    private static final StringProperty boundingBoxString =
            PathPrefs.createPersistentPreference("BoundingBox", "27000,7000,20000,10000");

    private static final StringProperty boundingBoxWidthSaved =
            PathPrefs.createPersistentPreference("BoundingBoxWidth", "2000");

    private static final StringProperty boundingBoxHeightSaved =
            PathPrefs.createPersistentPreference("BoundingBoxHeight", "2000");

    private static final StringProperty boundingBoxCenterXSaved =
            PathPrefs.createPersistentPreference("BoundingBoxCenterX", "");

    private static final StringProperty boundingBoxCenterYSaved =
            PathPrefs.createPersistentPreference("BoundingBoxCenterY", "");

    public static String getBoundingBoxString() {
        return boundingBoxString.getValue();
    }

    public static void setBoundingBoxString(final String boundingBox) {
        boundingBoxString.setValue(boundingBox);
    }

    public static String getBoundingBoxWidth() {
        return boundingBoxWidthSaved.getValue();
    }

    public static void setBoundingBoxWidth(final String width) {
        boundingBoxWidthSaved.setValue(width);
    }

    public static String getBoundingBoxHeight() {
        return boundingBoxHeightSaved.getValue();
    }

    public static void setBoundingBoxHeight(final String height) {
        boundingBoxHeightSaved.setValue(height);
    }

    public static String getBoundingBoxCenterX() {
        return boundingBoxCenterXSaved.getValue();
    }

    public static void setBoundingBoxCenterX(final String x) {
        boundingBoxCenterXSaved.setValue(x);
    }

    public static String getBoundingBoxCenterY() {
        return boundingBoxCenterYSaved.getValue();
    }

    public static void setBoundingBoxCenterY(final String y) {
        boundingBoxCenterYSaved.setValue(y);
    }

    // ================== GREEN BOX DETECTION PARAMETERS ==================
    private static final StringProperty greenThresholdSaved =
            PathPrefs.createPersistentPreference("GreenBoxThreshold", "0.4");

    private static final StringProperty greenSaturationMinSaved =
            PathPrefs.createPersistentPreference("GreenBoxSaturationMin", "0.3");

    private static final StringProperty greenBrightnessMinSaved =
            PathPrefs.createPersistentPreference("GreenBoxBrightnessMin", "0.3");

    private static final StringProperty greenBrightnessMaxSaved =
            PathPrefs.createPersistentPreference("GreenBoxBrightnessMax", "0.9");

    private static final StringProperty greenHueMinSaved =
            PathPrefs.createPersistentPreference("GreenBoxHueMin", "0.25");

    private static final StringProperty greenHueMaxSaved =
            PathPrefs.createPersistentPreference("GreenBoxHueMax", "0.42");

    private static final StringProperty greenEdgeThicknessSaved =
            PathPrefs.createPersistentPreference("GreenBoxEdgeThickness", "3");

    private static final StringProperty greenMinBoxWidthSaved =
            PathPrefs.createPersistentPreference("GreenBoxMinWidth", "20");

    private static final StringProperty greenMinBoxHeightSaved =
            PathPrefs.createPersistentPreference("GreenBoxMinHeight", "20");

    public static double getGreenThreshold() {
        return Double.parseDouble(greenThresholdSaved.getValue());
    }

    public static void setGreenThreshold(final double threshold) {
        greenThresholdSaved.setValue(String.valueOf(threshold));
    }

    public static double getGreenSaturationMin() {
        return Double.parseDouble(greenSaturationMinSaved.getValue());
    }

    public static void setGreenSaturationMin(final double saturation) {
        greenSaturationMinSaved.setValue(String.valueOf(saturation));
    }

    public static double getGreenBrightnessMin() {
        return Double.parseDouble(greenBrightnessMinSaved.getValue());
    }

    public static void setGreenBrightnessMin(final double brightness) {
        greenBrightnessMinSaved.setValue(String.valueOf(brightness));
    }

    public static double getGreenBrightnessMax() {
        return Double.parseDouble(greenBrightnessMaxSaved.getValue());
    }

    public static void setGreenBrightnessMax(final double brightness) {
        greenBrightnessMaxSaved.setValue(String.valueOf(brightness));
    }

    public static double getGreenHueMin() {
        return Double.parseDouble(greenHueMinSaved.getValue());
    }

    public static void setGreenHueMin(final double hue) {
        greenHueMinSaved.setValue(String.valueOf(hue));
    }

    public static double getGreenHueMax() {
        return Double.parseDouble(greenHueMaxSaved.getValue());
    }

    public static void setGreenHueMax(final double hue) {
        greenHueMaxSaved.setValue(String.valueOf(hue));
    }

    public static int getGreenEdgeThickness() {
        return Integer.parseInt(greenEdgeThicknessSaved.getValue());
    }

    public static void setGreenEdgeThickness(final int thickness) {
        greenEdgeThicknessSaved.setValue(String.valueOf(thickness));
    }

    public static int getGreenMinBoxWidth() {
        return Integer.parseInt(greenMinBoxWidthSaved.getValue());
    }

    public static void setGreenMinBoxWidth(final int width) {
        greenMinBoxWidthSaved.setValue(String.valueOf(width));
    }

    public static int getGreenMinBoxHeight() {
        return Integer.parseInt(greenMinBoxHeightSaved.getValue());
    }

    public static void setGreenMinBoxHeight(final int height) {
        greenMinBoxHeightSaved.setValue(String.valueOf(height));
    }

    // ================== TISSUE DETECTION PARAMETERS ==================
    private static final StringProperty tissueMethodSaved =
            PathPrefs.createPersistentPreference("TissueDetectionMethod", "COLOR_DECONVOLUTION");

    private static final StringProperty tissueMinRegionSizeSaved =
            PathPrefs.createPersistentPreference("TissueMinRegionSize", "50000");

    private static final StringProperty tissuePercentileSaved =
            PathPrefs.createPersistentPreference("TissuePercentile", "0.5");

    private static final StringProperty tissueFixedThresholdSaved =
            PathPrefs.createPersistentPreference("TissueFixedThreshold", "128");

    private static final StringProperty tissueEosinThresholdSaved =
            PathPrefs.createPersistentPreference("TissueEosinThreshold", "0.15");

    private static final StringProperty tissueHematoxylinThresholdSaved =
            PathPrefs.createPersistentPreference("TissueHematoxylinThreshold", "0.15");

    private static final StringProperty tissueSaturationThresholdSaved =
            PathPrefs.createPersistentPreference("TissueSaturationThreshold", "0.1");

    private static final StringProperty tissueBrightnessMinSaved =
            PathPrefs.createPersistentPreference("TissueBrightnessMin", "0.6");

    private static final StringProperty tissueBrightnessMaxSaved =
            PathPrefs.createPersistentPreference("TissueBrightnessMax", "0.8");

    public static String getTissueDetectionMethod() {
        return tissueMethodSaved.getValue();
    }

    public static void setTissueDetectionMethod(final String method) {
        tissueMethodSaved.setValue(method);
    }

    public static int getTissueMinRegionSize() {
        return Integer.parseInt(tissueMinRegionSizeSaved.getValue());
    }

    public static void setTissueMinRegionSize(final int size) {
        tissueMinRegionSizeSaved.setValue(String.valueOf(size));
    }

    public static double getTissuePercentile() {
        return Double.parseDouble(tissuePercentileSaved.getValue());
    }

    public static void setTissuePercentile(final double percentile) {
        tissuePercentileSaved.setValue(String.valueOf(percentile));
    }

    public static int getTissueFixedThreshold() {
        return Integer.parseInt(tissueFixedThresholdSaved.getValue());
    }

    public static void setTissueFixedThreshold(final int threshold) {
        tissueFixedThresholdSaved.setValue(String.valueOf(threshold));
    }

    public static double getTissueEosinThreshold() {
        return Double.parseDouble(tissueEosinThresholdSaved.getValue());
    }

    public static void setTissueEosinThreshold(final double threshold) {
        tissueEosinThresholdSaved.setValue(String.valueOf(threshold));
    }

    public static double getTissueHematoxylinThreshold() {
        return Double.parseDouble(tissueHematoxylinThresholdSaved.getValue());
    }

    public static void setTissueHematoxylinThreshold(final double threshold) {
        tissueHematoxylinThresholdSaved.setValue(String.valueOf(threshold));
    }

    public static double getTissueSaturationThreshold() {
        return Double.parseDouble(tissueSaturationThresholdSaved.getValue());
    }

    public static void setTissueSaturationThreshold(final double threshold) {
        tissueSaturationThresholdSaved.setValue(String.valueOf(threshold));
    }

    public static double getTissueBrightnessMin() {
        return Double.parseDouble(tissueBrightnessMinSaved.getValue());
    }

    public static void setTissueBrightnessMin(final double brightness) {
        tissueBrightnessMinSaved.setValue(String.valueOf(brightness));
    }

    public static double getTissueBrightnessMax() {
        return Double.parseDouble(tissueBrightnessMaxSaved.getValue());
    }

    public static void setTissueBrightnessMax(final double brightness) {
        tissueBrightnessMaxSaved.setValue(String.valueOf(brightness));
    }

    // Artifact filter parameters (inspired by LazySlide, Zheng et al. 2026, Nature Methods)
    private static final StringProperty tissueArtifactFilterEnabledSaved =
            PathPrefs.createPersistentPreference("TissueArtifactFilterEnabled", "true");

    private static final StringProperty tissueTwoPassRefineSaved =
            PathPrefs.createPersistentPreference("TissueTwoPassRefine", "false");

    private static final StringProperty tissueMedianKernelSaved =
            PathPrefs.createPersistentPreference("TissueMedianKernel", "17");

    private static final StringProperty tissueMorphCloseKernelSaved =
            PathPrefs.createPersistentPreference("TissueMorphCloseKernel", "7");

    private static final StringProperty tissueMorphCloseIterSaved =
            PathPrefs.createPersistentPreference("TissueMorphCloseIter", "3");

    public static boolean isTissueArtifactFilterEnabled() {
        return Boolean.parseBoolean(tissueArtifactFilterEnabledSaved.getValue());
    }

    public static void setTissueArtifactFilterEnabled(final boolean enabled) {
        tissueArtifactFilterEnabledSaved.setValue(String.valueOf(enabled));
    }

    public static boolean isTissueTwoPassRefine() {
        return Boolean.parseBoolean(tissueTwoPassRefineSaved.getValue());
    }

    public static void setTissueTwoPassRefine(final boolean enabled) {
        tissueTwoPassRefineSaved.setValue(String.valueOf(enabled));
    }

    public static int getTissueMedianKernel() {
        return Integer.parseInt(tissueMedianKernelSaved.getValue());
    }

    public static void setTissueMedianKernel(final int kernel) {
        tissueMedianKernelSaved.setValue(String.valueOf(kernel));
    }

    public static int getTissueMorphCloseKernel() {
        return Integer.parseInt(tissueMorphCloseKernelSaved.getValue());
    }

    public static void setTissueMorphCloseKernel(final int kernel) {
        tissueMorphCloseKernelSaved.setValue(String.valueOf(kernel));
    }

    public static int getTissueMorphCloseIter() {
        return Integer.parseInt(tissueMorphCloseIterSaved.getValue());
    }

    public static void setTissueMorphCloseIter(final int iter) {
        tissueMorphCloseIterSaved.setValue(String.valueOf(iter));
    }

    // ================== EXISTING IMAGE WORKFLOW ==================
    /**
     * Macro-image pixel size, in microns per pixel.
     *
     * <p><b>Defaults to empty on purpose.</b> This is a measured property of
     * the slide scanner that produced the macro image, not a preference we
     * are entitled to pick. A non-empty default would make
     * {@code ExistingImageWorkflowV2}'s own null-or-empty guard unreachable, so the
     * workflow would silently use the default instead of the scanner's declared value
     * (the only shipped scanner config declares 81.0), a large error applied to every
     * coordinate derived from the macro image, with no warning.</p>
     *
     * <p>Empty means "not set", and callers must refuse rather than
     * substitute. {@code MicroscopeAlignmentWorkflow} shows the better
     * pattern: read {@code macro: pixel_size_um} from the selected scanner
     * config and fail with a remedy when it is absent.</p>
     */
    private static final StringProperty macroImagePixelSizeUm =
            PathPrefs.createPersistentPreference("macroImagePixelSizeInMicrons", "");

    public static String getMacroImagePixelSizeUm() {
        return macroImagePixelSizeUm.getValue();
    }

    public static void setMacroImagePixelSizeUm(final String macroPixelSize) {
        macroImagePixelSizeUm.setValue(macroPixelSize);
    }

    // ================== STITCHING RECOVERY ==================
    private static final StringProperty restitchParallelAngles =
            PathPrefs.createPersistentPreference("restitchParallelAngles", "true");

    public static boolean getRestitchParallelAngles() {
        return "true".equals(restitchParallelAngles.getValue());
    }

    public static void setRestitchParallelAngles(final boolean parallel) {
        restitchParallelAngles.setValue(String.valueOf(parallel));
    }

    // ================== METADATA PROPAGATION ==================
    private static final StringProperty metadataPropagationPrefixSaved =
            PathPrefs.createPersistentPreference("MetadataPropagationPrefix", "OCR");

    /**
     * Gets the prefix used to identify metadata keys that should be propagated
     * from parent images to child images during acquisition workflows.
     * Any metadata key starting with this prefix will be copied from the parent
     * image entry to newly acquired images.
     *
     * @return The metadata propagation prefix (default: "OCR")
     */
    public static String getMetadataPropagationPrefix() {
        return metadataPropagationPrefixSaved.getValue();
    }

    /**
     * Sets the prefix used to identify metadata keys that should be propagated.
     *
     * @param prefix The prefix to use (e.g., "OCR", "LIMS_", "custom_")
     */
    public static void setMetadataPropagationPrefix(final String prefix) {
        metadataPropagationPrefixSaved.setValue(prefix);
    }

    // ================== AUTOMATION SETTINGS ==================
    private static final StringProperty classListSaved =
            PathPrefs.createPersistentPreference("classList", "Tumor, Stroma, Immune");

    private static final StringProperty modalityForAutomationSaved =
            PathPrefs.createPersistentPreference("modalityForAutomation", "20x_bf");

    private static final StringProperty analysisScriptForAutomationSaved =
            PathPrefs.createPersistentPreference("analysisScriptForAutomation", "DetectROI.groovy");

    public static String getClassList() {
        return classListSaved.getValue();
    }

    public static void setClassList(final String classList) {
        classListSaved.setValue(classList);
    }

    public static String getModalityForAutomation() {
        return modalityForAutomationSaved.getValue();
    }

    public static void setModalityForAutomation(final String modality) {
        modalityForAutomationSaved.setValue(modality);
    }

    public static String getAnalysisScriptForAutomation() {
        return analysisScriptForAutomationSaved.getValue();
    }

    public static void setAnalysisScriptForAutomation(final String analysisScript) {
        analysisScriptForAutomationSaved.setValue(analysisScript);
    }

    // ================== SAMPLE SETUP DIALOG ==================
    private static final StringProperty lastSampleNameSaved =
            PathPrefs.createPersistentPreference("LastSampleName", "");

    private static final StringProperty lastModalitySaved = PathPrefs.createPersistentPreference("LastModality", "");

    private static final StringProperty lastObjectiveSaved = PathPrefs.createPersistentPreference("LastObjective", "");

    private static final StringProperty lastDetectorSaved = PathPrefs.createPersistentPreference("LastDetector", "");

    // Autofocus strategy override dropdown. Empty string = "use YAML default".
    // Saved values are the protocol strategy names (dense_texture, sparse_signal,
    // dark_field, manual_only); the dropdown display strings are translated
    // separately in the dialog.
    private static final StringProperty lastAfStrategySaved =
            PathPrefs.createPersistentPreference("LastAfStrategy", "");

    public static String getLastAfStrategy() {
        return lastAfStrategySaved.getValue();
    }

    public static void setLastAfStrategy(final String strategyName) {
        lastAfStrategySaved.setValue(strategyName == null ? "" : strategyName);
    }

    // Live Viewer autofocus method. Controls which autofocus the Live Viewer
    // "Autofocus" button runs: "STREAMING" (continuous-Z scan) or "SWEEP"
    // (stepped step-and-snap). Set via the radio buttons in the Autofocus
    // Configuration dialog. Per-install: each rig is a separate QuPath
    // install, so this naturally tracks per-microscope (e.g. STREAMING on
    // PPM, SWEEP on OWS3 where the stage cannot do slow continuous motion).
    private static final StringProperty liveViewerAutofocusMethodSaved =
            PathPrefs.createPersistentPreference("LiveViewerAutofocusMethod", "STREAMING");

    public static String getLiveViewerAutofocusMethod() {
        String v = liveViewerAutofocusMethodSaved.getValue();
        return "SWEEP".equals(v) ? "SWEEP" : "STREAMING";
    }

    public static void setLiveViewerAutofocusMethod(final String method) {
        liveViewerAutofocusMethodSaved.setValue("SWEEP".equals(method) ? "SWEEP" : "STREAMING");
    }

    // Per-channel intensity override persisted from the Live Viewer Camera tab.
    // Stored as a single delimited preference key so we can key by
    // (modality, channelId) without pre-declaring every combination. The
    // format is "modality1:channel1=value1;modality1:channel2=value2;..."
    // which keeps the preference system happy with one StringProperty.
    private static final StringProperty lastChannelIntensitiesSaved =
            PathPrefs.createPersistentPreference("LastChannelIntensities", "");

    public static Double getLastChannelIntensity(String modality, String channelId) {
        if (modality == null || channelId == null) return null;
        String blob = lastChannelIntensitiesSaved.getValue();
        if (blob == null || blob.isEmpty()) return null;
        String needle = modality + ":" + channelId + "=";
        for (String entry : blob.split(";")) {
            if (entry.startsWith(needle)) {
                try {
                    return Double.parseDouble(entry.substring(needle.length()));
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
        }
        return null;
    }

    public static void setLastChannelIntensity(String modality, String channelId, double value) {
        if (modality == null || channelId == null) return;
        String blob = lastChannelIntensitiesSaved.getValue();
        if (blob == null) blob = "";
        String key = modality + ":" + channelId + "=";
        java.util.List<String> rebuilt = new java.util.ArrayList<>();
        boolean replaced = false;
        for (String entry : blob.split(";")) {
            if (entry.isEmpty()) continue;
            if (entry.startsWith(key)) {
                rebuilt.add(key + value);
                replaced = true;
            } else {
                rebuilt.add(entry);
            }
        }
        if (!replaced) rebuilt.add(key + value);
        lastChannelIntensitiesSaved.setValue(String.join(";", rebuilt));
    }

    // Per-channel exposure override persisted from the Live Viewer Camera tab.
    // Same delimited-blob layout as the intensity store -- keyed by
    // (modality, channelId) so DAPI's exposure under Fluorescence vs BF_IF
    // can diverge.
    private static final StringProperty lastChannelExposuresSaved =
            PathPrefs.createPersistentPreference("LastChannelExposures", "");

    public static Double getLastChannelExposureMs(String modality, String channelId) {
        if (modality == null || channelId == null) return null;
        String blob = lastChannelExposuresSaved.getValue();
        if (blob == null || blob.isEmpty()) return null;
        String needle = modality + ":" + channelId + "=";
        for (String entry : blob.split(";")) {
            if (entry.startsWith(needle)) {
                try {
                    return Double.parseDouble(entry.substring(needle.length()));
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
        }
        return null;
    }

    public static void setLastChannelExposureMs(String modality, String channelId, double value) {
        if (modality == null || channelId == null) return;
        String blob = lastChannelExposuresSaved.getValue();
        if (blob == null) blob = "";
        String key = modality + ":" + channelId + "=";
        java.util.List<String> rebuilt = new java.util.ArrayList<>();
        boolean replaced = false;
        for (String entry : blob.split(";")) {
            if (entry.isEmpty()) continue;
            if (entry.startsWith(key)) {
                rebuilt.add(key + value);
                replaced = true;
            } else {
                rebuilt.add(entry);
            }
        }
        if (!replaced) rebuilt.add(key + value);
        lastChannelExposuresSaved.setValue(String.join(";", rebuilt));
    }

    // Last focus channel id (no modality scoping -- single value, the
    // BoundingBox workflow picks it up via this one key). Used by the
    // Live Viewer Camera tab's per-channel preview radio.
    private static final StringProperty lastFocusChannelIdSaved =
            PathPrefs.createPersistentPreference("LastFocusChannelId", "");

    public static String getLastFocusChannelId() {
        String v = lastFocusChannelIdSaved.getValue();
        return (v == null || v.isEmpty()) ? null : v;
    }

    public static void setLastFocusChannelId(String channelId) {
        lastFocusChannelIdSaved.setValue(channelId == null ? "" : channelId);
    }

    public static String getLastSampleName() {
        return lastSampleNameSaved.getValue();
    }

    public static void setLastSampleName(final String sampleName) {
        lastSampleNameSaved.setValue(sampleName);
    }

    public static String getLastModality() {
        return lastModalitySaved.getValue();
    }

    public static void setLastModality(final String modality) {
        lastModalitySaved.setValue(modality);
    }

    public static String getLastObjective() {
        return lastObjectiveSaved.getValue();
    }

    public static void setLastObjective(final String objective) {
        lastObjectiveSaved.setValue(objective);
    }

    public static String getLastDetector() {
        return lastDetectorSaved.getValue();
    }

    public static void setLastDetector(final String detector) {
        lastDetectorSaved.setValue(detector);
    }

    /** The camera recorded as in use; the config re-reads its per-camera values when it changes. */
    public static StringProperty lastDetectorProperty() {
        return lastDetectorSaved;
    }

    // ================== TRANSFORM SETTINGS ==================
    private static final StringProperty saveTransformDefaultSaved =
            PathPrefs.createPersistentPreference("SaveTransformDefault", "true");

    public static boolean getSaveTransformDefault() {
        return Boolean.parseBoolean(saveTransformDefaultSaved.getValue());
    }

    public static void setSaveTransformDefault(final boolean save) {
        saveTransformDefaultSaved.setValue(String.valueOf(save));
    }

    // ================== ALIGNMENT SELECTION ==================
    private static final StringProperty useExistingAlignmentSaved =
            PathPrefs.createPersistentPreference("UseExistingAlignment", "false");

    private static final StringProperty lastSelectedTransformSaved =
            PathPrefs.createPersistentPreference("LastSelectedTransform", "");

    private static final StringProperty refineAlignmentSaved =
            PathPrefs.createPersistentPreference("RefineAlignment", "false");

    public static boolean getUseExistingAlignment() {
        return Boolean.parseBoolean(useExistingAlignmentSaved.getValue());
    }

    public static void setUseExistingAlignment(final boolean useExisting) {
        useExistingAlignmentSaved.setValue(String.valueOf(useExisting));
    }

    public static String getLastSelectedTransform() {
        return lastSelectedTransformSaved.getValue();
    }

    public static void setLastSelectedTransform(final String transformName) {
        lastSelectedTransformSaved.setValue(transformName != null ? transformName : "");
    }

    public static boolean getRefineAlignment() {
        return Boolean.parseBoolean(refineAlignmentSaved.getValue());
    }

    public static void setRefineAlignment(final boolean refine) {
        refineAlignmentSaved.setValue(String.valueOf(refine));
    }

    // ================== REFINEMENT SELECTION ==================
    private static final StringProperty lastRefinementChoiceSaved =
            PathPrefs.createPersistentPreference("LastRefinementChoice", "");

    public static String getLastRefinementChoice() {
        return lastRefinementChoiceSaved.getValue();
    }

    public static void setLastRefinementChoice(final String choice) {
        lastRefinementChoiceSaved.setValue(choice != null ? choice : "");
    }

    // ================== SOCKET CONNECTION SETTINGS ==================
    private static final StringProperty socketConnectionTimeoutMsSaved =
            PathPrefs.createPersistentPreference("SocketConnectionTimeoutMs", "3000");

    private static final StringProperty socketReadTimeoutMsSaved =
            PathPrefs.createPersistentPreference("SocketReadTimeoutMs", "5000");

    private static final StringProperty socketMaxReconnectAttemptsSaved =
            PathPrefs.createPersistentPreference("SocketMaxReconnectAttempts", "3");

    private static final StringProperty socketReconnectDelayMsSaved =
            PathPrefs.createPersistentPreference("SocketReconnectDelayMs", "5000");

    private static final StringProperty socketHealthCheckIntervalMsSaved =
            PathPrefs.createPersistentPreference("SocketHealthCheckIntervalMs", "30000");

    private static final StringProperty socketAutoFallbackToCLISaved =
            PathPrefs.createPersistentPreference("SocketAutoFallbackToCLI", "true");

    private static final StringProperty socketLastConnectionStatusSaved =
            PathPrefs.createPersistentPreference("SocketLastConnectionStatus", "");

    private static final StringProperty socketLastConnectionTimeSaved =
            PathPrefs.createPersistentPreference("SocketLastConnectionTime", "");

    public static int getSocketConnectionTimeoutMs() {
        return Integer.parseInt(socketConnectionTimeoutMsSaved.getValue());
    }

    public static void setSocketConnectionTimeoutMs(int timeout) {
        socketConnectionTimeoutMsSaved.setValue(String.valueOf(timeout));
    }

    public static int getSocketReadTimeoutMs() {
        return Integer.parseInt(socketReadTimeoutMsSaved.getValue());
    }

    public static void setSocketReadTimeoutMs(int timeout) {
        socketReadTimeoutMsSaved.setValue(String.valueOf(timeout));
    }

    public static int getSocketMaxReconnectAttempts() {
        return Integer.parseInt(socketMaxReconnectAttemptsSaved.getValue());
    }

    public static void setSocketMaxReconnectAttempts(int attempts) {
        socketMaxReconnectAttemptsSaved.setValue(String.valueOf(attempts));
    }

    public static long getSocketReconnectDelayMs() {
        return Long.parseLong(socketReconnectDelayMsSaved.getValue());
    }

    public static void setSocketReconnectDelayMs(long delay) {
        socketReconnectDelayMsSaved.setValue(String.valueOf(delay));
    }

    public static long getSocketHealthCheckIntervalMs() {
        return Long.parseLong(socketHealthCheckIntervalMsSaved.getValue());
    }

    public static void setSocketHealthCheckIntervalMs(long interval) {
        socketHealthCheckIntervalMsSaved.setValue(String.valueOf(interval));
    }

    public static boolean getSocketAutoFallbackToCLI() {
        return Boolean.parseBoolean(socketAutoFallbackToCLISaved.getValue());
    }

    public static void setSocketAutoFallbackToCLI(boolean fallback) {
        socketAutoFallbackToCLISaved.setValue(String.valueOf(fallback));
    }

    public static String getSocketLastConnectionStatus() {
        return socketLastConnectionStatusSaved.getValue();
    }

    public static void setSocketLastConnectionStatus(String status) {
        socketLastConnectionStatusSaved.setValue(status);
    }

    public static String getSocketLastConnectionTime() {
        return socketLastConnectionTimeSaved.getValue();
    }

    public static void setSocketLastConnectionTime(String time) {
        socketLastConnectionTimeSaved.setValue(time);
    }

    // ================== EXISTING IMAGE WORKFLOW ==================

    // Add these new preferences for annotation class selection
    private static final StringProperty selectedAnnotationClassesSaved =
            PathPrefs.createPersistentPreference("SelectedAnnotationClasses", "Tissue,Scanned Area,Bounding Box");

    private static final StringProperty rememberAnnotationSelectionSaved =
            PathPrefs.createPersistentPreference("RememberAnnotationSelection", "true");

    // Add new methods
    public static List<String> getSelectedAnnotationClasses() {
        String stored = selectedAnnotationClassesSaved.getValue();
        if (stored == null || stored.trim().isEmpty()) {
            // Return default classes if nothing stored
            return Arrays.asList("Tissue", "Scanned Area", "Bounding Box");
        }
        return Arrays.stream(stored.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }

    public static void setSelectedAnnotationClasses(final List<String> classes) {
        if (classes == null || classes.isEmpty()) {
            selectedAnnotationClassesSaved.setValue("");
        } else {
            selectedAnnotationClassesSaved.setValue(String.join(",", classes));
        }
    }

    public static boolean getRememberAnnotationSelection() {
        return Boolean.parseBoolean(rememberAnnotationSelectionSaved.getValue());
    }

    public static void setRememberAnnotationSelection(final boolean remember) {
        rememberAnnotationSelectionSaved.setValue(String.valueOf(remember));
    }

    // Note: Filename configuration preferences have been moved to QPPreferenceDialog
    // to appear in the main preferences UI. Use QPPreferenceDialog.getFilenameInclude*() methods.

    // ================== ACQUISITION TIMING DATA ==================
    // Stores historical timing data to improve time estimates in acquisition dialogs.
    // Format: milliseconds as long values, stored per modality/objective combination.
    // These values are updated after each acquisition with rolling averages.

    // Mean per-file acquisition wall time (includes AF at its actual frequency).
    // Keyed on a versioned preference name so stale values from the previous
    // Q1-based statistical decomposition are ignored and the new formula
    // starts learning from scratch.
    private static final StringProperty meanTileTimeMsSaved =
            PathPrefs.createPersistentPreference("AcquisitionMeanTileTimeMsV2", "0");

    // Number of acquisitions used to calculate the mean (for weighted updates)
    private static final StringProperty timingSampleCountSaved =
            PathPrefs.createPersistentPreference("AcquisitionTimingSampleCountV2", "0");

    // Last objective/modality used (to detect changes that should reset timing data)
    private static final StringProperty lastTimingConfigSaved =
            PathPrefs.createPersistentPreference("AcquisitionLastTimingConfigV2", "");

    /**
     * Gets the stored mean per-file acquisition time in milliseconds.
     *
     * <p>This is the mean wall-clock delta between consecutive TIFF writes on
     * the server, averaged across all tiles except the one-time full-AF setup
     * spike. Autofocus tiles are included at their actual occurrence frequency
     * so the mean already reflects AF overhead -- no separate AF correction is
     * needed in the estimate formula.
     */
    public static long getBaseTileTimeMs() {
        try {
            return Long.parseLong(meanTileTimeMsSaved.getValue());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Gets the number of acquisition samples used for the current timing mean.
     */
    public static int getTimingSampleCount() {
        try {
            return Integer.parseInt(timingSampleCountSaved.getValue());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Gets the last modality/objective configuration used for timing.
     * Format: "modality:objective" e.g., "ppm:10x"
     */
    public static String getLastTimingConfig() {
        return lastTimingConfigSaved.getValue();
    }

    /**
     * Updates the stored per-file mean time with the latest measurement.
     * Uses an exponential moving average (alpha = 0.3) so stable periods
     * converge while an anomalous run only gently shifts the estimate.
     *
     * <p>On a modality/objective change the sample count resets and alpha
     * becomes 1.0, so the new mean completely replaces the old value
     * instead of being averaged with stale cross-configuration data.
     *
     * @param meanTileTimeMs New per-file mean (ms) from the completed run
     * @param modality Current modality (including index, e.g. "ppm_20x_1")
     * @param objective Current objective
     */
    public static void updateTimingData(long meanTileTimeMs, String modality, String objective) {
        String currentConfig = modality + ":" + objective;
        String lastConfig = getLastTimingConfig();

        int sampleCount = getTimingSampleCount();
        if (!currentConfig.equals(lastConfig)) {
            sampleCount = 0;
            lastTimingConfigSaved.setValue(currentConfig);
        }

        double alpha = sampleCount == 0 ? 1.0 : 0.3;
        long oldMean = getBaseTileTimeMs();
        long newMean = oldMean == 0 ? meanTileTimeMs : (long) (alpha * meanTileTimeMs + (1 - alpha) * oldMean);

        meanTileTimeMsSaved.setValue(String.valueOf(newMean));
        timingSampleCountSaved.setValue(String.valueOf(sampleCount + 1));
    }

    /**
     * Calculates estimated acquisition time from stored per-file mean time.
     *
     * <p>{@code totalImages} must be the total number of TIFF files that will
     * be written, i.e. spatial tile positions multiplied by the modality's
     * angle count. The stored mean is a per-file value measured from progress
     * callbacks on the server, so the estimate is simply the product.
     *
     * <p>AF overhead is already baked into the mean at its actual occurrence
     * frequency across the previous run(s) -- there are no separate AF terms.
     *
     * @param totalImages Total number of TIFF files to acquire (positions x angles)
     * @return Estimated acquisition time in milliseconds
     */
    public static long estimateAcquisitionTime(int totalImages) {
        long meanTileTime = getBaseTileTimeMs();
        if (meanTileTime <= 0) {
            return 0;
        }
        return meanTileTime * (long) Math.max(0, totalImages);
    }

    /**
     * Checks if we have any stored timing data.
     *
     * @return true if timing data has been collected from previous acquisitions
     */
    public static boolean hasTimingData() {
        return getTimingSampleCount() > 0 && getBaseTileTimeMs() > 0;
    }

    /**
     * Resets timing data so the next acquisition starts learning from scratch.
     * Call this if stored values appear corrupted or reflect an obsolete
     * hardware configuration.
     */
    public static void resetTimingData() {
        meanTileTimeMsSaved.setValue("0");
        timingSampleCountSaved.setValue("0");
        lastTimingConfigSaved.setValue("");
    }

    // ================== WHITE BALANCE MODE ==================
    private static final StringProperty lastWBModeSaved =
            PathPrefs.createPersistentPreference("LastWhiteBalanceMode", "Per-angle (PPM)");

    public static String getLastWhiteBalanceMode() {
        return lastWBModeSaved.getValue();
    }

    public static void setLastWhiteBalanceMode(final String mode) {
        lastWBModeSaved.setValue(mode);
    }

    // ================== STAGE CONTROL SETTINGS ==================

    private static final StringProperty showTilesDuringAcquisitionSaved =
            PathPrefs.createPersistentPreference("showTilesDuringAcquisition", "true");

    private static final StringProperty stageControlSampleMovementSaved =
            PathPrefs.createPersistentPreference("stageControlSampleMovement", "false");

    private static final StringProperty stageControlStepSizeSaved =
            PathPrefs.createPersistentPreference("stageControlStepSize", "100");

    private static final StringProperty stageControlZStepSizeSaved =
            PathPrefs.createPersistentPreference("stageControlZStepSize", "10");

    private static final StringProperty stageControlFovSelectionSaved =
            PathPrefs.createPersistentPreference("stageControlFovSelection", "Value");

    /** Gets the saved Show Tiles checkbox state. Default: true. */
    public static boolean getShowTilesDuringAcquisition() {
        return Boolean.parseBoolean(showTilesDuringAcquisitionSaved.getValue());
    }

    /** Sets the Show Tiles checkbox state. */
    public static void setShowTilesDuringAcquisition(boolean enabled) {
        showTilesDuringAcquisitionSaved.setValue(String.valueOf(enabled));
    }

    /**
     * Gets the saved sample movement checkbox state.
     * @return true if sample movement mode was enabled
     */
    public static boolean getStageControlSampleMovement() {
        return Boolean.parseBoolean(stageControlSampleMovementSaved.getValue());
    }

    /**
     * Sets the sample movement checkbox state.
     * @param enabled true to enable sample movement mode
     */
    public static void setStageControlSampleMovement(boolean enabled) {
        stageControlSampleMovementSaved.setValue(String.valueOf(enabled));
    }

    /**
     * Returns the property for observing sample movement checkbox changes.
     * Used by StageMapWindow to update the movement direction warning label.
     * @return the StringProperty backing the sample movement setting
     */
    public static StringProperty stageControlSampleMovementProperty() {
        return stageControlSampleMovementSaved;
    }

    /**
     * Gets the saved step size value.
     * @return step size in um as string
     */
    public static String getStageControlStepSize() {
        return stageControlStepSizeSaved.getValue();
    }

    /**
     * Sets the step size value.
     * @param stepSize step size in um
     */
    public static void setStageControlStepSize(String stepSize) {
        stageControlStepSizeSaved.setValue(stepSize);
    }

    /**
     * Gets the saved Z step size value.
     * @return Z step size in um as string
     */
    public static String getStageControlZStepSize() {
        return stageControlZStepSizeSaved.getValue();
    }

    /**
     * Sets the Z step size value.
     * @param stepSize Z step size in um
     */
    public static void setStageControlZStepSize(String stepSize) {
        stageControlZStepSizeSaved.setValue(stepSize);
    }

    /**
     * Gets the saved FOV dropdown selection.
     * @return the selected FOV option (e.g., "1 FOV", "0.5 FOV", "Value")
     */
    public static String getStageControlFovSelection() {
        return stageControlFovSelectionSaved.getValue();
    }

    /**
     * Sets the FOV dropdown selection.
     * @param selection the FOV option to save
     */
    public static void setStageControlFovSelection(String selection) {
        stageControlFovSelectionSaved.setValue(selection);
    }

    // ================== SAVED STAGE POINTS ==================

    private static final StringProperty savedStagePointsProperty =
            PathPrefs.createPersistentPreference("stageControlSavedPoints", "[]");

    /**
     * Gets the saved stage points as a JSON array string.
     * Format: [{"name":"Point 1","x":1234.5,"y":2345.6,"z":100.0}, ...]
     * @return JSON array string of saved points
     */
    public static String getSavedStagePoints() {
        return savedStagePointsProperty.getValue();
    }

    /**
     * Sets the saved stage points from a JSON array string.
     * @param json JSON array string of saved points
     */
    public static void setSavedStagePoints(String json) {
        savedStagePointsProperty.setValue(json != null ? json : "[]");
    }

    // ================== MENU DOT INDICATOR ==================
    private static final BooleanProperty showMenuDotProperty =
            PathPrefs.createPersistentPreference("qpscShowMenuDot", true);
    // Default: teal (#009688) -- distinct from QuPath's blue, QPSC warning orange
    private static final IntegerProperty menuDotColorProperty =
            PathPrefs.createPersistentPreference("qpscMenuDotColor", 0xFF009688);

    public static boolean isShowMenuDot() {
        return showMenuDotProperty.get();
    }

    public static void setShowMenuDot(boolean show) {
        showMenuDotProperty.set(show);
    }

    public static BooleanProperty showMenuDotProperty() {
        return showMenuDotProperty;
    }

    public static int getMenuDotColor() {
        return menuDotColorProperty.get();
    }

    public static void setMenuDotColor(int argb) {
        menuDotColorProperty.set(argb);
    }

    public static IntegerProperty menuDotColorProperty() {
        return menuDotColorProperty;
    }

    // ================== SIFT AUTO-ALIGNMENT ==================

    private static final DoubleProperty siftMinPixelSizeProperty =
            PathPrefs.createPersistentPreference("siftMinPixelSizeUm", 1.0);

    /**
     * Minimum pixel size (um/px) for SIFT auto-alignment matching.
     * Both images are downsampled to at least this resolution before feature
     * detection. Higher values = faster matching, better artifact suppression.
     * Lower values = more detail preserved (needed for high-mag objectives
     * like 63x oil where 1 um/px is a significant fraction of the FOV).
     * Default: 1.0 um/px.
     */
    public static double getSiftMinPixelSize() {
        return siftMinPixelSizeProperty.get();
    }

    public static void setSiftMinPixelSize(double pixelSizeUm) {
        siftMinPixelSizeProperty.set(pixelSizeUm);
    }

    public static DoubleProperty siftMinPixelSizeProperty() {
        return siftMinPixelSizeProperty;
    }

    private static final BooleanProperty trustSiftAlignmentProperty =
            PathPrefs.createPersistentPreference("trustSiftAlignment", false);

    /**
     * When true, SIFT auto-alignment runs automatically during single-tile
     * refinement without showing the manual dialog. If SIFT succeeds with
     * confidence above the threshold, the position is accepted automatically.
     * Falls back to the manual dialog if SIFT fails or confidence is too low.
     */
    public static boolean isTrustSiftAlignment() {
        return trustSiftAlignmentProperty.get();
    }

    public static void setTrustSiftAlignment(boolean trust) {
        trustSiftAlignmentProperty.set(trust);
    }

    public static BooleanProperty trustSiftAlignmentProperty() {
        return trustSiftAlignmentProperty;
    }

    private static final DoubleProperty siftConfidenceThresholdProperty =
            PathPrefs.createPersistentPreference("siftConfidenceThreshold", 0.5);

    /**
     * Minimum SIFT inlier ratio (0.0-1.0) required to auto-accept alignment
     * when Trust SIFT is enabled. Higher = stricter. Default 0.5 (50% inliers).
     */
    public static double getSiftConfidenceThreshold() {
        return siftConfidenceThresholdProperty.get();
    }

    public static void setSiftConfidenceThreshold(double threshold) {
        siftConfidenceThresholdProperty.set(threshold);
    }

    public static DoubleProperty siftConfidenceThresholdProperty() {
        return siftConfidenceThresholdProperty;
    }

    // ---- SIFT Advanced Parameters ----

    private static final DoubleProperty siftRatioThresholdProperty =
            PathPrefs.createPersistentPreference("siftRatioThreshold", 0.7);

    /**
     * Lowe's ratio test threshold for SIFT matching (0.0-1.0).
     * Lower = stricter (fewer but more reliable matches).
     * Higher = more permissive (more matches but more false positives).
     * Default 0.7 is the standard value from Lowe's paper.
     */
    public static double getSiftRatioThreshold() {
        return siftRatioThresholdProperty.get();
    }

    public static void setSiftRatioThreshold(double threshold) {
        siftRatioThresholdProperty.set(threshold);
    }

    public static DoubleProperty siftRatioThresholdProperty() {
        return siftRatioThresholdProperty;
    }

    private static final IntegerProperty siftMinMatchCountProperty =
            PathPrefs.createPersistentPreference("siftMinMatchCount", 10);

    /**
     * Minimum number of SIFT feature matches required for a valid alignment.
     * Lower values accept weaker matches; higher values require more features.
     */
    public static int getSiftMinMatchCount() {
        return siftMinMatchCountProperty.get();
    }

    public static void setSiftMinMatchCount(int count) {
        siftMinMatchCountProperty.set(count);
    }

    public static IntegerProperty siftMinMatchCountProperty() {
        return siftMinMatchCountProperty;
    }

    private static final DoubleProperty siftSearchMarginUmProperty =
            PathPrefs.createPersistentPreference("siftSearchMarginUm", 160.0);

    /**
     * Search margin around the predicted tile position (in micrometers).
     * The WSI region extracted for SIFT matching extends this far beyond
     * the tile bounds on each side. Larger values handle bigger alignment
     * errors but slow down matching.
     */
    public static double getSiftSearchMarginUm() {
        return siftSearchMarginUmProperty.get();
    }

    public static void setSiftSearchMarginUm(double marginUm) {
        siftSearchMarginUmProperty.set(marginUm);
    }

    public static DoubleProperty siftSearchMarginUmProperty() {
        return siftSearchMarginUmProperty;
    }

    private static final BooleanProperty siftCoarseToFineEnabledProperty =
            PathPrefs.createPersistentPreference("siftCoarseToFineEnabled", true);

    /**
     * When true, SIFT auto-align runs a coarse-to-fine search: a heavily
     * downsampled pass over the whole (possibly large) WSI region to find a
     * rough offset, then a full-resolution pass over a small crop for
     * precision. This lets the search margin grow without paying the cost of
     * full-resolution SIFT over the whole region. Server-side; takes effect on
     * the next SIFT run. Applies to all SIFT auto-align scopes.
     */
    public static boolean isSiftCoarseToFineEnabled() {
        return siftCoarseToFineEnabledProperty.get();
    }

    public static void setSiftCoarseToFineEnabled(boolean enabled) {
        siftCoarseToFineEnabledProperty.set(enabled);
    }

    public static BooleanProperty siftCoarseToFineEnabledProperty() {
        return siftCoarseToFineEnabledProperty;
    }

    private static final DoubleProperty siftCoarsePixelSizeUmProperty =
            PathPrefs.createPersistentPreference("siftCoarsePixelSizeUm", 4.0);

    /**
     * Target resolution (um/pixel) for the coarse pass of the coarse-to-fine
     * SIFT search. Coarser than the fine target (see
     * {@link #getSiftMinPixelSize()}) so the whole region matches quickly.
     * Only used when {@link #isSiftCoarseToFineEnabled()} is true and this is
     * coarser than the fine target.
     */
    public static double getSiftCoarsePixelSizeUm() {
        return siftCoarsePixelSizeUmProperty.get();
    }

    public static void setSiftCoarsePixelSizeUm(double pixelSizeUm) {
        siftCoarsePixelSizeUmProperty.set(pixelSizeUm);
    }

    public static DoubleProperty siftCoarsePixelSizeUmProperty() {
        return siftCoarsePixelSizeUmProperty;
    }

    private static final DoubleProperty siftContrastThresholdProperty =
            PathPrefs.createPersistentPreference("siftContrastThreshold", 0.04);

    /**
     * SIFT detector contrast threshold. Features with contrast below this
     * are discarded. Lower = more features detected (good for low-contrast
     * tissue like pale H&amp;E). Default 0.04 is OpenCV's default.
     */
    public static double getSiftContrastThreshold() {
        return siftContrastThresholdProperty.get();
    }

    public static void setSiftContrastThreshold(double threshold) {
        siftContrastThresholdProperty.set(threshold);
    }

    public static DoubleProperty siftContrastThresholdProperty() {
        return siftContrastThresholdProperty;
    }

    private static final IntegerProperty siftNFeaturesProperty =
            PathPrefs.createPersistentPreference("siftNFeatures", 0);

    /**
     * Maximum number of SIFT features to detect. 0 = unlimited (detect all).
     * Limiting features can speed up matching on feature-rich images.
     */
    public static int getSiftNFeatures() {
        return siftNFeaturesProperty.get();
    }

    public static void setSiftNFeatures(int n) {
        siftNFeaturesProperty.set(n);
    }

    public static IntegerProperty siftNFeaturesProperty() {
        return siftNFeaturesProperty;
    }

    // ---- SIFT bit-depth normalization (cross-modality matching) ----
    // The microscope camera typically produces 16-bit data using only
    // 12-14 effective bits. A plain /256 bit-shift compresses the
    // useful range to a sliver of 8-bit, which collapses SIFT matching
    // against an 8-bit H&E WSI. PERCENTILE stretch is the right default.

    private static final StringProperty siftMonoNormalizationProperty =
            PathPrefs.createPersistentPreference("siftMonoNormalization", "PERCENTILE");

    /**
     * Normalization mode used when converting >8-bit grayscale input
     * (typical 16-bit camera capture) to 8-bit before SIFT matching.
     * Valid values: "PERCENTILE", "MIN_MAX", "BIT_SHIFT".
     */
    public static String getSiftMonoNormalization() {
        return siftMonoNormalizationProperty.get();
    }

    public static void setSiftMonoNormalization(String mode) {
        siftMonoNormalizationProperty.set(mode);
    }

    public static StringProperty siftMonoNormalizationProperty() {
        return siftMonoNormalizationProperty;
    }

    private static final StringProperty siftRgbConversionProperty =
            PathPrefs.createPersistentPreference("siftRgbConversion", "GREEN");

    /**
     * How a color (RGB, e.g. H&E) reference image is collapsed to one channel
     * before SIFT matching. Only affects color images -- the monochrome camera
     * snapshot is untouched. Valid values: "GREEN" (default; best H&E structure
     * and keeps intensity polarity commensurate with a brightfield mono camera),
     * "LUMINANCE" (BGR2GRAY weighting).
     */
    public static String getSiftRgbConversion() {
        return siftRgbConversionProperty.get();
    }

    public static void setSiftRgbConversion(String mode) {
        siftRgbConversionProperty.set(mode);
    }

    public static StringProperty siftRgbConversionProperty() {
        return siftRgbConversionProperty;
    }

    private static final DoubleProperty siftPercentileLowProperty =
            PathPrefs.createPersistentPreference("siftPercentileLow", 2.0);

    /** Lower percentile (0-100) used by PERCENTILE normalization. */
    public static double getSiftPercentileLow() {
        return siftPercentileLowProperty.get();
    }

    public static void setSiftPercentileLow(double v) {
        siftPercentileLowProperty.set(v);
    }

    public static DoubleProperty siftPercentileLowProperty() {
        return siftPercentileLowProperty;
    }

    private static final DoubleProperty siftPercentileHighProperty =
            PathPrefs.createPersistentPreference("siftPercentileHigh", 98.0);

    /** Upper percentile (0-100) used by PERCENTILE normalization. */
    public static double getSiftPercentileHigh() {
        return siftPercentileHighProperty.get();
    }

    public static void setSiftPercentileHigh(double v) {
        siftPercentileHighProperty.set(v);
    }

    public static DoubleProperty siftPercentileHighProperty() {
        return siftPercentileHighProperty;
    }

    private static final BooleanProperty siftClaheEnabledProperty =
            PathPrefs.createPersistentPreference("siftClaheEnabled", true);

    /**
     * If true, apply CLAHE (contrast-limited adaptive histogram
     * equalisation) to both microscope and WSI grayscale images before
     * SIFT. This is the standard cross-modality robustness trick and
     * dramatically improves matching of monochrome brightfield against
     * H&E. Default on.
     */
    public static boolean isSiftClaheEnabled() {
        return siftClaheEnabledProperty.get();
    }

    public static void setSiftClaheEnabled(boolean enabled) {
        siftClaheEnabledProperty.set(enabled);
    }

    public static BooleanProperty siftClaheEnabledProperty() {
        return siftClaheEnabledProperty;
    }

    private static final DoubleProperty siftClaheClipLimitProperty =
            PathPrefs.createPersistentPreference("siftClaheClipLimit", 2.0);

    /** CLAHE clipLimit. Higher = more aggressive equalisation. Default 2.0. */
    public static double getSiftClaheClipLimit() {
        return siftClaheClipLimitProperty.get();
    }

    public static void setSiftClaheClipLimit(double v) {
        siftClaheClipLimitProperty.set(v);
    }

    public static DoubleProperty siftClaheClipLimitProperty() {
        return siftClaheClipLimitProperty;
    }

    // ================== PROPAGATION SIFT REFINEMENT ==================
    // Independent SIFT settings used by the post-propagation refinement pass
    // (see PropagationManagerDialog). Shares the same algorithm as the
    // single-tile-refinement SIFT but is tuned for a different image-pair
    // context: base WSI (e.g. OCUS40 H&E) vs the user-selected reference
    // sub-acquisition (e.g. PPM 90deg). Stored under a separate property
    // namespace so users can dial in propagation matching without disturbing
    // the camera-vs-WSI defaults used during alignment.

    private static final DoubleProperty propSiftMinPixelSizeProperty =
            PathPrefs.createPersistentPreference("propSiftMinPixelSizeUm", 1.0);

    public static double getPropSiftMinPixelSize() {
        return propSiftMinPixelSizeProperty.get();
    }

    public static void setPropSiftMinPixelSize(double v) {
        propSiftMinPixelSizeProperty.set(v);
    }

    private static final DoubleProperty propSiftRatioThresholdProperty =
            PathPrefs.createPersistentPreference("propSiftRatioThreshold", 0.7);

    public static double getPropSiftRatioThreshold() {
        return propSiftRatioThresholdProperty.get();
    }

    public static void setPropSiftRatioThreshold(double v) {
        propSiftRatioThresholdProperty.set(v);
    }

    private static final IntegerProperty propSiftMinMatchCountProperty =
            PathPrefs.createPersistentPreference("propSiftMinMatchCount", 10);

    public static int getPropSiftMinMatchCount() {
        return propSiftMinMatchCountProperty.get();
    }

    public static void setPropSiftMinMatchCount(int v) {
        propSiftMinMatchCountProperty.set(v);
    }

    private static final DoubleProperty propSiftContrastThresholdProperty =
            PathPrefs.createPersistentPreference("propSiftContrastThreshold", 0.04);

    public static double getPropSiftContrastThreshold() {
        return propSiftContrastThresholdProperty.get();
    }

    public static void setPropSiftContrastThreshold(double v) {
        propSiftContrastThresholdProperty.set(v);
    }

    private static final DoubleProperty propSiftSearchMarginUmProperty =
            PathPrefs.createPersistentPreference("propSiftSearchMarginUm", 160.0);

    public static double getPropSiftSearchMarginUm() {
        return propSiftSearchMarginUmProperty.get();
    }

    public static void setPropSiftSearchMarginUm(double v) {
        propSiftSearchMarginUmProperty.set(v);
    }

    private static final DoubleProperty propSiftConfidenceThresholdProperty =
            PathPrefs.createPersistentPreference("propSiftConfidenceThreshold", 0.5);

    public static double getPropSiftConfidenceThreshold() {
        return propSiftConfidenceThresholdProperty.get();
    }

    public static void setPropSiftConfidenceThreshold(double v) {
        propSiftConfidenceThresholdProperty.set(v);
    }

    private static final IntegerProperty propSiftNFeaturesProperty =
            PathPrefs.createPersistentPreference("propSiftNFeatures", 0);

    public static int getPropSiftNFeatures() {
        return propSiftNFeaturesProperty.get();
    }

    public static void setPropSiftNFeatures(int v) {
        propSiftNFeaturesProperty.set(v);
    }

    private static final StringProperty propSiftMonoNormalizationProperty =
            PathPrefs.createPersistentPreference("propSiftMonoNormalization", "PERCENTILE");

    public static String getPropSiftMonoNormalization() {
        return propSiftMonoNormalizationProperty.get();
    }

    public static void setPropSiftMonoNormalization(String v) {
        propSiftMonoNormalizationProperty.set(v);
    }

    private static final StringProperty propSiftRgbConversionProperty =
            PathPrefs.createPersistentPreference("propSiftRgbConversion", "GREEN");

    public static String getPropSiftRgbConversion() {
        return propSiftRgbConversionProperty.get();
    }

    public static void setPropSiftRgbConversion(String v) {
        propSiftRgbConversionProperty.set(v);
    }

    private static final DoubleProperty propSiftPercentileLowProperty =
            PathPrefs.createPersistentPreference("propSiftPercentileLow", 2.0);

    public static double getPropSiftPercentileLow() {
        return propSiftPercentileLowProperty.get();
    }

    public static void setPropSiftPercentileLow(double v) {
        propSiftPercentileLowProperty.set(v);
    }

    private static final DoubleProperty propSiftPercentileHighProperty =
            PathPrefs.createPersistentPreference("propSiftPercentileHigh", 98.0);

    public static double getPropSiftPercentileHigh() {
        return propSiftPercentileHighProperty.get();
    }

    public static void setPropSiftPercentileHigh(double v) {
        propSiftPercentileHighProperty.set(v);
    }

    private static final BooleanProperty propSiftClaheEnabledProperty =
            PathPrefs.createPersistentPreference("propSiftClaheEnabled", true);

    public static boolean isPropSiftClaheEnabled() {
        return propSiftClaheEnabledProperty.get();
    }

    public static void setPropSiftClaheEnabled(boolean v) {
        propSiftClaheEnabledProperty.set(v);
    }

    private static final DoubleProperty propSiftClaheClipLimitProperty =
            PathPrefs.createPersistentPreference("propSiftClaheClipLimit", 2.0);

    public static double getPropSiftClaheClipLimit() {
        return propSiftClaheClipLimitProperty.get();
    }

    public static void setPropSiftClaheClipLimit(double v) {
        propSiftClaheClipLimitProperty.set(v);
    }

    // ---- Reference image selection for propagation refinement ----
    // The user manually picks which sub of each position-group is the SIFT
    // reference (e.g. angle=90.0 for PPM, or modality=BF_color for OWS3).
    // Stored as (key, value) so the worker can match `entry.metadata[key]
    // == value` to find the reference sub in each group.

    private static final StringProperty propSiftReferenceMetadataKeyProperty =
            PathPrefs.createPersistentPreference("propSiftReferenceMetadataKey", "angle");

    public static String getPropSiftReferenceMetadataKey() {
        return propSiftReferenceMetadataKeyProperty.get();
    }

    public static void setPropSiftReferenceMetadataKey(String v) {
        propSiftReferenceMetadataKeyProperty.set(v);
    }

    private static final StringProperty propSiftReferenceMetadataValueProperty =
            PathPrefs.createPersistentPreference("propSiftReferenceMetadataValue", "90.0");

    public static String getPropSiftReferenceMetadataValue() {
        return propSiftReferenceMetadataValueProperty.get();
    }

    public static void setPropSiftReferenceMetadataValue(String v) {
        propSiftReferenceMetadataValueProperty.set(v);
    }

    private static final BooleanProperty propSiftEnabledProperty =
            PathPrefs.createPersistentPreference("propSiftEnabled", false);

    public static boolean isPropSiftEnabled() {
        return propSiftEnabledProperty.get();
    }

    public static void setPropSiftEnabled(boolean v) {
        propSiftEnabledProperty.set(v);
    }

    // --- Z-Stack acquisition preferences ---

    private static final BooleanProperty zStackEnabledProperty =
            PathPrefs.createPersistentPreference("qpscZStackEnabled", false);
    private static final DoubleProperty zStackRangeProperty =
            PathPrefs.createPersistentPreference("qpscZStackRange", 20.0);
    private static final DoubleProperty zStackStepProperty =
            PathPrefs.createPersistentPreference("qpscZStackStep", 2.0);
    private static final StringProperty zStackProjectionProperty =
            PathPrefs.createPersistentPreference("qpscZStackProjection", "Max Intensity");

    // Extended-depth-of-field tuning, edited through the "EDF settings..."
    // button beside the projection dropdown. Defaults mirror the Python
    // library's, which are reasoned starting points rather than measured
    // optima -- the right window scales with pixel size and camera noise,
    // which is exactly why they are exposed rather than fixed.
    private static final StringProperty edfMetricProperty =
            PathPrefs.createPersistentPreference("qpscEdfMetric", "tenengrad");
    private static final IntegerProperty edfWindowProperty = PathPrefs.createPersistentPreference("qpscEdfWindow", 9);
    private static final IntegerProperty edfIndexSmoothProperty =
            PathPrefs.createPersistentPreference("qpscEdfIndexSmooth", 5);

    public static boolean isZStackEnabled() {
        return zStackEnabledProperty.get();
    }

    public static void setZStackEnabled(boolean v) {
        zStackEnabledProperty.set(v);
    }

    public static double getZStackRange() {
        return zStackRangeProperty.get();
    }

    public static void setZStackRange(double v) {
        zStackRangeProperty.set(v);
    }

    public static double getZStackStep() {
        return zStackStepProperty.get();
    }

    public static void setZStackStep(double v) {
        zStackStepProperty.set(v);
    }

    public static String getZStackProjection() {
        return zStackProjectionProperty.get();
    }

    public static void setZStackProjection(String v) {
        zStackProjectionProperty.set(v);
    }

    /** EDF sharpness map: "tenengrad", "modified_laplacian" or "variance". */
    public static String getEdfMetric() {
        return edfMetricProperty.get();
    }

    public static void setEdfMetric(String v) {
        edfMetricProperty.set(v);
    }

    /** EDF local averaging window for the sharpness map, in pixels. */
    public static int getEdfWindow() {
        return edfWindowProperty.get();
    }

    public static void setEdfWindow(int v) {
        edfWindowProperty.set(v);
    }

    /** EDF median-filter size for the chosen-plane map; 0 disables smoothing. */
    public static int getEdfIndexSmooth() {
        return edfIndexSmoothProperty.get();
    }

    public static void setEdfIndexSmooth(int v) {
        edfIndexSmoothProperty.set(v);
    }

    // --- Time-lapse acquisition preferences ---

    private static final BooleanProperty timeLapseEnabledProperty =
            PathPrefs.createPersistentPreference("qpscTimeLapseEnabled", false);
    private static final IntegerProperty timeLapseTimepointsProperty =
            PathPrefs.createPersistentPreference("qpscTimeLapseTimepoints", 2);
    private static final DoubleProperty timeLapseIntervalSecProperty =
            PathPrefs.createPersistentPreference("qpscTimeLapseIntervalSec", 60.0);
    private static final StringProperty timeLapseProjectionProperty =
            PathPrefs.createPersistentPreference("qpscTimeLapseProjection", "None");
    private static final StringProperty timeLapseOrderProperty =
            PathPrefs.createPersistentPreference("qpscTimeLapseOrder", "region");

    public static boolean isTimeLapseEnabled() {
        return timeLapseEnabledProperty.get();
    }

    public static void setTimeLapseEnabled(boolean v) {
        timeLapseEnabledProperty.set(v);
    }

    public static int getTimeLapseTimepoints() {
        return timeLapseTimepointsProperty.get();
    }

    public static void setTimeLapseTimepoints(int v) {
        timeLapseTimepointsProperty.set(v);
    }

    /**
     * How a time-lapse's timepoints are combined: "None" keeps every timepoint (a time
     * series), or "Mean", "Max Intensity", "Min Intensity", "Sum", "Std Deviation".
     */
    public static String getTimeLapseProjection() {
        return timeLapseProjectionProperty.get();
    }

    public static void setTimeLapseProjection(String v) {
        timeLapseProjectionProperty.set(v);
    }

    /**
     * Where the timepoint loop sits, as a {@link qupath.ext.qpsc.model.TimeLapseOrder} code:
     * "region" (default), "position" or "plane".
     */
    public static qupath.ext.qpsc.model.TimeLapseOrder getTimeLapseOrder() {
        return qupath.ext.qpsc.model.TimeLapseOrder.fromCode(timeLapseOrderProperty.get());
    }

    public static void setTimeLapseOrder(qupath.ext.qpsc.model.TimeLapseOrder order) {
        timeLapseOrderProperty.set((order == null ? qupath.ext.qpsc.model.TimeLapseOrder.REGION : order).code());
    }

    public static double getTimeLapseIntervalSec() {
        return timeLapseIntervalSecProperty.get();
    }

    private static final BooleanProperty timeLapseAutofocusOffProperty =
            PathPrefs.createPersistentPreference("qpscTimeLapseAutofocusOff", true);

    /**
     * Whether a time-lapse runs without autofocus ("Autofocus off for time-lapse" under
     * TIME-LAPSE OPTIONS), whatever the autofocus settings say. On by default.
     */
    public static boolean isTimeLapseAutofocusOff() {
        return timeLapseAutofocusOffProperty.get();
    }

    public static void setTimeLapseAutofocusOff(boolean off) {
        timeLapseAutofocusOffProperty.set(off);
    }

    public static void setTimeLapseIntervalSec(double v) {
        timeLapseIntervalSecProperty.set(v);
    }

    // --- LC-PolScope background drift correction (acquisition dialog, AUTOFOCUS section) ---

    private static final BooleanProperty backgroundDriftCorrectionProperty =
            PathPrefs.createPersistentPreference("qpscBackgroundDriftCorrection", false);
    private static final DoubleProperty backgroundDriftIntervalMinProperty =
            PathPrefs.createPersistentPreference("qpscBackgroundDriftIntervalMin", 10.0);

    /** Who is writing the drift setting through {@link #setBackgroundDriftCorrection}; null otherwise. */
    private static String backgroundDriftWriter;

    static {
        // Any other writer (a preference reset, an import) is logged too.
        backgroundDriftCorrectionProperty.addListener((obs, was, now) -> {
            if (backgroundDriftWriter == null) {
                org.slf4j.LoggerFactory.getLogger(PersistentPreferences.class)
                        .info(
                                "Background drift correction changed outside the acquisition dialogs: {} -> {}",
                                describeBackgroundDrift(was, getBackgroundDriftIntervalMin()),
                                describeBackgroundDrift(now, getBackgroundDriftIntervalMin()));
            }
        });
    }

    /** True when LC-PolScope acquisitions measure and remove the drift after the background. */
    public static boolean isBackgroundDriftCorrection() {
        return backgroundDriftCorrectionProperty.get();
    }

    /** Minutes between visits to the background spot during a run; 0 = tile glass only. */
    public static double getBackgroundDriftIntervalMin() {
        return Math.max(0.0, backgroundDriftIntervalMinProperty.get());
    }

    /**
     * Saves the background drift correction setting and logs a change at INFO, naming who made it.
     *
     * @param on whether LC-PolScope runs correct the drift
     * @param intervalMin minutes between visits to the background spot; 0 = tile glass only
     * @param source the dialog and action that made the change, for the log
     */
    public static void setBackgroundDriftCorrection(boolean on, double intervalMin, String source) {
        boolean wasOn = isBackgroundDriftCorrection();
        double wasInterval = getBackgroundDriftIntervalMin();
        double interval = Math.max(0.0, intervalMin);
        if (wasOn == on && wasInterval == interval) {
            return;
        }
        backgroundDriftWriter = source;
        try {
            backgroundDriftCorrectionProperty.set(on);
            backgroundDriftIntervalMinProperty.set(interval);
        } finally {
            backgroundDriftWriter = null;
        }
        String before = describeBackgroundDrift(wasOn, wasInterval);
        String after = describeBackgroundDrift(on, interval);
        org.slf4j.LoggerFactory.getLogger(PersistentPreferences.class)
                .info(
                        "Background drift correction changed by {}: {} -> {}",
                        source,
                        before.equals(after) ? before + " (revisit every " + minutes(wasInterval) + " min)" : before,
                        before.equals(after) ? after + " (revisit every " + minutes(interval) + " min)" : after);
    }

    /**
     * The drift setting in words, as the dialog, the log and the stitch record show it.
     *
     * @return "ON, background spot every N min", "ON, tile glass only" or "OFF"
     */
    public static String describeBackgroundDrift(boolean on, double intervalMin) {
        if (!on) {
            return "OFF";
        }
        return intervalMin > 0 ? "ON, background spot every " + minutes(intervalMin) + " min" : "ON, tile glass only";
    }

    /** Minutes without a trailing ".0", independent of the locale. */
    private static String minutes(double v) {
        return java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }

    // --- Per-tile loop-order toggle (channel/z or angle/z nesting) ---
    // Stored per-modality-family so widefield and PPM remember their picks
    // independently. Values: widefield {"z", "channel"}; ppm {"angle", "z"}.
    // Defaults preserve current server-side behavior.

    private static final StringProperty acqLoopOrderWidefieldProperty =
            PathPrefs.createPersistentPreference("qpscAcqLoopOrder.widefield", "z");
    private static final StringProperty acqLoopOrderPpmProperty =
            PathPrefs.createPersistentPreference("qpscAcqLoopOrder.ppm", "angle");

    /** Modality-family keys understood by {@link #getAcqLoopOrder(String)}. */
    public static final String LOOP_ORDER_FAMILY_WIDEFIELD = "widefield";

    public static final String LOOP_ORDER_FAMILY_PPM = "ppm";

    /**
     * Returns the user's saved inner-axis pick for the given modality family
     * ({@code "widefield"} or {@code "ppm"}). Unknown families fall back to
     * the empty string (caller should treat as "omit the flag").
     */
    public static String getAcqLoopOrder(String modalityFamily) {
        if (LOOP_ORDER_FAMILY_WIDEFIELD.equalsIgnoreCase(modalityFamily)) {
            return acqLoopOrderWidefieldProperty.get();
        }
        if (LOOP_ORDER_FAMILY_PPM.equalsIgnoreCase(modalityFamily)) {
            return acqLoopOrderPpmProperty.get();
        }
        return "";
    }

    public static void setAcqLoopOrder(String modalityFamily, String value) {
        if (value == null) {
            value = "";
        }
        if (LOOP_ORDER_FAMILY_WIDEFIELD.equalsIgnoreCase(modalityFamily)) {
            acqLoopOrderWidefieldProperty.set(value);
        } else if (LOOP_ORDER_FAMILY_PPM.equalsIgnoreCase(modalityFamily)) {
            acqLoopOrderPpmProperty.set(value);
        }
    }

    // ================== BACKGROUND COLLECTION ==================
    /**
     * The active background profile (its id, a folder under {@code <base>/profiles/}). QuPath-wide,
     * because it describes the sample setup on the stage now, not a project. Empty means none:
     * backgrounds are then neither collected nor applied. See {@code BackgroundProfiles}.
     */
    private static final StringProperty activeBackgroundProfile =
            PathPrefs.createPersistentPreference("activeBackgroundProfile", "");

    public static String getActiveBackgroundProfile() {
        return activeBackgroundProfile.get();
    }

    public static void setActiveBackgroundProfile(String profileId) {
        activeBackgroundProfile.set(profileId != null ? profileId : "");
    }

    public static StringProperty activeBackgroundProfileProperty() {
        return activeBackgroundProfile;
    }

    private static final StringProperty lastBackgroundOutputPath =
            PathPrefs.createPersistentPreference("LastBackgroundOutputPath", "");

    public static String getLastBackgroundOutputPath() {
        return lastBackgroundOutputPath.get();
    }

    public static void setLastBackgroundOutputPath(String path) {
        lastBackgroundOutputPath.set(path != null ? path : "");
    }

    // --- Background-collection exposure-mode selector ---
    // Stored per-modality-family so brightfield and PPM remember their picks
    // independently. Values: {"PROFILE", "TARGET", "OVERRIDE"}.
    //   PROFILE  - read exposure from the selected acquisition profile;
    //              no adaptive adjustment.
    //   TARGET   - adaptive exposure: server iterates from a starting
    //              exposure until median pixel hits the target intensity.
    //              No profile is bound; hardware is assumed set via the
    //              Live Viewer Camera tab.
    //   OVERRIDE - profile is selected (lamp + record) but adaptive target
    //              overwrites the profile's nominal exposure; user warned.
    // Defaults: BF starts in PROFILE (the user's expected behavior, since
    // BF profiles carry exposure_ms); PPM starts in TARGET (preserves the
    // existing adaptive behavior PPM monochrome relied on).
    public static final String BG_EXPOSURE_MODE_PROFILE = "PROFILE";

    public static final String BG_EXPOSURE_MODE_TARGET = "TARGET";

    public static final String BG_EXPOSURE_MODE_OVERRIDE = "OVERRIDE";

    public static final String BG_EXPOSURE_FAMILY_BRIGHTFIELD = "brightfield";

    public static final String BG_EXPOSURE_FAMILY_PPM = "ppm";

    private static final StringProperty bgExposureModeBrightfieldProperty =
            PathPrefs.createPersistentPreference("qpscBgExposureMode.brightfield", BG_EXPOSURE_MODE_PROFILE);
    private static final StringProperty bgExposureModePpmProperty =
            PathPrefs.createPersistentPreference("qpscBgExposureMode.ppm", BG_EXPOSURE_MODE_TARGET);

    /**
     * Returns the saved exposure-mode pick for the given modality family
     * ({@code "brightfield"} or {@code "ppm"}). Unknown families fall back
     * to {@link #BG_EXPOSURE_MODE_PROFILE}.
     */
    public static String getBgExposureMode(String modalityFamily) {
        String raw;
        if (BG_EXPOSURE_FAMILY_BRIGHTFIELD.equalsIgnoreCase(modalityFamily)) {
            raw = bgExposureModeBrightfieldProperty.get();
        } else if (BG_EXPOSURE_FAMILY_PPM.equalsIgnoreCase(modalityFamily)) {
            raw = bgExposureModePpmProperty.get();
        } else {
            return BG_EXPOSURE_MODE_PROFILE;
        }
        if (BG_EXPOSURE_MODE_PROFILE.equals(raw)
                || BG_EXPOSURE_MODE_TARGET.equals(raw)
                || BG_EXPOSURE_MODE_OVERRIDE.equals(raw)) {
            return raw;
        }
        return BG_EXPOSURE_MODE_PROFILE;
    }

    public static void setBgExposureMode(String modalityFamily, String value) {
        if (value == null) {
            value = BG_EXPOSURE_MODE_PROFILE;
        }
        if (BG_EXPOSURE_FAMILY_BRIGHTFIELD.equalsIgnoreCase(modalityFamily)) {
            bgExposureModeBrightfieldProperty.set(value);
        } else if (BG_EXPOSURE_FAMILY_PPM.equalsIgnoreCase(modalityFamily)) {
            bgExposureModePpmProperty.set(value);
        }
    }

    // ================== SINGLE-SNAP MODALITY EXPOSURE ==================
    // Persisted unified exposure (ms) used by non-rotation modalities
    // (brightfield, widefield fluorescence) when building acquisition
    // commands. The Live Viewer Camera tab's exposure field updates this
    // so the Bounded Acquisition workflow inherits the user's current value.
    private static final StringProperty lastUnifiedExposureMs =
            PathPrefs.createPersistentPreference("LastUnifiedExposureMs", "50.0");

    public static double getLastUnifiedExposureMs() {
        try {
            return Double.parseDouble(lastUnifiedExposureMs.get());
        } catch (NumberFormatException e) {
            return 50.0;
        }
    }

    public static void setLastUnifiedExposureMs(double exposureMs) {
        lastUnifiedExposureMs.set(String.valueOf(exposureMs));
    }

    // Per-modality illumination intensity (Camera tab single-source modes
    // like Brightfield). Stored as one delimited blob keyed by modality so
    // BF, BF on a second config, etc. don't clobber each other -- mirrors
    // the per-channel intensity store. NOT used for channel-based modalities
    // (FL / BF+IF) which key by (modality, channelId).
    private static final StringProperty lastModalityIlluminationsSaved =
            PathPrefs.createPersistentPreference("LastModalityIlluminations", "");

    public static Double getLastModalityIllumination(String modality) {
        if (modality == null) return null;
        String blob = lastModalityIlluminationsSaved.getValue();
        if (blob == null || blob.isEmpty()) return null;
        String needle = modality + "=";
        for (String entry : blob.split(";")) {
            if (entry.startsWith(needle)) {
                try {
                    return Double.parseDouble(entry.substring(needle.length()));
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
        }
        return null;
    }

    public static void setLastModalityIllumination(String modality, double value) {
        if (modality == null) return;
        String blob = lastModalityIlluminationsSaved.getValue();
        if (blob == null) blob = "";
        String key = modality + "=";
        java.util.List<String> rebuilt = new java.util.ArrayList<>();
        boolean replaced = false;
        for (String entry : blob.split(";")) {
            if (entry.isEmpty()) continue;
            if (entry.startsWith(key)) {
                rebuilt.add(key + value);
                replaced = true;
            } else {
                rebuilt.add(entry);
            }
        }
        if (!replaced) rebuilt.add(key + value);
        lastModalityIlluminationsSaved.setValue(String.join(";", rebuilt));
    }

    // ================== FLAT-FIELD CORRECTION (non-PPM) ==================
    // How non-PPM (monochrome) acquisitions are corrected. JAI/PPM uses a WB-mode selector that
    // implicitly controls background correction; monochrome needs its own choice.
    private static final StringProperty flatfieldMethod = PathPrefs.createPersistentPreference(
            "flatfieldMethod", qupath.ext.qpsc.model.FlatfieldMethod.BACKGROUND.name());

    private static final StringProperty flatfieldProfileFolder =
            PathPrefs.createPersistentPreference("flatfieldProfileFolder", "");

    public static qupath.ext.qpsc.model.FlatfieldMethod getFlatfieldMethod() {
        return qupath.ext.qpsc.model.FlatfieldMethod.fromName(flatfieldMethod.get());
    }

    public static void setFlatfieldMethod(qupath.ext.qpsc.model.FlatfieldMethod method) {
        flatfieldMethod.set(method.name());
    }

    public static String getFlatfieldProfileFolder() {
        return flatfieldProfileFolder.get();
    }

    public static void setFlatfieldProfileFolder(String folder) {
        flatfieldProfileFolder.set(folder);
    }

    // ================== GENERIC DYNAMIC PREFERENCES ==================
    // For preferences with dynamic keys (e.g., camera presets keyed by modality+objective).
    // Uses Java Preferences API directly since PathPrefs requires compile-time key names.

    private static final java.util.prefs.Preferences DYNAMIC_PREFS = java.util.prefs.Preferences.userNodeForPackage(
                    PersistentPreferences.class)
            .node("dynamic");

    /**
     * Get a string preference by dynamic key.
     *
     * @param key Preference key
     * @param defaultValue Default if not set
     * @return Stored value or default
     */
    public static String getStringPreference(String key, String defaultValue) {
        return DYNAMIC_PREFS.get(key, defaultValue);
    }

    /**
     * Set a string preference by dynamic key.
     *
     * @param key Preference key
     * @param value Value to store
     */
    public static void setStringPreference(String key, String value) {
        if (value == null) {
            DYNAMIC_PREFS.remove(key);
        } else {
            DYNAMIC_PREFS.put(key, value);
        }
    }

    // ================== Z-BAR PANEL (LIVE VIEWER) ==================
    // Per-scanner ranges for the two-bar Z movement widget in the Live Viewer's
    // Navigate tab. Stored via the dynamic-prefs API so the scanner key can be
    // appended at runtime.

    /**
     * Returns the saved coarse-bar range for the given scanner as {min, max} in
     * microns, or null if no override has been saved (caller should fall back
     * to the full stage Z limits).
     */
    public static double[] getZBarCoarseRange(String scanner) {
        if (scanner == null || scanner.isEmpty()) return null;
        String raw = DYNAMIC_PREFS.get("ZBarCoarseRange:" + scanner, null);
        if (raw == null) return null;
        String[] parts = raw.split(",");
        if (parts.length != 2) return null;
        try {
            return new double[] {Double.parseDouble(parts[0]), Double.parseDouble(parts[1])};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public static void setZBarCoarseRange(String scanner, double min, double max) {
        if (scanner == null || scanner.isEmpty()) return;
        DYNAMIC_PREFS.put("ZBarCoarseRange:" + scanner, min + "," + max);
        flushDynamicPrefs();
    }

    /**
     * Returns the saved fine-bar half-width (microns) for the given scanner,
     * or the supplied default if none has been saved.
     */
    public static double getZBarFineHalfWidth(String scanner, double defaultUm) {
        if (scanner == null || scanner.isEmpty()) return defaultUm;
        String raw = DYNAMIC_PREFS.get("ZBarFineHalfWidth:" + scanner, null);
        if (raw == null) return defaultUm;
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException ex) {
            return defaultUm;
        }
    }

    public static void setZBarFineHalfWidth(String scanner, double halfWidthUm) {
        if (scanner == null || scanner.isEmpty()) return;
        DYNAMIC_PREFS.put("ZBarFineHalfWidth:" + scanner, Double.toString(halfWidthUm));
        flushDynamicPrefs();
    }

    /**
     * Force the dynamic-prefs node to flush to its backing store. Without this,
     * a {@code Preferences.put()} may live only in memory and be lost when the
     * JVM exits -- particularly observed on Windows (registry-backed prefs).
     * Used by the Z-bar setters above; other dynamic-prefs callers (camera
     * presets, etc.) may want the same treatment if they show similar symptoms.
     */
    private static void flushDynamicPrefs() {
        try {
            DYNAMIC_PREFS.flush();
        } catch (java.util.prefs.BackingStoreException ex) {
            // Best-effort persistence: log at debug since the in-memory value
            // still works for the current session.
            org.slf4j.LoggerFactory.getLogger(PersistentPreferences.class)
                    .debug("Dynamic prefs flush failed: {}", ex.getMessage());
        }
    }
}
