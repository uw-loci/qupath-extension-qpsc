package qupath.ext.qpsc.controller;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.stage.DirectoryChooser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.basicstitching.config.StitchingConfig;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.controller.workflow.StitchingRegistration;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.preferences.StitchingFormatPreference;
import qupath.ext.qpsc.project.ImageNameGenerator;
import qupath.ext.qpsc.project.ProjectEntryReservation;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.notification.NotificationEvent;
import qupath.ext.qpsc.service.notification.NotificationPriority;
import qupath.ext.qpsc.service.notification.NotificationService;
import qupath.ext.qpsc.stitching.StitchPlaceholderImage;
import qupath.ext.qpsc.stitching.TileFolderInspector;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.ThemeColors;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.ui.acquisition.StitchingQueueWindow;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.ext.qpsc.utilities.MinorFunctions;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/**
 * Recovery workflow for re-stitching tiles after a failed stitching step.
 *
 * <p>When acquisition completes but stitching fails, tiles remain in the TempTiles
 * directory with their TileConfiguration.txt files. This workflow lets the user
 * select that tile folder, re-run stitching, and import the results into the
 * current QuPath project.
 *
 * <p>Access via: Extensions > QPSC > Utilities > Re-stitch Tiles
 */
public class StitchingRecoveryWorkflow {

    private static final Logger logger = LoggerFactory.getLogger(StitchingRecoveryWorkflow.class);

    /**
     * Entry point - shows dialog and runs stitching recovery.
     */
    public static void run() {
        run(null, null);
    }

    /**
     * Opens the recovery dialog on a given tile folder (for tiles held after a failed run).
     *
     * @param tileFolder the folder to fill in, or null to let the operator browse
     * @param onFinished called with true once every angle stitched and imported, false when the
     *     dialog is canceled or anything failed; may be null
     */
    public static void run(File tileFolder, java.util.function.Consumer<Boolean> onFinished) {
        java.util.function.Consumer<Boolean> done = onFinished != null ? onFinished : ok -> {};
        logger.info("Starting stitching recovery workflow{}", tileFolder == null ? "" : " for " + tileFolder);

        QuPathGUI gui = QuPathGUI.getInstance();
        Project<BufferedImage> project = gui.getProject();

        if (project == null) {
            UserErrors.show(
                    logger,
                    "No Project Open",
                    "Please open or create a QuPath project first.\n"
                            + "The stitched images will be added to the current project.");
            done.accept(false);
            return;
        }

        Platform.runLater(() -> showRecoveryDialog(gui, project, tileFolder, done));
    }

    /**
     * Stitches a tile folder and adds the result to the open project with no dialog, using what
     * the Re-stitch dialog would open with: the folder's recorded pixel size, the stitching format
     * and compression preferences, every tile folder, and the parallel preference. Runs on the
     * calling thread, which must not be the FX thread.
     *
     * @param tileFolder the region folder holding TileConfiguration.txt (or its angle folders)
     * @return null when every image stitched and was imported, otherwise why not
     */
    public static String stitchWithoutDialog(File tileFolder) {
        QuPathGUI gui = QuPathGUI.getInstance();
        Project<BufferedImage> project = gui != null ? gui.getProject() : null;
        if (project == null) {
            return "no QuPath project is open";
        }
        PixelSizeResolution pixel = resolveRecoveryPixelSize(tileFolder);
        if (pixel == null) {
            return "no pixel size is recorded for " + tileFolder;
        }
        StitchingConfig.OutputFormat format;
        try {
            format = StitchingFormatPreference.get();
        } catch (Exception e) {
            format = StitchingConfig.OutputFormat.OME_TIFF;
        }
        OMEPyramidWriter.CompressionType compression;
        try {
            compression = QPPreferenceDialog.getCompressionTypeProperty();
        } catch (Exception e) {
            compression = OMEPyramidWriter.CompressionType.LZW;
        }
        if (!StitchingFormatPreference.compressionTypesFor(format).contains(compression)) {
            compression = OMEPyramidWriter.CompressionType.LZW;
        }
        logger.info(
                "Stitching {} without a dialog: pixel size {} um {}, {}, {}",
                tileFolder,
                pixel.micronsPerPixel(),
                pixel.source(),
                format,
                compression);
        boolean ok = executeRecoveryStitching(
                tileFolder.getAbsolutePath(),
                pixel.micronsPerPixel(),
                compression.name(),
                "",
                format,
                PersistentPreferences.getRestitchParallelAngles(),
                gui,
                project);
        return ok ? null : "stitching or import failed (see the log)";
    }

    private static void showRecoveryDialog(
            QuPathGUI gui,
            Project<BufferedImage> project,
            File prefillFolder,
            java.util.function.Consumer<Boolean> onFinished) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Re-stitch Tiles");
        dialog.setHeaderText("Recover a failed stitching step by re-stitching existing tiles");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        // Tile folder selection
        Label folderLabel = new Label("Tile folder:");
        TextField folderField = new TextField();
        folderField.setPromptText("Browse to folder containing TileConfiguration.txt...");
        folderField.setPrefWidth(400);
        Button browseButton = new Button("Browse...");

        // Pixel size: empty until a folder is chosen, then that folder's recorded value (or the operator's)
        Label pixelLabel = new Label("Pixel size (um):");
        TextField pixelField = new TextField();
        Label pixelSourceLabel = new Label();
        pixelSourceLabel.setStyle("-fx-font-size: 0.85em; -fx-text-fill: " + ThemeColors.MUTED + ";");

        // No remembered or default value: a pixel size is a property of the objective and camera the
        // tiles were taken with, so it comes from that folder's records or from the operator. A
        // value left from another camera's run stitches at the wrong scale (2026-12-01).
        pixelField.setPromptText("select a folder");
        pixelSourceLabel.setText("");
        pixelField.setPrefWidth(100);

        // Metadata status label (updated when folder is selected)
        Label metadataLabel = new Label();
        metadataLabel.setWrapText(true);
        metadataLabel.setStyle("-fx-font-size: 0.85em;");

        // What choosing a folder does, by browsing or when the dialog opens on a held folder.
        String[] lastResolvedFolder = {null};
        java.util.function.Consumer<File> applyFolder = selected -> {
            lastResolvedFolder[0] = selected.getAbsolutePath();
            folderField.setText(selected.getAbsolutePath());
            // Resolve pixel size: acquisition_info.txt -> microscope config -> acquisition_metadata.json
            // -> tile metadata; nothing found leaves the field empty for the operator.
            PixelSizeResolution ps = resolveRecoveryPixelSize(selected);
            if (ps != null) {
                pixelField.setText(String.valueOf(ps.micronsPerPixel()));
                pixelSourceLabel.setText(ps.source());
                logger.info("Resolved recovery pixel size: {} um {}", ps.micronsPerPixel(), ps.source());
            } else {
                pixelField.setText("");
                pixelField.setPromptText("enter it");
                pixelSourceLabel.setText("(not found in this folder's records -- enter it)");
                logger.info("No recorded pixel size for {}; the operator must enter it", selected);
            }
            // Show acquisition metadata status
            Properties info = readAcquisitionInfo(selected);
            if (info != null) {
                metadataLabel.setText("Sample: " + info.getProperty("sample_name", "?")
                        + " | Modality: " + info.getProperty("modality", "?")
                        + " | Objective: " + info.getProperty("objective", "?"));
                metadataLabel.setStyle("-fx-font-size: 0.85em; -fx-text-fill: " + ThemeColors.SUCCESS + ";");
            } else {
                metadataLabel.setText("No acquisition metadata found -- will use folder name");
                metadataLabel.setStyle("-fx-font-size: 0.85em; -fx-text-fill: " + ThemeColors.WARNING + ";");
            }
        };

        browseButton.setOnAction(e -> {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle("Select Tile Folder");

            // Try to start at the project directory
            try {
                File projectDir = project.getPath().getParent().toFile();
                if (projectDir.exists()) {
                    chooser.setInitialDirectory(projectDir);
                }
            } catch (Exception ignored) {
                // Use default directory
            }

            File selected = chooser.showDialog(dialog.getOwner());
            if (selected != null) {
                applyFolder.accept(selected);
            }
        });

        HBox folderBox = new HBox(10, folderField, browseButton);
        HBox.setHgrow(folderField, Priority.ALWAYS);
        HBox pixelBox = new HBox(8, pixelField, pixelSourceLabel);
        pixelBox.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        // Output format -- OME_TIFF or OME_ZARR. Declared before compression so
        // the format-change listener can re-filter the compression choices.
        Label formatLabel = new Label("Output format:");
        ComboBox<StitchingConfig.OutputFormat> formatCombo = new ComboBox<>();
        formatCombo.getItems().addAll(StitchingConfig.OutputFormat.values());
        try {
            formatCombo.setValue(StitchingFormatPreference.get());
        } catch (Exception e) {
            formatCombo.setValue(StitchingConfig.OutputFormat.OME_TIFF);
        }

        // Compression -- choices filtered by the current format. Mirrors
        // StitchingFormatPreference.compressionTypesFor so the recovery
        // dialog can never select a codec the writer would reject (the
        // previous hardcoded "Uncompressed" / "zstd" strings would throw
        // IllegalArgumentException at UtilityFunctions.getCompressionType
        // for the TIFF path).
        Label compressionLabel = new Label("Compression:");
        ComboBox<OMEPyramidWriter.CompressionType> compressionCombo = new ComboBox<>();
        compressionCombo.getItems().setAll(StitchingFormatPreference.compressionTypesFor(formatCombo.getValue()));
        OMEPyramidWriter.CompressionType prefCompression;
        try {
            prefCompression = QPPreferenceDialog.getCompressionTypeProperty();
        } catch (Exception e) {
            prefCompression = OMEPyramidWriter.CompressionType.LZW;
        }
        compressionCombo.setValue(
                compressionCombo.getItems().contains(prefCompression)
                        ? prefCompression
                        : OMEPyramidWriter.CompressionType.LZW);

        formatCombo.valueProperty().addListener((obs, oldFormat, newFormat) -> {
            List<OMEPyramidWriter.CompressionType> allowed = StitchingFormatPreference.compressionTypesFor(newFormat);
            OMEPyramidWriter.CompressionType current = compressionCombo.getValue();
            compressionCombo.getItems().setAll(allowed);
            compressionCombo.setValue(allowed.contains(current) ? current : OMEPyramidWriter.CompressionType.LZW);
        });

        // Matching string
        Label matchLabel = new Label("Matching string:");
        TextField matchField = new TextField("");
        // Empty or "." selects every tile folder (anything holding a TileConfiguration.txt), which
        // is what a held region needs. "." used to be a literal substring, so it found only the PPM
        // angle folders and none of the LC-PolScope or fluorescence ones. Anything else matches by
        // part of the name.
        matchField.setPromptText("empty or . = every tile folder, or part of a name: 0.0, DAPI, retardance");
        matchField.setPrefWidth(200);

        // Parallel duplicate-image-type checkbox. The sibling subdirectories are polarization angles
        // (PPM) or fluorescence channels -- same thing to the stitcher: images of one field captured
        // at one stage position, which share a single registration solve.
        CheckBox parallelCheck = new CheckBox("Stitch duplicate image types (angles/channels) in parallel");
        parallelCheck.setSelected(PersistentPreferences.getRestitchParallelAngles());
        parallelCheck.setTooltip(
                new Tooltip("Stitch the sibling subdirectories (polarization angles, or fluorescence channels) "
                        + "simultaneously. Faster on SSDs;\n"
                        + "disable for spinning-disk HDDs to avoid I/O thrashing.\n"
                        + "With tile registration on, the first subdirectory is solved first and the rest "
                        + "reuse that solve, so they stay co-registered."));

        // Info label
        Label infoLabel = new Label("Select the folder that contains tile subdirectories (angle or channel folders)\n"
                + "with TileConfiguration.txt files. Use \".\" as matching string to stitch\n"
                + "all subdirectories, or enter a specific name to stitch one.\n\n"
                + "If you see _temp_* folders from a crash, select the _temp_* folder\n"
                + "and use the angle name (e.g., \"90.0\") as matching string.");
        infoLabel.setWrapText(true);
        infoLabel.setStyle("-fx-font-style: italic;");

        grid.add(infoLabel, 0, 0, 3, 1);
        grid.add(folderLabel, 0, 1);
        grid.add(folderBox, 1, 1, 2, 1);
        grid.add(metadataLabel, 0, 2, 3, 1);
        grid.add(pixelLabel, 0, 3);
        grid.add(pixelBox, 1, 3, 2, 1);
        grid.add(formatLabel, 0, 4);
        grid.add(formatCombo, 1, 4);
        grid.add(compressionLabel, 0, 5);
        grid.add(compressionCombo, 1, 5);
        grid.add(matchLabel, 0, 6);
        grid.add(matchField, 1, 6);
        grid.add(parallelCheck, 0, 7, 3, 1);

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        // Disable OK until folder is set
        Button okButton = (Button) dialog.getDialogPane().lookupButton(ButtonType.OK);
        okButton.setText("Stitch & Import");
        okButton.setDisable(true);

        // Stitch & Import needs a folder and a positive pixel size; a typed folder path is resolved
        // like a browsed one, so its recorded pixel size replaces whatever the field held.
        Runnable updateOk = () -> {
            String folder = folderField.getText();
            boolean folderOk = folder != null && !folder.isBlank() && new File(folder.trim()).isDirectory();
            okButton.setDisable(!folderOk || parsePositive(pixelField.getText()) == null);
        };
        folderField.textProperty().addListener((obs, old, val) -> {
            if (val != null && !val.isBlank() && new File(val.trim()).isDirectory()) {
                File typed = new File(val.trim());
                if (!typed.getAbsolutePath().equals(lastResolvedFolder[0])) {
                    lastResolvedFolder[0] = typed.getAbsolutePath();
                    applyFolder.accept(typed);
                }
            }
            updateOk.run();
        });
        pixelField.textProperty().addListener((obs, old, val) -> updateOk.run());

        if (prefillFolder != null && prefillFolder.isDirectory()) {
            applyFolder.accept(prefillFolder);
        }

        DialogOwner.own(dialog);
        var answer = dialog.showAndWait();
        if (answer.isEmpty() || answer.get() != ButtonType.OK) {
            onFinished.accept(false);
        }
        answer.ifPresent(result -> {
            if (result == ButtonType.OK) {
                String tileFolder = folderField.getText().trim();
                Double parsed = parsePositive(pixelField.getText());
                if (parsed == null) {
                    UserErrors.show(logger, "Invalid Pixel Size", "Enter the pixel size in microns per pixel.");
                    onFinished.accept(false);
                    return;
                }
                double pixelSize = parsed;
                PersistentPreferences.setRestitchParallelAngles(parallelCheck.isSelected());
                // Compression must be passed as the enum's name() so
                // UtilityFunctions.getCompressionType(...) can map it back via
                // OMEPyramidWriter.CompressionType.valueOf.
                String compression = compressionCombo.getValue().name();
                String matchingString = matchField.getText().trim();
                StitchingConfig.OutputFormat outputFormat = formatCombo.getValue();
                boolean parallel = parallelCheck.isSelected();

                // Run stitching in background
                final String finalMatch = matchingString;
                Thread stitchThread = new Thread(() -> {
                    boolean allOk = false;
                    try {
                        allOk = executeRecoveryStitching(
                                tileFolder, pixelSize, compression, finalMatch, outputFormat, parallel, gui, project);
                    } finally {
                        onFinished.accept(allOk);
                    }
                });
                stitchThread.setDaemon(true);
                stitchThread.setName("StitchingRecovery");
                stitchThread.start();
            }
        });
    }

    /** A resolved pixel size (microns/pixel) and a human-readable label for where it came from. */
    private record PixelSizeResolution(double micronsPerPixel, String source) {}

    /**
     * Resolves the best available pixel size for a selected tile folder, in
     * priority order: the {@code pixel_size} recorded in acquisition_info.txt;
     * then the objective + detector resolved against the microscope config;
     * then {@code acquisition.pixel_size_um} in acquisition_metadata.json;
     * then the tiles' own TIFF resolution metadata.
     *
     * @return the resolved pixel size and its source label, or null if none apply
     */
    private static PixelSizeResolution resolveRecoveryPixelSize(File folder) {
        Properties info = readAcquisitionInfo(folder);
        if (info != null) {
            // 1. Explicit pixel_size recorded at acquisition time (authoritative).
            String recorded = info.getProperty("pixel_size");
            if (recorded != null && !recorded.isBlank()) {
                try {
                    double ps = Double.parseDouble(recorded.trim());
                    if (ps > 0) {
                        return new PixelSizeResolution(ps, "(from acquisition info)");
                    }
                } catch (NumberFormatException ignored) {
                    // fall through to the next source
                }
            }
            // 2. Derive from objective + detector against the microscope config.
            String objective = info.getProperty("objective");
            String detector = info.getProperty("detector_id");
            if (objective != null && !objective.isBlank() && detector != null && !detector.isBlank()) {
                try {
                    MicroscopeConfigManager mgr =
                            MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
                    Double ps = mgr.getHardwarePixelSize(objective, detector);
                    if (ps != null && ps > 0) {
                        return new PixelSizeResolution(ps, "(from config)");
                    }
                } catch (Exception ex) {
                    logger.debug("Could not derive recovery pixel size from config: {}", ex.getMessage());
                }
            }
        }
        // 3. The pixel size the acquisition was planned with, which the microscope server records in
        // acquisition_metadata.json beside the tile folders (the only record a Bounded Acquisition
        // leaves; acquisition_info.txt is written by the annotation workflows).
        Double planned = acquisitionMetadataPixelSize(folder);
        if (planned != null) {
            return new PixelSizeResolution(planned, "(from acquisition_metadata.json)");
        }
        // 4. The tiles' own TIFF resolution metadata.
        double detected = TileFolderInspector.detectPixelSizeFromFolder(folder);
        if (detected > 0) {
            return new PixelSizeResolution(detected, "(from tile metadata)");
        }
        return null;
    }

    /**
     * {@code acquisition.pixel_size_um} from the {@code acquisition_metadata.json} in {@code folder}
     * or its parent, or null when there is none or it is not a positive number.
     */
    static Double acquisitionMetadataPixelSize(File folder) {
        for (File dir = folder; dir != null; dir = dir == folder ? folder.getParentFile() : null) {
            File json = new File(dir, "acquisition_metadata.json");
            if (!json.isFile()) {
                continue;
            }
            try (BufferedReader r = Files.newBufferedReader(json.toPath(), StandardCharsets.UTF_8)) {
                com.google.gson.JsonElement root = com.google.gson.JsonParser.parseReader(r);
                com.google.gson.JsonElement acq =
                        root.isJsonObject() ? root.getAsJsonObject().get("acquisition") : null;
                com.google.gson.JsonElement ps = acq != null && acq.isJsonObject()
                        ? acq.getAsJsonObject().get("pixel_size_um")
                        : null;
                if (ps != null
                        && ps.isJsonPrimitive()
                        && ps.getAsJsonPrimitive().isNumber()) {
                    double v = ps.getAsDouble();
                    if (v > 0 && Double.isFinite(v)) {
                        return v;
                    }
                }
            } catch (IOException | RuntimeException e) {
                logger.debug("Could not read the pixel size from {}: {}", json, e.toString());
            }
            return null;
        }
        return null;
    }

    /** The text as a positive finite number, or null. */
    static Double parsePositive(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            double v = Double.parseDouble(text.trim());
            return v > 0 && Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** @return true when every angle stitched and imported */
    private static boolean executeRecoveryStitching(
            String tileFolder,
            double pixelSize,
            String compression,
            String matchingString,
            StitchingConfig.OutputFormat outputFormat,
            boolean parallel,
            QuPathGUI gui,
            Project<BufferedImage> project) {

        logger.info(
                "Executing recovery stitching: folder={}, pixelSize={}, compression={}, match='{}', format={}, parallel={}",
                tileFolder,
                pixelSize,
                compression,
                matchingString,
                outputFormat,
                parallel);

        File tileFolderFile = new File(tileFolder);
        String annotationName = tileFolderFile.getName(); // tile folder = annotation name

        // Read acquisition metadata from scan type directory
        Properties info = readAcquisitionInfo(tileFolderFile);
        String sampleName;
        String modality = null;
        String objective = null;
        ProjectImageEntry<BufferedImage> parentEntry = null;

        if (info != null) {
            sampleName = info.getProperty("sample_name", tileFolderFile.getName());
            modality = info.getProperty("modality");
            objective = info.getProperty("objective");
            // acquisition_info.txt stores the FULL objective id ("LOCI_OBJECTIVE_OLYMPUS_20X_POL_001"),
            // but the acquisition stitch names files with the SHORT token it parses out of the
            // imaging-mode folder ("ppm_20x_9" -> "20x"). Using the full id verbatim produced correct
            // but unusably long filenames that did not match the acquisition path, so prefer the short
            // form whenever the folder layout supplies one.
            String shortObjective = shortObjectiveFromLayout(tileFolderFile);
            if (shortObjective != null) {
                if (objective != null && !shortObjective.equalsIgnoreCase(objective)) {
                    logger.info(
                            "Naming with short objective '{}' from the imaging-mode folder rather than the "
                                    + "full id '{}' recorded in acquisition_info.txt",
                            shortObjective,
                            objective);
                }
                objective = shortObjective;
            }
            String parentImageName = info.getProperty("parent_image");
            parentEntry = findParentEntry(project, parentImageName);
            logger.info(
                    "Recovery using acquisition info: sample={}, modality={}, objective={}, parent={}",
                    sampleName,
                    modality,
                    objective,
                    parentImageName);
        } else {
            // Fallback: no acquisition_info.txt (old acquisitions)
            sampleName = tileFolderFile.getName();
            logger.info("No acquisition_info.txt found -- using folder name as sample: {}", sampleName);
        }

        // Resolve the modality handler so the recovery import sets the same
        // image type and channel names as the normal post-acquisition stitch.
        // Passing null here was why recovered images came in as generic R/G/B
        // channels with an unnamed (rather than "PPM Subtracted") channel.
        final ModalityHandler modalityHandler =
                (modality != null && !modality.isBlank()) ? ModalityRegistry.getHandler(modality) : null;

        // Compute the next available image index for this sample. Placeholders an earlier run
        // reserved and never filled do not count: this re-stitch fills them instead.
        int imageIndex = 1;
        for (ProjectImageEntry<BufferedImage> entry : project.getImageList()) {
            String name = entry.getImageName();
            if (name != null && name.startsWith(sampleName) && !ProjectEntryReservation.isUnfilled(entry)) {
                imageIndex++;
            }
        }

        // Output goes to <projectDir>/SlideImages, matching the regular
        // acquisition path (TileProcessingUtilities.stitchImagesAndUpdateProject
        // line 131 builds <projectsFolder>/<sampleLabel>/SlideImages).
        // project.getPath() is .../<sampleName>/<sampleName>.qpproj, so
        // project.getPath().getParent() resolves to the sample folder.
        // Not tileFolder.getParent()/SlideImages: that would place output under the
        // imaging-mode folder (or the annotation folder for _temp_* selections)
        // instead of alongside the project.
        final String outputFolder = resolveSlideImagesFolder(project, tileFolderFile);

        File outputDir = new File(outputFolder);
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            logger.error("Failed to create output directory: {}", outputFolder);
            Platform.runLater(() ->
                    UserErrors.show(logger, "Directory Error", "Failed to create output directory: " + outputFolder));
            return false;
        }

        logger.info("Output directory: {}", outputFolder);

        java.util.List<File> angleDirs = findTileFolders(tileFolderFile.toPath(), matchingString);

        if (angleDirs.isEmpty()) {
            // No matching subdirectories -- check if root folder itself has TileConfiguration.txt
            if (new File(tileFolder, "TileConfiguration.txt").exists()) {
                logger.info("No angle subdirectories found. Processing root folder directly.");
                angleDirs.add(tileFolderFile);
            } else {
                logger.error("No TileConfiguration.txt files found in {} or its subdirectories", tileFolder);
                Platform.runLater(() -> UserErrors.show(
                        logger,
                        "No Tiles Found",
                        "No TileConfiguration.txt files found in the selected folder or its subdirectories."));
                return false;
            }
        }

        logger.info("Found {} angle(s) to process: {}", angleDirs.size(), angleDirs);
        final String displaySampleName = sampleName;
        Platform.runLater(() -> Dialogs.showInfoNotification(
                "Stitching Started",
                String.format("Re-stitching %d angle(s) from: %s", angleDirs.size(), displaySampleName)));

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger failureCount = new AtomicInteger();
        // Collected for the end-of-run summary.
        // Synchronized because angle workers may run in parallel.
        java.util.List<String> successfulOutputs = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

        // Capture fields for use inside lambda (must be effectively final)
        final String finalSampleName = sampleName;
        final String finalModality = modality;
        final String finalObjective = objective;
        final String finalAnnotationName = annotationName;
        final ProjectImageEntry<BufferedImage> finalParentEntry = parentEntry;
        final int finalImageIndex = imageIndex;
        final int totalAngles = angleDirs.size();

        // Progress feedback. Without this the user clicks OK and sees nothing until the run ends --
        // a re-stitch of a large acquisition takes minutes, and a notification that fires only at the
        // start and end reads as "nothing is happening". Reuse the same blocking dialog the
        // acquisition stitch uses (singleton, must be constructed on the FX thread), so the two paths
        // look identical to the user.
        // One dialog operation PER angle/channel, not one for the whole run: they stitch
        // concurrently, so a single aggregate entry made the dialog report "1 operation in progress"
        // while several were actually running, which reads as the parallel setting being ignored.
        final java.util.Map<File, String> operationIds = new java.util.LinkedHashMap<>();
        for (File dir : angleDirs) {
            operationIds.put(dir, displaySampleName + " - " + dir.getName());
        }
        final StitchingQueueWindow[] dialogRef = {null};
        final java.util.concurrent.CountDownLatch dialogLatch = new java.util.concurrent.CountDownLatch(1);
        try {
            Platform.runLater(() -> {
                try {
                    for (String id : operationIds.values()) {
                        dialogRef[0] = StitchingQueueWindow.show(id, id);
                    }
                } finally {
                    dialogLatch.countDown();
                }
            });
            if (!dialogLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                logger.warn("Timeout waiting for re-stitch progress dialog creation");
            }
        } catch (Exception e) {
            // Never let the progress UI stop the stitch itself.
            logger.warn("Failed to create re-stitch progress dialog", e);
        }
        final StitchingQueueWindow progressDialog = dialogRef[0];

        // Determine thread pool size: all angles in parallel, or 1 for sequential
        int threadCount = parallel ? angleDirs.size() : 1;
        logger.info("Processing {} angle(s) with {} thread(s)", angleDirs.size(), threadCount);
        // The registration barrier (solve the first angle, reuse that solve for the rest) and the
        // bounded-parallel stitch live in StitchingRegistration -- the single gate every stitch path
        // shares. Routing recovery through it means a re-stitch applies the SAME content-based
        // registration the acquisition did (when the preference is on), instead of silently dropping
        // to nominal positions.
        // Which angle to solve on is the modality's call, not "whichever directory listed first" --
        // on PPM the crossed angles are near extinction and make well-textured tissue look
        // featureless to the matcher.
        java.util.List<String> angleNames =
                angleDirs.stream().map(java.io.File::getName).toList();
        StitchingRegistration.TargetStitcher<File> stitchDir = (angleDir, registrationMode, angleNum, total) -> {
            final String angleName = angleDir.getName();
            final boolean isRootDir = angleDir.equals(tileFolderFile);
            logger.info("=== Processing angle {}/{}: '{}' ===", angleNum, total, angleName);
            final String opId = operationIds.get(angleDir);
            if (progressDialog != null && opId != null) {
                // Name the PHASE, because the phases are genuinely staggered: the reference
                // angle solves registration first (the barrier) and only then do the
                // siblings stitch, reusing that solve. Saying "stitching..." for every row
                // would misreport the reference's slow solve, and the old
                // "(angleNum/total)" collided visually with the "N operations in progress"
                // count. The row already carries the name, so the phase alone is enough.
                String phase;
                if (registrationMode instanceof qupath.ext.basicstitching.registration.RegistrationMode.Solve) {
                    phase = "solving registration...";
                } else if (registrationMode instanceof qupath.ext.basicstitching.registration.RegistrationMode.Apply) {
                    phase = "stitching (reusing solve)...";
                } else {
                    phase = "stitching...";
                }
                progressDialog.updateStatus(opId, phase);
            }

            // The stitcher appends "_<subdirName>" (the angle dir name); the user-pattern
            // rename happens after the stitch (below).
            StitchingConfig config = new StitchingConfig(
                    "Coordinates in TileConfiguration.txt file",
                    angleDir.getAbsolutePath(),
                    outputFolder,
                    compression,
                    pixelSize,
                    1, // downsample
                    ".", // match everything in this single-angle directory
                    0.0, // zSpacingMicrons unknown: read from acquisition_metadata.json, else not written
                    outputFormat);
            config.outputFilename = ImageNameGenerator.sanitizeForFilename(finalSampleName);
            // The mode the barrier chose for this angle: solve on the first, apply on the
            // rest, so the angles stay co-registered.
            StitchingRegistration.attachMode(config, registrationMode, ".");

            // Composite stage/camera transform; must match the acquisition path so
            // re-stitching reproduces the original layout.
            boolean[] stitcherFlags =
                    qupath.ext.qpsc.geometry.StageImageTransform.current().stitcherFlipFlags();
            final String outputStem =
                    ImageNameGenerator.sanitizeForFilename(finalSampleName) + "_" + angleDir.getName();

            String stitchedOutPath;
            try (var flips = qupath.ext.qpsc.stitching.StitcherFlipFlags.hold(stitcherFlags)) {
                stitchedOutPath = qupath.ext.basicstitching.workflow.StitchingWorkflow.run(config);
            }
            if (stitchedOutPath == null) {
                deleteStitchOutputs(new File(outputFolder), outputStem);
                throw new IllegalStateException("Stitching produced no output for " + angleName);
            }

            String extension = stitchedOutPath.endsWith(".ome.zarr") ? ".ome.zarr" : ".ome.tif";
            // An entry an earlier run reserved for this output and never filled (its stitch failed
            // or the run stopped): fill it, under its own name, rather than add a second entry.
            final ProjectImageEntry<BufferedImage> reserved = findUnfilledReservation(
                    project.getImageList(),
                    finalSampleName,
                    finalAnnotationName,
                    isRootDir ? List.of() : angleTokens(angleName, modalityHandler),
                    finalObjective);
            String desiredName = reserved != null
                    ? reserved.getImageName()
                    : ImageNameGenerator.generateImageName(
                            finalSampleName,
                            finalImageIndex,
                            finalModality,
                            finalObjective,
                            finalAnnotationName,
                            isRootDir ? null : angleName,
                            extension);
            final String outPath = renameStitchedOutput(stitchedOutPath, desiredName, extension);
            java.util.Map<String, String> recovered = new java.util.LinkedHashMap<>();
            recovered.put("produced by", "Stitching Recovery (re-stitch of existing tiles)");
            if (finalSampleName != null) recovered.put("sample", finalSampleName);
            if (finalModality != null) recovered.put("modality", finalModality);
            if (finalObjective != null) recovered.put("objective", finalObjective);
            if (finalAnnotationName != null) recovered.put("region", finalAnnotationName);
            if (!isRootDir) recovered.put("angle / channel", angleName);
            qupath.ext.qpsc.stitching.StitchInfoSupport.appendAcquisition(outPath, null, tileFolderFile, recovered);
            logger.info("Stitching completed for '{}': {}", angleName, outPath);
            if (progressDialog != null && opId != null) {
                progressDialog.completeOperation(opId);
            }

            // Import to project with metadata (async).
            final String finalAngle = isRootDir ? null : angleName;
            Platform.runLater(() -> {
                try {
                    File outputFile = new File(outPath);
                    if (reserved != null) {
                        URI placeholder = StitchPlaceholderImage.ensure(
                                        project.getPath().getParent())
                                .toUri();
                        ProjectEntryReservation.fillEntry(reserved, placeholder, outputFile, modalityHandler);
                        project.syncChanges();
                        gui.refreshProject();
                        logger.info(
                                "Filled the reserved entry '{}' for angle '{}' ({}/{})",
                                reserved.getImageName(),
                                finalAngle,
                                angleNum,
                                total);
                        Dialogs.showInfoNotification(
                                "Angle Imported",
                                String.format(Locale.ROOT, "Filled %s (%d/%d)", outputFile.getName(), angleNum, total));
                        return;
                    }
                    QPProjectFunctions.addImageToProjectWithMetadata(
                            project,
                            outputFile,
                            finalParentEntry,
                            0, // xOffset -- unknown in recovery
                            0, // yOffset -- unknown in recovery
                            false, // isFlippedX -- stitched images don't need flipping
                            false, // isFlippedY -- stitched images don't need flipping
                            finalSampleName,
                            finalModality,
                            finalObjective,
                            finalAngle,
                            finalAnnotationName,
                            finalImageIndex,
                            modalityHandler);
                    gui.refreshProject();
                    logger.info("Imported angle '{}' to project ({}/{})", finalAngle, angleNum, total);
                    Dialogs.showInfoNotification(
                            "Angle Imported",
                            String.format("Imported %s (%d/%d)", outputFile.getName(), angleNum, total));
                } catch (IOException e) {
                    logger.error("Failed to import {}: {}", outPath, e.getMessage());
                }
            });
            return outPath;
        };

        // Channel folders get the same alignment an acquisition does: solved once across every
        // channel before any is stitched, on the channel(s) the acquisition chose. Angle folders
        // keep the modality's reference (PPM: 90 degrees).
        java.util.List<String> alignOn = recoveryAlignment(tileFolderFile, angleNames);
        java.util.List<String> stitchedPaths;
        if (alignOn != null) {
            java.util.Map<String, File> dirByName = new java.util.HashMap<>();
            for (File dir : angleDirs) {
                dirByName.put(dir.getName(), dir);
            }
            stitchedPaths = StitchingRegistration.stitchChannels(
                    angleNames,
                    alignOn,
                    tileFolderFile.toPath(),
                    pixelSize,
                    1,
                    threadCount,
                    (name, mode, position, total) -> stitchDir.stitch(dirByName.get(name), mode, position, total));
        } else {
            stitchedPaths = StitchingRegistration.stitchTargets(
                    angleDirs,
                    tileFolderFile.toPath(),
                    threadCount,
                    StitchingRegistration.referenceIndexFor(angleNames, modalityHandler),
                    stitchDir);
        }

        // Count from the barrier's ordered results (null = that angle failed).
        for (String stitched : stitchedPaths) {
            if (stitched != null) {
                successCount.incrementAndGet();
                successfulOutputs.add(stitched);
            } else {
                failureCount.incrementAndGet();
            }
        }

        // Final summary
        final int finalSuccess = successCount.get();
        final int finalFailure = failureCount.get();
        logger.info("=== STITCHING RECOVERY COMPLETE: {} succeeded, {} failed ===", finalSuccess, finalFailure);

        // Release the progress dialog. failOperation when nothing succeeded, so the user is told
        // rather than left with a dialog that simply vanishes; a partial run still counts as
        // complete because its outputs are usable and the summary below reports the failures.
        // Close out any angle whose stitch failed: its operation was never completed above, and a
        // dialog that never empties would hang on screen.
        if (progressDialog != null) {
            for (int i = 0; i < angleDirs.size(); i++) {
                if (i < stitchedPaths.size() && stitchedPaths.get(i) == null) {
                    String opId = operationIds.get(angleDirs.get(i));
                    if (opId != null) {
                        progressDialog.failOperation(opId, "Stitching failed; see the log for details.");
                    }
                }
            }
        }

        Platform.runLater(() -> {
            if (finalSuccess > 0 && finalFailure == 0) {
                Dialogs.showInfoNotification(
                        "Stitching Recovery Complete",
                        String.format("All %d angle(s) stitched and imported successfully.", finalSuccess));
            } else if (finalSuccess > 0) {
                Dialogs.showWarningNotification(
                        "Stitching Recovery Partial",
                        String.format(
                                "%d angle(s) succeeded, %d failed.%n"
                                        + "Failed angles could not be stitched (check the log for details).",
                                finalSuccess, finalFailure));
            } else {
                UserErrors.show(
                        logger,
                        "Stitching Recovery Failed",
                        "No angles were successfully stitched, even after retries and the "
                                + "ZARR fallback. Check the log for stitching errors.");
            }
        });

        // Send push notification for recovery results
        if (finalFailure == 0 && finalSuccess > 0) {
            NotificationService.getInstance()
                    .notify(
                            "Stitching Recovery Complete",
                            "Sample \"" + sampleName + "\" - " + finalSuccess + " angle(s) stitched successfully",
                            NotificationPriority.DEFAULT,
                            NotificationEvent.STITCHING_COMPLETE);
        } else if (finalFailure > 0) {
            NotificationService.getInstance()
                    .notify(
                            "Stitching Recovery " + (finalSuccess > 0 ? "Partial" : "Failed"),
                            "Sample \"" + sampleName + "\"\n" + finalSuccess + " succeeded, " + finalFailure
                                    + " failed",
                            NotificationPriority.HIGH,
                            NotificationEvent.STITCHING_ERROR);
        }
        return finalSuccess > 0 && finalFailure == 0;
    }

    /**
     * The channel(s) a re-stitch should align on, or null when the subdirectories are not channels.
     *
     * <p>Reads what the acquisition left beside the tiles: the previous {@code TileRegistration.txt}
     * (what the last solve actually aligned on) and the newest {@code acquisition_command_*.txt}
     * (the channel list and focus channel). Read before the solve, which deletes the old solution.
     *
     * @param tileFolder the folder holding the subdirectories
     * @param subdirs the subdirectory names about to be stitched
     * @return channel ids to align on, or null to stitch them as angles
     */
    static java.util.List<String> recoveryAlignment(File tileFolder, java.util.List<String> subdirs) {
        String previousReference = null;
        Path solution = tileFolder.toPath().resolve("TileRegistration.txt");
        if (Files.exists(solution)) {
            try {
                for (String line : Files.readAllLines(solution, StandardCharsets.US_ASCII)) {
                    if (line.startsWith("# reference:")) {
                        previousReference =
                                line.substring("# reference:".length()).trim();
                        break;
                    }
                }
            } catch (IOException | RuntimeException e) {
                logger.debug("Could not read previous solution {}: {}", solution, e.toString());
            }
        }

        java.util.List<String> channels = java.util.List.of();
        String afChannel = null;
        String focusChannel = null;
        File[] commands =
                tileFolder.listFiles((dir, name) -> name.startsWith("acquisition_command_") && name.endsWith(".txt"));
        if (commands != null && commands.length > 0) {
            // Timestamped names sort chronologically; the newest describes this acquisition.
            java.util.Arrays.sort(commands, java.util.Comparator.comparing(File::getName));
            try {
                String[] tokens = Files.readString(commands[commands.length - 1].toPath(), StandardCharsets.UTF_8)
                        .trim()
                        .split("\\s+");
                for (int k = 0; k + 1 < tokens.length; k++) {
                    String value = tokens[k + 1].replaceAll("[\"'()]", "");
                    switch (tokens[k]) {
                        case "--channels" ->
                            channels = java.util.Arrays.stream(value.split(","))
                                    .map(String::trim)
                                    .filter(v -> !v.isEmpty())
                                    .toList();
                        case "--af-channel" -> afChannel = value;
                        case "--focus-channel" -> focusChannel = value;
                        default -> {}
                    }
                }
            } catch (IOException | RuntimeException e) {
                logger.debug("Could not read acquisition command in {}: {}", tileFolder, e.toString());
            }
        }

        java.util.List<String> alignOn =
                chooseRecoveryAlignment(subdirs, previousReference, channels, afChannel, focusChannel);
        if (alignOn != null) {
            logger.info(
                    "Re-stitch aligns channels {} on {} (previous solve: {}, focus channel: {})",
                    subdirs,
                    alignOn,
                    previousReference == null ? "none" : previousReference,
                    afChannel != null ? afChannel : focusChannel);
        }
        return alignOn;
    }

    /**
     * Decide a re-stitch's alignment from what the acquisition recorded.
     *
     * <p>The subdirectories count as channels only when there are at least two and every one is
     * in the acquisition's {@code --channels} list; anything else (PPM angles, an old acquisition
     * without a command record) returns null and keeps the angle path. For channels, in order:
     * whatever the previous solve aligned on (one channel, or {@code projection(A+B)}), so a
     * re-stitch reproduces the acquisition; else the dedicated autofocus channel, else the focus
     * channel; else a normalized merge of every channel -- the same fallbacks the acquisition uses.
     *
     * @param subdirs subdirectory names being stitched
     * @param previousReference the {@code reference:} of the previous solution, or null
     * @param commandChannels the acquisition's {@code --channels}, or empty
     * @param afChannel the acquisition's {@code --af-channel}, or null
     * @param focusChannel the acquisition's {@code --focus-channel}, or null
     * @return channel ids to align on, or null when the subdirectories are not channels
     */
    static java.util.List<String> chooseRecoveryAlignment(
            java.util.List<String> subdirs,
            String previousReference,
            java.util.List<String> commandChannels,
            String afChannel,
            String focusChannel) {
        if (subdirs.size() < 2 || !commandChannels.containsAll(subdirs)) {
            return null;
        }
        if (previousReference != null && !previousReference.isBlank()) {
            String ref = previousReference.trim();
            java.util.List<String> previous = ref.startsWith("projection(") && ref.endsWith(")")
                    ? java.util.Arrays.asList(ref.substring("projection(".length(), ref.length() - 1)
                            .split("\\+"))
                    : java.util.List.of(ref);
            java.util.List<String> usable = previous.stream()
                    .map(String::trim)
                    .filter(subdirs::contains)
                    .toList();
            if (!usable.isEmpty()) {
                return usable;
            }
        }
        if (afChannel != null && subdirs.contains(afChannel)) {
            return java.util.List.of(afChannel);
        }
        if (focusChannel != null && subdirs.contains(focusChannel)) {
            return java.util.List.of(focusChannel);
        }
        return java.util.List.copyOf(subdirs);
    }

    /**
     * The sub-folders of {@code root} to stitch: those holding a {@code TileConfiguration.txt}
     * whose name contains {@code match} (every one when {@code match} is empty or "."), sorted
     * by name.
     * Isolation folders ({@code _temp_*}) are left out; point the tool at one to stitch it.
     */
    static java.util.List<File> findTileFolders(Path root, String match) {
        String part = match == null ? "" : match.trim();
        if (".".equals(part)) {
            part = "";
        }
        java.util.List<File> folders = new java.util.ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path path : stream) {
                String name = path.getFileName().toString();
                if (Files.isDirectory(path)
                        && !name.startsWith("_temp_")
                        && name.contains(part)
                        && Files.exists(path.resolve("TileConfiguration.txt"))) {
                    folders.add(path.toFile());
                }
            }
        } catch (IOException e) {
            logger.error("Error scanning {} for tile folders: {}", root, e.getMessage());
        }
        folders.sort(java.util.Comparator.comparing(File::getName));
        return folders;
    }

    /**
     * Deletes an angle's partial stitch output ({@code .ome.tif},
     * {@code .ome.zarr}, or the {@code .writing.ome.tif} temp) before a retry,
     * so the retry's rename-over does not fail on a stale file.
     */
    private static void deleteStitchOutputs(File dir, String stem) {
        for (String ext : new String[] {".ome.tif", ".ome.zarr", ".writing.ome.tif"}) {
            File f = new File(dir, stem + ext);
            if (!f.exists()) {
                continue;
            }
            logger.info("Removing partial stitch output before retry: {}", f.getName());
            try {
                if (f.isDirectory()) {
                    try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(f.toPath())) {
                        walk.sorted(java.util.Comparator.reverseOrder())
                                .map(java.nio.file.Path::toFile)
                                .forEach(File::delete);
                    }
                } else {
                    java.nio.file.Files.deleteIfExists(f.toPath());
                }
            } catch (Exception e) {
                logger.warn("Could not delete {}: {}", f.getName(), e.getMessage());
            }
        }
    }

    /**
     * Reads acquisition metadata from the scan type directory (parent of the
     * selected tile folder).
     *
     * @param tileFolderFile The tile folder selected by the user
     * @return Properties with acquisition info, or null if file not found/unreadable
     */
    private static Properties readAcquisitionInfo(File tileFolderFile) {
        // Scan type dir is the parent of the tile folder
        // e.g., tileFolderFile = .../ppm_20x_2/71940_42472
        //        parent        = .../ppm_20x_2/
        File scanTypeDir = tileFolderFile.getParentFile();
        if (scanTypeDir == null) return null;

        File infoFile = new File(scanTypeDir, "acquisition_info.txt");
        if (!infoFile.exists()) return null;

        Properties props = new Properties();
        try (BufferedReader r = Files.newBufferedReader(infoFile.toPath(), StandardCharsets.UTF_8)) {
            props.load(r);
        } catch (IOException e) {
            logger.warn("Could not read acquisition info: {}", e.getMessage());
            return null;
        }
        logger.info("Read acquisition info from: {}", infoFile);
        return props;
    }

    /**
     * Finds a project image entry by its image name.
     *
     * @param project The QuPath project to search
     * @param parentImageName The image name to match
     * @return The matching entry, or null if not found
     */
    private static ProjectImageEntry<BufferedImage> findParentEntry(
            Project<BufferedImage> project, String parentImageName) {
        if (parentImageName == null || parentImageName.isEmpty()) return null;
        for (ProjectImageEntry<BufferedImage> entry : project.getImageList()) {
            if (parentImageName.equals(entry.getImageName())) {
                return entry;
            }
        }
        logger.warn("Parent image '{}' not found in project", parentImageName);
        return null;
    }

    /**
     * Resolve the SlideImages output folder for recovery. Prefers the
     * project's parent directory (matches the regular acquisition path's
     * sample-level SlideImages folder), falling back to the tile folder's
     * parent if the project path is unavailable.
     */
    private static String resolveSlideImagesFolder(Project<BufferedImage> project, File tileFolderFile) {
        try {
            File projectDir = project.getPath().getParent().toFile();
            return new File(projectDir, "SlideImages").getAbsolutePath();
        } catch (Exception e) {
            File parentDir = tileFolderFile.getParentFile();
            String fallback = new File(parentDir, "SlideImages").getAbsolutePath();
            logger.warn("Could not resolve project directory for SlideImages output; falling back to {}", fallback);
            return fallback;
        }
    }

    /**
     * Rename a stitcher output (TIFF file or ZARR directory) to the configured
     * naming pattern, returning the new absolute path. Falls back to the
     * original path when rename fails or the target equals the source.
     *
     * <p>If the desired name already exists, appends {@code _2}, {@code _3}, ...
     * before the extension until a unique name is found, matching the
     * {@code UtilityFunctions.getUniqueFilePath} convention.
     *
     * @param stitchedPath absolute path the stitcher returned
     * @param desiredName  bare filename produced by {@link ImageNameGenerator}
     *                     (includes extension)
     * @param extension    expected extension, either {@code .ome.tif} or
     *                     {@code .ome.zarr}
     */
    /**
     * The short objective token ("20x") that the acquisition stitch names files with, recovered from
     * the imaging-mode directory holding the selected tile folder
     * ({@code .../<sample>/ppm_20x_9/<region>/<angle>}).
     *
     * <p>Only a magnification-shaped token is accepted ({@code 20x}, {@code 1.25x}). The region
     * folders in this layout are numeric and underscore-separated ({@code 53426_46338}), so without
     * that guard a coordinate could be mistaken for an objective. Returns null when the layout
     * supplies nothing usable, leaving the caller's value untouched.
     *
     * @param tileFolderFile the folder the user selected (the one holding the angle/channel dirs)
     * @return the short objective token, or null
     */
    private static String shortObjectiveFromLayout(File tileFolderFile) {
        if (tileFolderFile == null) {
            return null;
        }
        // Parent first: that is the imaging-mode directory in the standard layout.
        for (File dir : new File[] {tileFolderFile.getParentFile(), tileFolderFile}) {
            if (dir == null || dir.getName().isEmpty()) {
                continue;
            }
            String[] parts = ImageNameGenerator.parseImagingMode(dir.getName());
            if (parts != null && parts.length > 1 && parts[1] != null && parts[1].matches("(?i)\\d+(\\.\\d+)?x")) {
                return parts[1];
            }
        }
        return null;
    }

    /**
     * The angle tokens a reserved entry may carry for an angle folder: the folder name itself
     * and, for a numeric angle, the modality's suffix for it (what the acquisition path records).
     */
    static List<String> angleTokens(String angleFolder, ModalityHandler handler) {
        List<String> tokens = new java.util.ArrayList<>();
        if (angleFolder == null || angleFolder.isBlank()) {
            return tokens;
        }
        tokens.add(angleFolder);
        if (handler != null) {
            try {
                String suffix = handler.getAngleSuffix(Double.parseDouble(angleFolder));
                if (suffix != null && !suffix.isBlank() && !tokens.contains(suffix)) {
                    tokens.add(suffix);
                }
            } catch (NumberFormatException e) {
                // A named folder (a channel, a derived output) is recorded under its own name.
            }
        }
        return tokens;
    }

    /**
     * The one pending or failed placeholder that belongs to this output: same sample and region,
     * an angle among {@code angleTokens} (none when the list is empty), and the same objective
     * when both record one. Null when there is none, or more than one (then nothing is guessed
     * and the output is imported as a new entry).
     */
    static <T> ProjectImageEntry<T> findUnfilledReservation(
            List<ProjectImageEntry<T>> entries,
            String sample,
            String annotation,
            List<String> angleTokens,
            String objective) {
        ProjectImageEntry<T> match = null;
        for (ProjectImageEntry<T> e : entries) {
            if (!ProjectEntryReservation.isUnfilled(e)) {
                continue;
            }
            var md = e.getMetadata();
            if (!java.util.Objects.equals(blankToNull(md.get(ImageMetadataManager.SAMPLE_NAME)), blankToNull(sample))
                    || !java.util.Objects.equals(
                            blankToNull(md.get(ImageMetadataManager.ANNOTATION_NAME)), blankToNull(annotation))) {
                continue;
            }
            String angle = blankToNull(md.get(ImageMetadataManager.ANGLE));
            boolean angleMatches = angleTokens.isEmpty() ? angle == null : angleTokens.contains(angle);
            if (!angleMatches) {
                continue;
            }
            String entryObjective = blankToNull(md.get(ImageMetadataManager.OBJECTIVE));
            if (entryObjective != null && blankToNull(objective) != null && !entryObjective.equals(objective)) {
                continue;
            }
            if (match != null) {
                logger.warn(
                        "More than one unfilled placeholder matches sample '{}', region '{}', angle {}; "
                                + "importing as a new entry",
                        sample,
                        annotation,
                        angleTokens);
                return null;
            }
            match = e;
        }
        return match;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String renameStitchedOutput(String stitchedPath, String desiredName, String extension) {
        File initial = new File(stitchedPath);
        File desired = new File(initial.getParent(), desiredName);
        if (initial.getAbsolutePath().equals(desired.getAbsolutePath())) {
            return stitchedPath;
        }
        File target = MinorFunctions.uniqueWithExtension(desired, extension);
        if (initial.renameTo(target)) {
            logger.info("Renamed stitched output to configured pattern: {} -> {}", initial.getName(), target.getName());
            qupath.ext.qpsc.stitching.StitchInfoSupport.moveWith(initial, target);
            return target.getAbsolutePath();
        }
        logger.warn(
                "Could not rename stitched output {} -> {}; keeping stitcher default name",
                initial.getName(),
                target.getName());
        return stitchedPath;
    }
}
