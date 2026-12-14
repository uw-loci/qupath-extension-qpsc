package qupath.ext.qpsc.stitching;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.basicstitching.workflow.StitchInfoFile;
import qupath.ext.qpsc.geometry.StageImageTransform;
import qupath.ext.qpsc.model.StitchingMetadata;
import qupath.ext.qpsc.utilities.ImageMetadataManager;

/**
 * QPSC's part of the stitch record that tiles-to-pyramid writes beside every stitched image
 * ({@code <image stem>.stitch-info.txt}): keep it attached to the image through QPSC's renames, and
 * add what only QPSC knows -- the acquisition.
 *
 * <p>Every method swallows failures, including {@link LinkageError}: the record describes an image,
 * it is never a reason to fail producing one, and a tiles-to-pyramid older than 0.7.1 has no
 * {@code StitchInfoFile} at all -- the image then simply has no record.
 */
public final class StitchInfoSupport {

    private static final Logger logger = LoggerFactory.getLogger(StitchInfoSupport.class);

    /** Files the acquisition leaves beside the tiles that belong in the record, by name prefix. */
    private static final String[] ACQUISITION_FILES = {
        "acquisition_command_",
        "acquisition_metadata",
        "MMproperties",
        "autofocus_diagnostic_",
        "tile_manifest",
        "tile_measurements",
        "image_positions_metadata",
        "TileConfiguration_Stage",
        "TileRegistration.txt"
    };

    private StitchInfoSupport() {}

    /**
     * Move the record to follow its image after a rename.
     *
     * @param from the image's old path
     * @param to the image's new path
     */
    public static void moveWith(File from, File to) {
        try {
            StitchInfoFile.moveWith(from.toPath(), to.toPath());
        } catch (LinkageError | RuntimeException e) {
            logger.debug("Stitch record not moved ({}): {}", from.getName(), e.toString());
        }
    }

    /**
     * Append the {@code [acquisition]} section: what was acquired, with which hardware and
     * settings, where the acquisition's own files are, and the acquisition command itself.
     *
     * @param image the stitched image, at its final name
     * @param metadata the stitch metadata, or null when the caller has none (recovery)
     * @param tileFolder folder the tiles were stitched from; a temporary isolation folder is
     *     resolved to the acquisition folder it came from
     * @param extra additional entries the caller knows (e.g. angle, how it was produced); may be empty
     */
    public static void appendAcquisition(
            String image, StitchingMetadata metadata, File tileFolder, Map<String, String> extra) {
        if (image == null) {
            return;
        }
        try {
            Map<String, String> entries = new LinkedHashMap<>();
            if (metadata != null) {
                put(entries, "sample", metadata.sampleName);
                put(entries, "modality", metadata.modality);
                put(entries, "objective", metadata.objective);
                put(entries, "detector", metadata.detector);
                put(entries, "microscope", metadata.sourceMicroscope);
                put(entries, "region", metadata.annotationName);
                put(entries, "angle / channel", metadata.angle);
                put(entries, "image index", metadata.imageIndex);
                if (metadata.parentEntry != null) {
                    put(entries, "parent image", metadata.parentEntry.getImageName());
                }
                put(entries, "offset in parent (um)", metadata.xOffset + ", " + metadata.yOffset);
                put(entries, "flipped relative to parent (X, Y)", metadata.flipX + ", " + metadata.flipY);
                if (metadata.stageBoundsX1Um != null) {
                    put(
                            entries,
                            "stage bounds (um)",
                            metadata.stageBoundsX1Um + ", " + metadata.stageBoundsY1Um + " to "
                                    + metadata.stageBoundsX2Um + ", " + metadata.stageBoundsY2Um);
                }
                if (metadata.fovXUm != null) {
                    put(entries, "field of view (um)", metadata.fovXUm + " x " + metadata.fovYUm);
                }
            }
            entries.putAll(extra);
            try {
                StageImageTransform t = StageImageTransform.current();
                boolean[] flips = t.stitcherFlipFlags();
                put(entries, "stage/camera transform", t.toString());
                put(entries, "stitcher axis negation (X, Y)", flips[0] + ", " + flips[1]);
            } catch (RuntimeException | LinkageError e) {
                // Preference-backed; must not cost the rest of the section when unavailable.
                logger.debug("Stage/camera transform unavailable for the stitch record: {}", e.toString());
            }
            String version = qupath.lib.common.GeneralTools.getPackageVersion(StitchInfoSupport.class);
            put(entries, "QPSC", version != null ? version : "dev");

            String wbMode = whiteBalanceMode(tileFolder);
            put(entries, "white balance", wbMode != null ? whiteBalanceLabel(wbMode) : "not recorded");
            String bgFolder = commandFlag(tileFolder, BG_FOLDER_FLAG);
            String bgProfile = commandFlag(tileFolder, BG_PROFILE_FLAG);
            put(
                    entries,
                    "background profile",
                    bgProfile != null ? bgProfile : (bgFolder != null ? "not recorded" : "none"));
            put(entries, "background folder", bgFolder != null ? bgFolder : "none (no background correction)");

            String flatfield = flatfieldProfile(tileFolder);
            put(entries, "BaSiC profile", flatfield != null ? flatfield : "none");
            put(entries, "background drift correction", backgroundDriftCorrection(tileFolder));

            File acquisitionDir = acquisitionFolder(tileFolder);
            List<String> lines = new ArrayList<>();
            if (acquisitionDir != null) {
                put(entries, "acquisition folder", acquisitionDir.getAbsolutePath());
                File[] files = acquisitionDir.listFiles(File::isFile);
                if (files != null) {
                    Arrays.sort(files);
                    List<String> recorded = new ArrayList<>();
                    for (File f : files) {
                        for (String prefix : ACQUISITION_FILES) {
                            if (f.getName().startsWith(prefix)) {
                                recorded.add(f.getName());
                                break;
                            }
                        }
                    }
                    if (!recorded.isEmpty()) {
                        put(entries, "acquisition files", String.join(", ", recorded));
                    }
                    lines.addAll(acquisitionCommand(files));
                }
            }
            StitchInfoFile.append(Path.of(image), List.of(new StitchInfoFile.Section("acquisition", entries, lines)));
        } catch (LinkageError | RuntimeException e) {
            logger.debug("Acquisition section not added to stitch record for {}: {}", image, e.toString());
        }
    }

    /**
     * The folder the acquisition wrote, from the folder a stitch read. QPSC stitches each
     * angle/channel out of a temporary {@code _temp_*} directory inside the acquisition folder, so
     * walk up past those.
     */
    static File acquisitionFolder(File tileFolder) {
        File dir = tileFolder;
        while (dir != null && dir.getName().startsWith("_temp_")) {
            dir = dir.getParentFile();
        }
        return dir;
    }

    /**
     * The white balance mode an acquisition ran with: the {@code --wb-mode} value (protocol
     * name, e.g. {@code "off"}, {@code "per_angle"}) in the newest acquisition command beside
     * its tiles. {@code null} when there is no command file or it has no {@code --wb-mode}
     * (an acquisition that predates the flag). Never throws; a missing or "off" white balance
     * is a normal answer, not an error.
     *
     * @param tileFolder folder the tiles were stitched from (a temporary isolation folder is
     *     resolved to its acquisition folder); may be null
     */
    public static String whiteBalanceMode(File tileFolder) {
        return commandFlag(tileFolder, WB_MODE_FLAG);
    }

    /**
     * Stamps on an imported entry what the acquisition record beside its tiles says: the white
     * balance mode and the background profile. Every import site of a stitched image calls this,
     * so an image imported through the multichannel merge carries the same facts as one imported
     * directly. Null or missing values remove the keys; nothing here throws.
     */
    public static void stampEntry(qupath.lib.projects.ProjectImageEntry<?> entry, File tileFolder) {
        if (entry == null) {
            return;
        }
        ImageMetadataManager.setWhiteBalance(entry, whiteBalanceMode(tileFolder));
        ImageMetadataManager.setBackgroundProfile(entry, backgroundProfile(tileFolder));
        ImageMetadataManager.setFlatfieldProfile(entry, flatfieldProfile(tileFolder));
        ImageMetadataManager.setBackgroundDriftCorrection(entry, backgroundDriftCorrection(tileFolder));
    }

    /**
     * The LC-PolScope background drift correction an acquisition ran with, from {@code --bg-drift}
     * and {@code --bg-drift-interval-min} in the newest acquisition command beside its tiles: "ON,
     * background spot every N min", "ON, tile glass only" or "OFF". Null when the command has no
     * {@code --bg-drift} (not LC-PolScope, or a QPSC from before the flag). Never throws.
     */
    public static String backgroundDriftCorrection(File tileFolder) {
        String flag = commandFlagHereOrParent(tileFolder, BG_DRIFT_FLAG);
        if (flag == null) {
            return null;
        }
        boolean on = "on".equals(flag);
        double interval = 0.0;
        String minutes = on ? commandFlagHereOrParent(tileFolder, BG_DRIFT_INTERVAL_FLAG) : null;
        if (minutes != null) {
            try {
                interval = Double.parseDouble(minutes);
            } catch (NumberFormatException e) {
                return "ON, interval not read (" + minutes + ")";
            }
        }
        return qupath.ext.qpsc.preferences.PersistentPreferences.describeBackgroundDrift(on, interval);
    }

    /**
     * The background profile an acquisition was corrected with: the {@code --bg-profile} value in
     * the newest acquisition command beside its tiles, or null when the command has none (no
     * background correction, or an acquisition from before profiles). Never throws.
     */
    public static String backgroundProfile(File tileFolder) {
        return commandFlag(tileFolder, BG_PROFILE_FLAG);
    }

    /**
     * The BaSiC profile folder an acquisition was corrected with: the {@code --flatfield-folder}
     * value in the newest acquisition command beside its tiles, or null. Never throws.
     */
    public static String flatfieldProfile(File tileFolder) {
        return commandFlag(tileFolder, FLATFIELD_FLAG);
    }

    /**
     * The objective an acquisition ran with: the {@code --objective} value in the newest
     * acquisition command in this folder, or in its parent when the folder is one channel of a
     * multichannel region. Null when there is none. Never throws.
     */
    public static String acquiredObjective(File tileFolder) {
        return commandFlagHereOrParent(tileFolder, OBJECTIVE_FLAG);
    }

    /** The detector an acquisition ran with ({@code --detector}); see {@link #acquiredObjective}. */
    public static String acquiredDetector(File tileFolder) {
        return commandFlagHereOrParent(tileFolder, DETECTOR_FLAG);
    }

    private static String commandFlagHereOrParent(File tileFolder, java.util.regex.Pattern flag) {
        if (tileFolder == null) {
            return null;
        }
        String value = commandFlag(tileFolder, flag);
        if (value == null && tileFolder.getParentFile() != null) {
            value = commandFlag(tileFolder.getParentFile(), flag);
        }
        return value;
    }

    /** One flag's value from the newest acquisition command beside the tiles; null when absent. */
    private static String commandFlag(File tileFolder, java.util.regex.Pattern flag) {
        try {
            File dir = tileFolder != null ? acquisitionFolder(tileFolder) : null;
            File[] files = dir != null ? dir.listFiles(File::isFile) : null;
            File newest = files != null ? newestCommandFile(files) : null;
            if (newest == null) {
                return null;
            }
            java.util.regex.Matcher m = flag.matcher(Files.readString(newest.toPath(), StandardCharsets.UTF_8));
            return m.find() ? m.group(1) : null;
        } catch (IOException | RuntimeException e) {
            logger.debug("Flag {} not read for {}: {}", flag.pattern(), tileFolder, e.toString());
            return null;
        }
    }

    private static final java.util.regex.Pattern BG_DRIFT_FLAG =
            java.util.regex.Pattern.compile("--bg-drift\\s+(on|off)\\b");
    private static final java.util.regex.Pattern BG_DRIFT_INTERVAL_FLAG =
            java.util.regex.Pattern.compile("--bg-drift-interval-min\\s+([0-9.]+)");
    private static final java.util.regex.Pattern WB_MODE_FLAG = java.util.regex.Pattern.compile("--wb-mode\\s+(\\S+)");
    private static final java.util.regex.Pattern BG_PROFILE_FLAG =
            java.util.regex.Pattern.compile("--bg-profile\\s+(\\S+)");
    private static final java.util.regex.Pattern FLATFIELD_FLAG = java.util.regex.Pattern.compile(
            "--flatfield-folder\\s+\"?([^\"\\r\\n]+?)\"?(?:\\s+--|\\s+\\\\|\\s*$)", java.util.regex.Pattern.MULTILINE);
    private static final java.util.regex.Pattern OBJECTIVE_FLAG =
            java.util.regex.Pattern.compile("--objective\\s+\"?([^\"\\s\\\\]+)");
    private static final java.util.regex.Pattern DETECTOR_FLAG =
            java.util.regex.Pattern.compile("--detector\\s+\"?([^\"\\s\\\\]+)");
    private static final java.util.regex.Pattern BG_FOLDER_FLAG =
            java.util.regex.Pattern.compile("--bg-folder\\s+(\\S+)");

    /** The dialog's name for a white balance protocol name ("per_angle" -> "Per-angle (PPM)"); unknown names as given. */
    public static String whiteBalanceLabel(String protocolName) {
        if (protocolName == null) {
            return null;
        }
        for (qupath.ext.qpsc.model.WbMode mode : qupath.ext.qpsc.model.WbMode.values()) {
            if (mode.getProtocolName().equals(protocolName)) {
                return mode.getDisplayName() + " (" + protocolName + ")";
            }
        }
        return protocolName;
    }

    private static File newestCommandFile(File[] files) {
        File newest = null;
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith("acquisition_command_")
                    && n.endsWith(".txt")
                    && (newest == null || n.compareTo(newest.getName()) > 0)) {
                newest = f;
            }
        }
        return newest;
    }

    /**
     * The newest acquisition command, verbatim minus its comment header: every flag the server was
     * started with (channels, exposures, focus channel, autofocus, white balance, Z-stack...).
     */
    private static List<String> acquisitionCommand(File[] files) {
        File newest = newestCommandFile(files);
        if (newest == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        out.add("acquisition command (" + newest.getName() + "):");
        try {
            for (String line : Files.readAllLines(newest.toPath(), StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) {
                    out.add("    " + t);
                }
            }
        } catch (IOException e) {
            out.add("    (unreadable: " + e.getMessage() + ")");
        }
        return out;
    }

    private static void put(Map<String, String> entries, String key, Object value) {
        if (value != null) {
            entries.put(key, String.valueOf(value));
        }
    }
}
