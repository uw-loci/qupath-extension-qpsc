package qupath.ext.qpsc.controller.workflow;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.basicstitching.assembly.ChannelMerger;
import qupath.ext.basicstitching.assembly.PyramidImageWriter;
import qupath.ext.basicstitching.config.StitchingConfig;
import qupath.ext.qpsc.geometry.StageImageTransform;
import qupath.ext.qpsc.geometry.TransformationFunctions;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.Channel;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.model.StitchingMetadata;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.ImageNameGenerator;
import qupath.ext.qpsc.project.ProjectEntryReservation;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.stitching.ChannelRegistrationSupport;
import qupath.ext.qpsc.stitching.StitchOutputPlanner;
import qupath.ext.qpsc.stitching.StitchingConfiguration;
import qupath.ext.qpsc.stitching.TargetEta;
import qupath.ext.qpsc.ui.UIFunctions;
import qupath.ext.qpsc.ui.acquisition.DualProgressDialog;
import qupath.ext.qpsc.ui.acquisition.StitchingQueueWindow;
import qupath.ext.qpsc.utilities.AffineTransformManager;
import qupath.ext.qpsc.utilities.ImageMetadataManager;
import qupath.ext.qpsc.utilities.MinorFunctions;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.roi.interfaces.ROI;

/**
 * Helper class for image stitching operations.
 *
 * <p>This class manages:
 * <ul>
 *   <li>Stitching acquired tiles into pyramidal OME-TIFF images</li>
 *   <li>Handling multi-angle acquisitions (e.g., polarized light)</li>
 *   <li>Updating the QuPath project with stitched images and metadata</li>
 *   <li>Error handling and user notification</li>
 * </ul>
 *
 * <p>Stitching is performed asynchronously to avoid blocking the UI or
 * subsequent acquisitions.
 *
 * @author Mike Nelson
 * @since 1.0
 */
public class StitchingHelper {
    private static final Logger logger = LoggerFactory.getLogger(StitchingHelper.class);

    /**
     * How a stitch run imports its results into the project.
     *
     * <p>No import ever opens an image, saves the viewer's image data or re-sets the project:
     * stitching runs in the background and the viewer may belong to the next workflow by then.
     * What varies is whether the project browser is refreshed and a toast shown per image
     * (suppressed in the pipelined multi-slide ACQUIRE pass, whose driver reports once the batch
     * settles) and where the entries added are recorded so the run can report them.
     *
     * @param pipelinedBatchAcquire true in the pipelined multi-slide ACQUIRE pass; the import
     *     then also runs synchronously with respect to the stitch future
     * @param importedEntries thread-safe list every import appends its new entry to, or null
     */
    public record ImportContext(
            boolean pipelinedBatchAcquire, List<ProjectImageEntry<BufferedImage>> importedEntries, String operationId) {

        public ImportContext(boolean pipelinedBatchAcquire, List<ProjectImageEntry<BufferedImage>> importedEntries) {
            this(pipelinedBatchAcquire, importedEntries, null);
        }

        /** Not pipelined, entries not recorded. */
        public static ImportContext none() {
            return new ImportContext(false, null, null);
        }

        /** The same context for one stitching-queue job, so its outputs show on that job's row. */
        public ImportContext forOperation(String operationId) {
            return new ImportContext(pipelinedBatchAcquire, importedEntries, operationId);
        }

        /** Copy the context into the {@code stitchParams} map read by {@code TileProcessingUtilities}. */
        public void applyTo(Map<String, Object> stitchParams) {
            stitchParams.put("pipelinedBatchAcquire", pipelinedBatchAcquire);
            if (importedEntries != null) {
                stitchParams.put(TileProcessingUtilities.IMPORTED_ENTRIES_KEY, importedEntries);
            }
        }

        /** Record an entry added by an import that bypasses {@code stitchParams}. */
        public void record(ProjectImageEntry<BufferedImage> entry) {
            if (entry == null) {
                return;
            }
            if (importedEntries != null) {
                importedEntries.add(entry);
            }
            StitchingQueueWindow.recordOutput(operationId, entry);
        }
    }

    /**
     * Per-acquisition output options that control how stitched channels are
     * grouped into files. Independent of the global OME-TIFF/OME-ZARR file-format
     * preference.
     *
     * @param organization how to group the stitched output:
     *     {@code OME_SINGLE} merges all (non-split) channels into one
     *     multi-dimensional file; {@code OME_PER_CHANNEL} writes every channel as
     *     its own file; {@code OME_PER_T} splits the combined mosaic into one file
     *     per timepoint.
     * @param splitChannelIds channel ids the user chose to write as their own
     *     separate file even under {@code OME_SINGLE}; the remaining channels are
     *     merged. Ignored when {@code organization == OME_PER_CHANNEL} (all split).
     * @param alignmentChannelIds channel ids tile registration should measure seams on:
     *     one for that channel alone, several for a normalized merge. Empty means the
     *     default, see {@link #alignmentFor}.
     * @param focusChannelId the channel autofocus used, the default alignment channel;
     *     null when there is none
     */
    public record StitchingOptions(
            qupath.ext.qpsc.service.OutputFormat organization,
            Set<String> splitChannelIds,
            List<String> alignmentChannelIds,
            String focusChannelId) {
        public StitchingOptions {
            if (organization == null) {
                organization = qupath.ext.qpsc.service.OutputFormat.OME_SINGLE;
            }
            splitChannelIds = splitChannelIds == null ? Set.of() : Set.copyOf(splitChannelIds);
            alignmentChannelIds = alignmentChannelIds == null ? List.of() : List.copyOf(alignmentChannelIds);
        }

        /** The behavior-preserving default: one combined multichannel file, no per-channel split. */
        public static StitchingOptions defaults() {
            return new StitchingOptions(qupath.ext.qpsc.service.OutputFormat.OME_SINGLE, Set.of(), List.of(), null);
        }

        /**
         * The channels to align on, among those actually acquired.
         *
         * <p>In order of preference: the channels the operator ticked "Align" (those that were
         * acquired); otherwise the focus channel, if it was acquired; otherwise every acquired
         * channel, merged. The last is the fallback for a run with no focus channel at all --
         * never an empty answer, so registration always has something to measure.
         *
         * @param acquired channel ids with tiles on disk, in stitch order
         * @return one id for a single channel, several for a normalized merge; empty only when
         *     {@code acquired} is
         */
        public List<String> alignmentFor(List<String> acquired) {
            List<String> ticked =
                    alignmentChannelIds.stream().filter(acquired::contains).toList();
            if (!ticked.isEmpty()) {
                return ticked;
            }
            if (focusChannelId != null && acquired.contains(focusChannelId)) {
                return List.of(focusChannelId);
            }
            return List.copyOf(acquired);
        }

        /** True when channel {@code id} should be written as its own file. */
        public boolean isSplit(String id) {
            return organization == qupath.ext.qpsc.service.OutputFormat.OME_PER_CHANNEL || splitChannelIds.contains(id);
        }
    }

    /**
     * Performs stitching for a single annotation across all rotation angles.
     *
     * <p>For multi-angle acquisitions (e.g., polarized light), this method
     * performs a single batch stitching operation that processes all angles
     * at once. The BasicStitching extension will create separate output files
     * for each angle, which are then renamed and imported into the project.</p>
     *
     * <p>For single acquisitions without rotation angles, standard stitching
     * is performed using the annotation name as the matching pattern.</p>
     *
     * @param annotation The annotation that was acquired
     * @param sample Sample setup information
     * @param modeWithIndex Imaging mode with index suffix
     * @param angleExposures Rotation angles with exposure settings (empty for single acquisition)
     * @param pixelSize Pixel size in micrometers
     * @param gui QuPath GUI instance
     * @param project QuPath project to update
     * @param executor Executor service for async execution
     * @param handler Modality handler for file naming
     * @param sampleName The actual sample folder name (from ProjectInfo, may differ from sample.sampleName())
     * @param projectsFolder The actual projects folder path (from ProjectInfo, may differ from sample.projectsFolder())
     * @return CompletableFuture that completes when all stitching is done
     */
    public static CompletableFuture<Void> performAnnotationStitching(
            PathObject annotation,
            SampleSetupResult sample,
            String modeWithIndex,
            List<AngleExposure> angleExposures,
            double pixelSize,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ExecutorService executor,
            ModalityHandler handler,
            String sampleName,
            String projectsFolder) {

        // Get transform from current controller
        AffineTransform fullResToStage = MicroscopeController.getInstance().getCurrentTransform();

        return performAnnotationStitching(
                annotation,
                sample,
                modeWithIndex,
                angleExposures,
                pixelSize,
                gui,
                project,
                executor,
                handler,
                fullResToStage,
                sampleName,
                projectsFolder,
                null,
                null,
                StitchingOptions.defaults(),
                ImportContext.none());
    }

    /**
     * Performs stitching for a single annotation across all rotation angles.
     * Enhanced version that accepts transform for metadata calculation.
     *
     * @param annotation The annotation that was acquired
     * @param sample Sample setup information
     * @param modeWithIndex Imaging mode with index suffix
     * @param angleExposures Rotation angles with exposure settings (empty for single acquisition)
     * @param pixelSize Pixel size in micrometers
     * @param gui QuPath GUI instance
     * @param project QuPath project to update
     * @param executor Executor service for async execution
     * @param handler Modality handler for file naming
     * @param fullResToStage Transform from full-res pixels to stage coordinates
     * @param sampleName The actual sample folder name (from ProjectInfo, may differ from sample.sampleName())
     * @param projectsFolder The actual projects folder path (from ProjectInfo, may differ from sample.projectsFolder())
     * @param dualProgressDialog Optional progress dialog for showing stitching status alongside acquisition progress (can be null)
     * @param parentEntry Pre-captured parent image entry for metadata inheritance (can be null to fall back to gui lookup)
     * @param importContext how the stitched images are imported: whether this is the pipelined
     *     multi-slide ACQUIRE pass (no project-browser refresh or toast per image, and the import
     *     runs synchronously w.r.t. the returned future) and where to record the entries added.
     *     No import path ever opens an image in the viewer.
     * @return CompletableFuture that completes when all stitching is done
     */
    public static CompletableFuture<Void> performAnnotationStitching(
            PathObject annotation,
            SampleSetupResult sample,
            String modeWithIndex,
            List<AngleExposure> angleExposures,
            double pixelSize,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ExecutorService executor,
            ModalityHandler handler,
            AffineTransform fullResToStage,
            String sampleName,
            String projectsFolder,
            DualProgressDialog dualProgressDialog,
            ProjectImageEntry<BufferedImage> parentEntry,
            StitchingOptions options,
            ImportContext importContext) {

        // Use sample.sampleName() for file naming (source image name), not sampleName (project folder name)
        String displayName = sample.sampleName();
        StitchingMetadata metadata = calculateMetadata(
                annotation,
                displayName,
                gui,
                project,
                fullResToStage,
                parentEntry,
                sample.modality(),
                sample.objective());
        return performStitchingInternal(
                annotation.getName(),
                sample,
                metadata,
                modeWithIndex,
                angleExposures,
                pixelSize,
                gui,
                project,
                executor,
                handler,
                sampleName,
                projectsFolder,
                dualProgressDialog,
                options,
                importContext);
    }

    /**
     * Performs stitching for a region identified by name (for BoundedAcquisitionWorkflow).
     * This is used when there's no actual PathObject annotation, just a region name like "bounds".
     *
     * @param regionName The name of the region (e.g., "bounds" for BoundedAcquisitionWorkflow)
     * @param sample Sample setup information
     * @param modeWithIndex Imaging mode with index suffix
     * @param angleExposures Rotation angles with exposure settings (empty for single acquisition)
     * @param pixelSize Pixel size in micrometers
     * @param gui QuPath GUI instance
     * @param project QuPath project to update
     * @param executor Executor service for async execution
     * @param handler Modality handler for file naming
     * @param sampleName The actual sample folder name (from ProjectInfo, may differ from sample.sampleName())
     * @param projectsFolder The actual projects folder path (from ProjectInfo, may differ from sample.projectsFolder())
     * @return CompletableFuture that completes when all stitching is done
     */
    public static CompletableFuture<Void> performRegionStitching(
            String regionName,
            SampleSetupResult sample,
            String modeWithIndex,
            List<AngleExposure> angleExposures,
            double pixelSize,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ExecutorService executor,
            ModalityHandler handler,
            String sampleName,
            String projectsFolder) {
        return performRegionStitching(
                regionName,
                sample,
                modeWithIndex,
                angleExposures,
                pixelSize,
                gui,
                project,
                executor,
                handler,
                sampleName,
                projectsFolder,
                null,
                null,
                null,
                null,
                StitchingOptions.defaults());
    }

    /**
     * Region-stitching overload that accepts the known stage bounds of the
     * acquisition region. When all four bounds are non-null, the resulting
     * stitched image(s) get an automatic pixel->stage alignment registered
     * via {@link AffineTransformManager#saveSlideAlignment} so that Live
     * Viewer Move-to-centroid / click-to-center works without a separate
     * alignment step. Pass nulls for all four bounds to skip
     * auto-registration.
     */
    public static CompletableFuture<Void> performRegionStitching(
            String regionName,
            SampleSetupResult sample,
            String modeWithIndex,
            List<AngleExposure> angleExposures,
            double pixelSize,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ExecutorService executor,
            ModalityHandler handler,
            String sampleName,
            String projectsFolder,
            Double stageBoundsX1Um,
            Double stageBoundsY1Um,
            Double stageBoundsX2Um,
            Double stageBoundsY2Um,
            StitchingOptions options) {

        // Use user-entered sample name for display/naming, not the project folder name.
        String displayName = (sample != null
                        && sample.sampleName() != null
                        && !sample.sampleName().isEmpty())
                ? sample.sampleName()
                : sampleName;
        StitchingMetadata metadata = calculateMetadataForRegion(
                regionName,
                displayName,
                stageBoundsX1Um,
                stageBoundsY1Um,
                stageBoundsX2Um,
                stageBoundsY2Um,
                sample,
                modeWithIndex);
        return performStitchingInternal(
                regionName,
                sample,
                metadata,
                modeWithIndex,
                angleExposures,
                pixelSize,
                gui,
                project,
                executor,
                handler,
                sampleName,
                projectsFolder,
                null,
                options,
                ImportContext.none());
    }

    /**
     * Plans this job's outputs and reserves a project entry for each, synchronously on the FX
     * thread. Returns null when nothing is reserved (no project path, or a
     * failure, all logged), in which case every import adds its entry when the file lands.
     */
    private static ProjectEntryReservation reserveOutputs(
            String targetName,
            StitchingMetadata metadata,
            String sampleName,
            String projectsFolder,
            String modeWithIndex,
            List<AngleExposure> angleExposures,
            List<String> channelIds,
            StitchingOptions options,
            ModalityHandler handler,
            Project<BufferedImage> project) {
        try {
            StitchingConfig.OutputFormat format = qupath.ext.qpsc.preferences.StitchingFormatPreference.get();
            String extension = format == StitchingConfig.OutputFormat.OME_TIFF ? ".ome.tif" : ".ome.zarr";
            Path tileBaseDir = Paths.get(projectsFolder, sampleName, modeWithIndex, targetName);
            Path slideImages = Paths.get(projectsFolder, sampleName, "SlideImages");

            List<String> angleSubdirs = new ArrayList<>();
            if (angleExposures != null) {
                for (AngleExposure ae : angleExposures) {
                    angleSubdirs.add(String.valueOf(ae.ticks()));
                }
            }
            List<String> derivedDirs = new ArrayList<>();
            if (handler != null
                    && !handler.getPostProcessingDirectorySuffixes().isEmpty()
                    && Files.isDirectory(tileBaseDir)) {
                try (var dirs = Files.list(tileBaseDir)) {
                    for (Path d : dirs.filter(Files::isDirectory).toList()) {
                        String name = d.getFileName().toString();
                        for (String suffix : handler.getPostProcessingDirectorySuffixes()) {
                            if (name.endsWith(suffix)) {
                                derivedDirs.add(name);
                                break;
                            }
                        }
                    }
                }
            }
            java.util.Set<String> taken = new java.util.HashSet<>();
            if (Files.isDirectory(slideImages)) {
                try (var files = Files.list(slideImages)) {
                    files.forEach(f -> taken.add(f.getFileName().toString()));
                }
            }
            for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
                taken.add(e.getImageName());
            }
            String mergedModality = null;
            if (channelIds != null && !channelIds.isEmpty()) {
                String shortPrefix = ModalityRegistry.getShortPrefix(handler);
                String parsedModality = ImageNameGenerator.parseImagingMode(modeWithIndex)[0];
                mergedModality = parsedModality;
                if (shortPrefix != null
                        && !shortPrefix.isBlank()
                        && parsedModality != null
                        && parsedModality.toLowerCase(Locale.ROOT).startsWith(shortPrefix.toLowerCase(Locale.ROOT))) {
                    mergedModality = shortPrefix;
                }
            }
            final ModalityHandler h = handler;
            java.util.function.Function<String, String> angleSuffix = tick -> {
                if (h == null) {
                    return null;
                }
                try {
                    return h.getAngleSuffix(Double.parseDouble(tick));
                } catch (NumberFormatException e) {
                    return null;
                }
            };
            StitchOutputPlanner.Inputs inputs = new StitchOutputPlanner.Inputs(
                    TileProcessingUtilities.resolveDisplayName(metadata, sampleName),
                    modeWithIndex,
                    targetName,
                    extension,
                    angleSubdirs,
                    angleSuffix,
                    derivedDirs,
                    channelIds == null ? List.of() : channelIds,
                    options != null ? options.splitChannelIds() : java.util.Set.of(),
                    mergedModality,
                    taken);
            List<StitchOutputPlanner.ReservedOutput> plan = StitchOutputPlanner.plan(inputs);
            if (plan.isEmpty()) {
                logger.info("No project entries reserved for {} (format {})", targetName, format);
                return null;
            }
            final String acquiredOn = resolveSourceMicroscope();
            final ProjectEntryReservation[] out = {null};
            TileProcessingUtilities.runImportOnFxThread(
                    true, () -> out[0] = ProjectEntryReservation.reserve(project, plan, metadata, acquiredOn));
            if (out[0] != null) {
                Platform.runLater(() -> {
                    QuPathGUI g = QuPathGUI.getInstance();
                    if (g != null) {
                        g.refreshProject();
                    }
                });
            }
            return out[0];
        } catch (Exception e) {
            logger.warn("Could not reserve project entries for {}: {}", targetName, e.getMessage(), e);
            return null;
        }
    }

    /**
     * Shared implementation backing both {@link #performAnnotationStitching} and
     * {@link #performRegionStitching}. Dispatches between three branches based on
     * the modality's axis shape:
     *
     * <ol>
     *   <li>channel-based (widefield IF, BF+IF) -> {@link #stitchChannelDirectories}</li>
     *   <li>multi-angle (PPM and similar) -> per-angle directory isolation loop,
     *       parallel for OME-ZARR (independent chunks) and sequential for OME-TIFF
     *       (BioFormats TiffWriter concurrency bug)</li>
     *   <li>single-pass (brightfield, fluorescence without channel library, single-angle
     *       PPM degenerate case) -> direct call to {@link TileProcessingUtilities#stitchImagesAndUpdateProject},
     *       with the single-grid registration mode from
     *       {@link StitchingRegistration#modeForReuse(java.nio.file.Path)} attached to
     *       {@code stitchParams}. Attaching it is not optional: a missing mode is
     *       indistinguishable from registration being switched off, so omitting it stitches at
     *       nominal positions and logs nothing.</li>
     * </ol>
     *
     * <p>Callers pre-compute {@link StitchingMetadata} and pass it in along with an
     * opaque {@code targetName} (annotation name for the annotation path, region name
     * for the bounded-region path). The rest of the pipeline is identical across
     * both callers.
     */
    /**
     * Stitch each subdirectory target (a PPM angle or an IF channel) in parallel,
     * bounded by the user's "Stitching concurrency" preference (default 4).
     *
     * <p>Each target is fully independent -- its own per-target tile subdirectory,
     * its own {@code DirectTiffOutputWriter} invocation, its own output file -- so
     * they can stitch concurrently. OME-TIFF needs no sequential guard because
     * the per-call {@code DirectTiffOutputWriter} has no shared state (QuPath's shared
     * {@code OMEPyramidWriter} was not safe under concurrency). Both OME-ZARR and OME-TIFF
     * dispatch targets concurrently through the same {@code processAngleWithIsolation}
     * call on one bounded pool.
     *
     * <p>Within a single annotation's batch all targets share identical flip
     * metadata, so the {@code volatile} static flip flags set inside
     * {@code stitchImagesAndUpdateProject} carry the same value across the
     * concurrent calls -- the same condition under which the pre-existing ZARR
     * parallel path already ran safely. Cross-annotation concurrency (which could
     * mix flip values) is intentionally NOT introduced here: the caller's
     * {@code STITCH_EXECUTOR} keeps one annotation batch running at a time.
     *
     * <p>The modality's derived outputs ({@code derivedDirs}) join the same pool after the
     * registration solve, queued behind the targets, and are imported as each finishes. The call
     * returns when the targets are done, so a channel merge starts while derived outputs may still
     * be stitching; collect them from {@link StitchingRegistration.Batch#extras()} before the job
     * ends.
     *
     * @param alignOn for channel targets, the channel(s) registration measures on (see
     *     {@link StitchingOptions#alignmentFor}); null for angle targets, whose reference comes
     *     from the modality handler
     * @param derivedDirs derived folders from {@link #findDerivedDirectories}
     * @param derivedConcurrent the "Stitch derived outputs concurrently" preference; false holds
     *     the derived outputs until {@link #awaitDerived} or {@link #awaitDerivedAfterFailure}
     * @param mergeAfter whether a channel merge follows the targets (for the memory estimate)
     * @param status the job's status line, told when each target starts and ends
     * @return the targets' results, the SAME size and order as {@code targetSubdirs} (element i
     *         is target i's output path, or {@code null} if it failed; callers that pair targets
     *         with outputs, e.g. channel split/merge, rely on that), and the derived outputs'
     *         future, in {@code derivedDirs} order
     */
    private static StitchingRegistration.Batch stitchTargetsBounded(
            List<String> targetSubdirs,
            String targetKind,
            Path tileBaseDir,
            String projectsFolder,
            String sampleName,
            String modeWithIndex,
            String annotationName,
            String compression,
            double pixelSize,
            int downsampleFactor,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ModalityHandler handler,
            Map<String, Object> stitchParams,
            List<String> alignOn,
            List<String> derivedDirs,
            boolean derivedConcurrent,
            boolean mergeAfter,
            StitchJobStatus status) {

        // The registration barrier (solve once, reuse that solve for every target) and the
        // bounded-parallel stitch are centralized in StitchingRegistration, so every stitch path --
        // acquisition, recovery -- goes through the same gate and no path can
        // silently skip registration.
        StitchingRegistration.TargetStitcher<String> stitcher = (sub, mode, position, count) -> {
            status.solveDone();
            status.started(sub);
            String out = stitchOne(
                    sub,
                    targetKind,
                    position,
                    count,
                    withProgress(withRegistrationMode(stitchParams, mode), status),
                    tileBaseDir,
                    projectsFolder,
                    sampleName,
                    modeWithIndex,
                    annotationName,
                    compression,
                    pixelSize,
                    downsampleFactor,
                    gui,
                    project,
                    handler);
            status.finished(sub, out != null);
            return out;
        };
        Map<String, Object> derivedParams = derivedStitchParams(stitchParams);
        // Held derived outputs are released by awaitDerived / awaitDerivedAfterFailure, after the
        // merge or the last angle.
        CompletableFuture<Void> derivedStart =
                derivedConcurrent || derivedDirs.isEmpty() ? null : new CompletableFuture<>();
        StitchingRegistration.Extras derived = new StitchingRegistration.Extras(
                derivedDirs,
                (dir, mode, position, count) -> {
                    status.solveDone();
                    status.started(dir);
                    String out = stitchDerivedOne(
                            dir,
                            position,
                            count,
                            withProgress(withRegistrationMode(derivedParams, mode), status),
                            tileBaseDir,
                            projectsFolder,
                            sampleName,
                            modeWithIndex,
                            annotationName,
                            compression,
                            pixelSize,
                            downsampleFactor,
                            gui,
                            project,
                            handler);
                    status.finished(dir, out != null);
                    return out;
                },
                derivedStart);
        int maxConcurrency = QPPreferenceDialog.getStitchingConcurrency();
        if (!derivedDirs.isEmpty()) {
            logger.info(
                    "Stitching {} {} target(s) and {} derived output(s) {} on one pool of at most {}{}",
                    targetSubdirs.size(),
                    targetKind,
                    derivedDirs.size(),
                    derivedDirs,
                    maxConcurrency,
                    derivedConcurrent
                            ? ""
                            : "; derived outputs wait for the " + (mergeAfter ? "channel merge" : "last " + targetKind)
                                    + " (Stitch derived outputs concurrently is off)");
        }
        StitchMemoryCheck.check(
                StitchMemoryCheck.Plan.read(
                        tileBaseDir,
                        targetSubdirs,
                        derivedDirs,
                        maxConcurrency,
                        mergeAfter,
                        derivedConcurrent,
                        StitchingRegistration.enabled()),
                annotationName,
                status);
        // Time left: every target predicted from its folder before it starts, the targets'
        // own measured estimates once they run (see StitchJobStatus#remainingSeconds).
        List<String> allTargets = new ArrayList<>(targetSubdirs);
        allTargets.addAll(derivedDirs);
        status.configureEta(maxConcurrency, StitchTimePrediction.perTarget(tileBaseDir, allTargets, compression));
        ChannelRegistrationSupport.SOLVE_PROGRESS.set(status::progress);
        try {
            return stitchSiblings(
                    targetSubdirs,
                    tileBaseDir,
                    pixelSize,
                    downsampleFactor,
                    handler,
                    alignOn,
                    maxConcurrency,
                    stitcher,
                    derived);
        } finally {
            ChannelRegistrationSupport.SOLVE_PROGRESS.remove();
        }
    }

    private static StitchingRegistration.Batch stitchSiblings(
            List<String> targetSubdirs,
            Path tileBaseDir,
            double pixelSize,
            int downsampleFactor,
            ModalityHandler handler,
            List<String> alignOn,
            int maxConcurrency,
            StitchingRegistration.TargetStitcher<String> stitcher,
            StitchingRegistration.Extras derived) {
        if (alignOn != null) {
            // Channels: the operator's alignment choice, solved with every channel in view.
            return StitchingRegistration.stitchChannels(
                    targetSubdirs,
                    alignOn,
                    tileBaseDir,
                    pixelSize,
                    downsampleFactor,
                    maxConcurrency,
                    stitcher,
                    derived);
        }
        if (targetSubdirs.isEmpty()) {
            return StitchingRegistration.stitchTargets(
                    targetSubdirs, tileBaseDir, maxConcurrency, 0, stitcher, derived);
        }
        // Angles: solve on the modality's reference angle before any angle is stitched, then stitch
        // every angle (the reference included) in parallel. Solving inside the reference's own
        // stitch made the other angles wait for its whole pyramid write, not just the solve: on a
        // 2381-tile PPM region that was a 12 min solve followed by 4 h with one writer busy.
        String reference = targetSubdirs.get(StitchingRegistration.referenceIndexFor(targetSubdirs, handler));
        return StitchingRegistration.stitchChannels(
                targetSubdirs,
                List.of(reference),
                tileBaseDir,
                pixelSize,
                downsampleFactor,
                maxConcurrency,
                stitcher,
                derived);
    }

    /**
     * Releases the derived outputs if they were held, waits for them on the job's pool and
     * returns the paths of those that succeeded, in folder order. Never throws.
     */
    private static List<String> awaitDerived(
            StitchingRegistration.Batch batch, StitchJobStatus status, String annotationName) {
        if (batch == null) {
            return List.of();
        }
        batch.releaseExtras();
        if (status != null) {
            status.releaseDerived();
        }
        if (status != null && status.derivedPending()) {
            status.phase("Finishing derived outputs for " + annotationName);
        }
        List<String> out = new ArrayList<>();
        for (String path : batch.extras().join()) {
            if (path != null) {
                out.add(path);
            }
        }
        return out;
    }

    /**
     * What a job left unstitched.
     *
     * @param targetKind "angle" or "channel"
     * @param targets the job's targets
     * @param outputs each target's output path, null where it did not stitch
     * @param derivedExpected how many derived outputs the job had
     * @param derivedStitched how many of them stitched
     * @return null when everything stitched, else a sentence naming what did not
     */
    static String unstitchedText(
            String targetKind, List<String> targets, List<String> outputs, int derivedExpected, int derivedStitched) {
        List<String> missing = new ArrayList<>();
        for (int i = 0; i < targets.size(); i++) {
            if (i >= outputs.size() || outputs.get(i) == null) {
                missing.add(targets.get(i));
            }
        }
        List<String> parts = new ArrayList<>();
        if (!missing.isEmpty()) {
            parts.add(missing.size() + " of " + targets.size() + " " + targetKind + "(s) did not stitch ("
                    + String.join(", ", missing) + ")");
        }
        if (derivedStitched < derivedExpected) {
            parts.add((derivedExpected - derivedStitched) + " of " + derivedExpected
                    + " derived output(s) did not stitch");
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    /** A status line that goes to the job's row in the queue window and in the progress dialog. */
    private static java.util.function.Consumer<String> statusSink(
            StitchingQueueWindow queueWindow, DualProgressDialog progressDialog, String operationId) {
        return line -> {
            if (queueWindow != null) {
                queueWindow.updateStatus(operationId, line);
            }
            if (progressDialog != null) {
                progressDialog.updateStitchingStatus(operationId, line);
            }
        };
    }

    /** Stitch one target, converting any failure into a null result so siblings still complete. */
    private static String stitchOne(
            String sub,
            String targetKind,
            int position,
            int total,
            Map<String, Object> stitchParams,
            Path tileBaseDir,
            String projectsFolder,
            String sampleName,
            String modeWithIndex,
            String annotationName,
            String compression,
            double pixelSize,
            int downsampleFactor,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ModalityHandler handler) {
        logger.info("Stitching {} {} ({}/{})", targetKind, sub, position, total);
        try {
            return processAngleWithIsolation(
                    tileBaseDir,
                    sub,
                    projectsFolder,
                    sampleName,
                    modeWithIndex,
                    annotationName,
                    compression,
                    pixelSize,
                    downsampleFactor,
                    gui,
                    project,
                    handler,
                    stitchParams);
        } catch (Exception e) {
            logger.error("Failed to stitch {} {} ({}/{}): {}", targetKind, sub, position, total, e.getMessage(), e);
            return null;
        }
    }

    /**
     * Copy the stitch parameters with a registration mode attached.
     *
     * <p>Copied rather than mutated because the map is shared across the concurrent targets, which
     * need different modes.
     */
    /** {@code stitchParams} with the job's progress sink, which the stitch hands its progress to. */
    private static Map<String, Object> withProgress(Map<String, Object> stitchParams, StitchJobStatus status) {
        Map<String, Object> copy = stitchParams == null ? new HashMap<>() : new HashMap<>(stitchParams);
        java.util.function.Consumer<TargetEta> sink = status::progress;
        copy.put(TileProcessingUtilities.PROGRESS_KEY, sink);
        return copy;
    }

    private static Map<String, Object> withRegistrationMode(Map<String, Object> stitchParams, Object mode) {
        Map<String, Object> copy = stitchParams == null ? new HashMap<>() : new HashMap<>(stitchParams);
        copy.put(TileProcessingUtilities.REGISTRATION_MODE_KEY, mode);
        return copy;
    }

    private static CompletableFuture<Void> performStitchingInternal(
            String targetName,
            SampleSetupResult sample,
            StitchingMetadata metadata,
            String modeWithIndex,
            List<AngleExposure> angleExposures,
            double pixelSize,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ExecutorService executor,
            ModalityHandler handler,
            String sampleName,
            String projectsFolder,
            DualProgressDialog dualProgressDialog,
            StitchingOptions options,
            ImportContext importContextIn) {

        final StitchingOptions stitchOptions = options != null ? options : StitchingOptions.defaults();

        // Register this job with the stitching queue window (non-modal) before starting
        final String operationId = sampleName + " - " + targetName;
        final ImportContext importContext = importContextIn.forOperation(operationId);
        final StitchingQueueWindow[] dialogRef = {null};
        final CountDownLatch dialogLatch = new CountDownLatch(1);
        try {
            Runnable register = () -> {
                try {
                    dialogRef[0] = StitchingQueueWindow.show(operationId, operationId);
                    // Also register with DualProgressDialog if provided
                    if (dualProgressDialog != null) {
                        dualProgressDialog.registerStitchingOperation(operationId, operationId);
                    }
                } finally {
                    dialogLatch.countDown();
                }
            };
            // On the FX thread, register directly: a posted task cannot run while this
            // thread waits for it, so the wait below would always time out.
            if (Platform.isFxApplicationThread()) {
                register.run();
            } else {
                Platform.runLater(register);
            }
            // Wait for dialog creation to complete (max 5 seconds)
            if (!dialogLatch.await(5, TimeUnit.SECONDS)) {
                logger.warn("Timeout waiting for the stitching queue registration");
            }
        } catch (Exception e) {
            logger.warn("Failed to register the stitching job in the queue window", e);
        }
        final StitchingQueueWindow blockingDialog = dialogRef[0];

        // Channel-based modalities (widefield IF, BF+IF) write per-channel tiles into
        // per-channel subdirectories named after the channel id. Detect this by asking
        // the handler for its channel library; if non-empty, take the channel branch
        // which mirrors the multi-angle isolation flow but using channel ids as the
        // subdirectory names.
        List<String> channelIdsForStitching = resolveChannelIdsForStitching(handler, sample);
        logger.info(
                "Stitcher branch selector: modality='{}' objective='{}' -> resolved {} channel(s): {}, angleExposures.size={}",
                sample != null ? sample.modality() : null,
                sample != null ? sample.objective() : null,
                channelIdsForStitching.size(),
                channelIdsForStitching,
                angleExposures != null ? angleExposures.size() : 0);
        // Reserve the job's project entries now, before the stitching thread reaches it, so
        // the operator sees them (with the stitching placeholder) while the stitch runs and
        // while they go on to the next slide. OME-TIFF only; a wrong prediction is dropped when
        // the job finishes and the real file is imported the ordinary way.
        final ProjectEntryReservation reservation = reserveOutputs(
                targetName,
                metadata,
                sampleName,
                projectsFolder,
                modeWithIndex,
                angleExposures,
                channelIdsForStitching,
                stitchOptions,
                handler,
                project);

        if (!channelIdsForStitching.isEmpty()) {
            return stitchChannelDirectories(
                    targetName,
                    channelIdsForStitching,
                    metadata,
                    operationId,
                    blockingDialog,
                    dualProgressDialog,
                    sampleName,
                    projectsFolder,
                    modeWithIndex,
                    pixelSize,
                    gui,
                    project,
                    executor,
                    handler,
                    stitchOptions,
                    importContext,
                    reservation);
        }

        if (angleExposures != null && angleExposures.size() > 1) {
            logger.info("Stitching {} angles for target: {}", angleExposures.size(), targetName);

            // For multi-angle acquisitions, do ONE batch stitch with "." as matching string
            return CompletableFuture.runAsync(
                    () -> {
                        // Set once the pool is running, so a failure can wait for its derived outputs.
                        final StitchingRegistration.Batch[] batchRef = {null};
                        try {
                            String annotationName = targetName;

                            if (blockingDialog != null) {
                                blockingDialog.updateStatus(
                                        operationId,
                                        "Initializing multi-angle stitching for " + annotationName + "...");
                            }

                            logger.info(
                                    "Performing batch stitching for {} with {} angles",
                                    annotationName,
                                    angleExposures.size());
                            logger.info(
                                    "Metadata - offset: ({}, {}) um, flipX: {}, flipY: {}, parent: {}",
                                    metadata.xOffset,
                                    metadata.yOffset,
                                    metadata.flipX,
                                    metadata.flipY,
                                    metadata.parentEntry != null ? metadata.parentEntry.getImageName() : "none");

                            // Get standard stitching configuration
                            StitchingConfiguration.StitchingParams stitchingConfig =
                                    StitchingConfiguration.getStandardConfiguration();
                            String compression = stitchingConfig.compressionType();

                            // Create enhanced parameters map for UtilityFunctions
                            // NOTE: For multi-angle acquisitions, do NOT pass blockingDialog to individual angle
                            // processing calls to prevent premature dialog closure. Dialog will be completed
                            // manually after all angles/biref/sum are processed.
                            Map<String, Object> stitchParams = new HashMap<>();
                            stitchParams.put("metadata", metadata);
                            // Pipelined multi-slide acquire: suppress the import's viewer side
                            // effects and await real import completion (read in
                            // TileProcessingUtilities.stitchImagesAndUpdateProject).
                            importContext.applyTo(stitchParams);
                            if (reservation != null) {
                                stitchParams.put(ProjectEntryReservation.STITCH_PARAMS_KEY, reservation);
                            }
                            // Do NOT include blockingDialog or operationId for multi-angle case

                            if (blockingDialog != null) {
                                blockingDialog.updateStatus(
                                        operationId,
                                        "Processing " + angleExposures.size() + " angles for " + annotationName
                                                + "...");
                            }

                            // Process each angle individually using directory isolation to prevent cross-matching
                            logger.info(
                                    "Processing {} angle directories using isolation approach", angleExposures.size());

                            List<String> stitchedImages = new ArrayList<>();
                            Path tileBaseDir = Paths.get(projectsFolder, sampleName, modeWithIndex, annotationName);

                            logger.info(
                                    "Starting multi-angle processing for {} angles in directory: {}",
                                    angleExposures.size(),
                                    tileBaseDir);

                            // Log initial directory state
                            try {
                                if (Files.exists(tileBaseDir)) {
                                    // Closed at once: an open directory handle stops Windows
                                    // from deleting or renaming the folder later in the run.
                                    List<Path> subdirs;
                                    try (var entries = Files.list(tileBaseDir)) {
                                        subdirs = entries.filter(Files::isDirectory)
                                                .toList();
                                    }
                                    logger.info(
                                            "Initial tile base directory contains {} subdirectories", subdirs.size());
                                    logger.debug("Subdirectories:");
                                    subdirs.forEach(path -> logger.debug("  - {}", path.getFileName()));
                                } else {
                                    logger.warn("Tile base directory does not exist: {}", tileBaseDir);
                                }
                            } catch (IOException e) {
                                logger.warn("Could not list initial tile base directory: {}", e.getMessage());
                            }

                            // Both OME-TIFF and OME-ZARR stitch their angles in
                            // parallel, bounded by the "Stitching concurrency"
                            // preference (default 4). Each angle is an independent
                            // writer to its own output file -- see stitchTargetsBounded.
                            logger.info(
                                    "Starting bounded-parallel stitching for {} angles (format={})",
                                    angleExposures.size(),
                                    stitchingConfig.outputFormat());

                            List<String> angleSubdirs = new ArrayList<>(angleExposures.size());
                            for (AngleExposure ae : angleExposures) {
                                angleSubdirs.add(String.valueOf(ae.ticks()));
                            }
                            // Modality-specific outputs (PPM .biref / .sum) stitch on the angles'
                            // pool, so they do not wait for the last angle to finish.
                            List<String> derivedDirs = findDerivedDirectories(handler, tileBaseDir, angleSubdirs);
                            boolean derivedConcurrent = QPPreferenceDialog.getStitchDerivedConcurrently();
                            StitchJobStatus status = new StitchJobStatus(
                                    "angles",
                                    angleSubdirs,
                                    derivedDirs,
                                    derivedConcurrent ? null : "the last angle",
                                    statusSink(blockingDialog, dualProgressDialog, operationId));
                            status.phase("Stitching " + annotationName);
                            status.onRemaining(sec -> StitchingQueueWindow.updateRemaining(operationId, sec));
                            StitchingRegistration.Batch batch = stitchTargetsBounded(
                                    angleSubdirs,
                                    "angle",
                                    tileBaseDir,
                                    projectsFolder,
                                    sampleName,
                                    modeWithIndex,
                                    annotationName,
                                    compression,
                                    pixelSize,
                                    stitchingConfig.downsampleFactor(),
                                    gui,
                                    project,
                                    handler,
                                    stitchParams,
                                    null,
                                    derivedDirs,
                                    derivedConcurrent,
                                    false,
                                    status);
                            batchRef[0] = batch;
                            for (String outPath : batch.siblings()) {
                                if (outPath != null) {
                                    stitchedImages.add(outPath);
                                }
                            }

                            logger.info(
                                    "Completed bounded-parallel stitching of {} angles. Successfully stitched {} images.",
                                    angleExposures.size(),
                                    stitchedImages.size());

                            List<String> derivedImages = awaitDerived(batch, status, annotationName);
                            stitchedImages.addAll(derivedImages);
                            if (!derivedDirs.isEmpty()) {
                                logger.info(
                                        "Derived outputs for {}: {} of {} stitched ({})",
                                        annotationName,
                                        derivedImages.size(),
                                        derivedDirs.size(),
                                        derivedImages);
                            }

                            // Return path of last successfully processed image
                            String outPath =
                                    stitchedImages.isEmpty() ? null : stitchedImages.get(stitchedImages.size() - 1);

                            logger.info("Batch stitching completed for {}, output: {}", annotationName, outPath);

                            String unstitched = unstitchedText(
                                    "angle", angleSubdirs, batch.siblings(), derivedDirs.size(), derivedImages.size());
                            if (unstitched != null) {
                                throw new IOException(unstitched);
                            }
                            if (reservation != null) {
                                reservation.dropUnfilled("multi-angle job finished");
                            }
                            // Complete the blocking dialog now that ALL angles/post-processing are done
                            if (blockingDialog != null) {
                                logger.info("Completing stitching dialog operation after all images processed");
                                blockingDialog.completeOperation(operationId);
                            }
                            // Also complete in DualProgressDialog if provided
                            if (dualProgressDialog != null) {
                                dualProgressDialog.completeStitchingOperation(operationId);
                            }

                        } catch (Exception e) {
                            logger.error("Stitching failed for {}", targetName, e);
                            awaitDerivedAfterFailure(batchRef[0], targetName);
                            if (reservation != null) {
                                reservation.failUnfilled(e.getMessage());
                            }

                            // Mark operation as failed
                            if (blockingDialog != null) {
                                blockingDialog.failOperation(operationId, e.getMessage());
                            }
                            // Also mark failed in DualProgressDialog if provided
                            if (dualProgressDialog != null) {
                                dualProgressDialog.failStitchingOperation(operationId, e.getMessage());
                            }
                            if (blockingDialog == null) {
                                Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                        String.format("Stitching failed for %s: %s", targetName, e.getMessage()),
                                        "Stitching Error"));
                            }
                            throw new IllegalStateException(
                                    "Stitching failed for " + targetName + ": " + e.getMessage(), e);
                        }
                    },
                    executor);
        } else {
            // Single stitch for non-rotational acquisition (no angles)
            return CompletableFuture.runAsync(
                    () -> {
                        try {
                            String annotationName = targetName;

                            if (blockingDialog != null) {
                                blockingDialog.updateStatus(
                                        operationId, "Initializing single stitching for " + annotationName + "...");
                            }

                            logger.info("Stitching single acquisition for {}", annotationName);
                            logger.info(
                                    "Metadata - offset: ({}, {}) um, flipX: {}, flipY: {}, parent: {}",
                                    metadata.xOffset,
                                    metadata.yOffset,
                                    metadata.flipX,
                                    metadata.flipY,
                                    metadata.parentEntry != null ? metadata.parentEntry.getImageName() : "none");

                            String compression = String.valueOf(QPPreferenceDialog.getCompressionTypeProperty());

                            // Create enhanced parameters map. Pass blockingDialog/operationId so
                            // TileProcessingUtilities can complete the dialog itself after project
                            // import, which is the correct point to close it -- otherwise the
                            // dialog stays up through the async import and the user sees a stale
                            // "processing..." message.
                            Map<String, Object> stitchParams = new HashMap<>();
                            stitchParams.put("metadata", metadata);
                            stitchParams.put("blockingDialog", blockingDialog);
                            stitchParams.put("operationId", operationId);
                            // Pipelined multi-slide acquire: suppress the import's viewer side
                            // effects and await real import completion (read in
                            // TileProcessingUtilities.stitchImagesAndUpdateProject).
                            importContext.applyTo(stitchParams);
                            if (reservation != null) {
                                stitchParams.put(ProjectEntryReservation.STITCH_PARAMS_KEY, reservation);
                            }

                            if (blockingDialog != null) {
                                blockingDialog.updateStatus(
                                        operationId, "Processing single acquisition for " + annotationName + "...");
                            }

                            // Check if we have exactly one angle (tiles are in angle subfolder)
                            String matchingString = annotationName;
                            if (angleExposures != null && angleExposures.size() == 1) {
                                // Single angle case - tiles are in angle subfolder (e.g., "5.0")
                                matchingString =
                                        String.valueOf(angleExposures.get(0).ticks());
                                logger.info("Single angle acquisition - looking in subfolder: {}", matchingString);
                            }

                            // Single-acquisition stitches have no sibling targets to barrier against,
                            // so they take the single-grid mode rather than the solve/apply split.
                            // Without this the branch called the stitcher with no registrationMode at
                            // all and silently stitched at nominal positions -- which is every
                            // single-angle acquisition, i.e. all brightfield and fluorescence work.
                            // The whole point of routing stitching through StitchingRegistration is
                            // that a path cannot skip registration by omission; this one did.
                            java.nio.file.Path singleTileBaseDir =
                                    java.nio.file.Paths.get(projectsFolder, sampleName, modeWithIndex, annotationName);
                            Object singleMode = StitchingRegistration.modeForReuse(singleTileBaseDir);
                            if (singleMode != null) {
                                stitchParams.put(TileProcessingUtilities.REGISTRATION_MODE_KEY, singleMode);
                            }

                            String outPath = TileProcessingUtilities.stitchImagesAndUpdateProject(
                                    projectsFolder,
                                    sampleName,
                                    modeWithIndex,
                                    annotationName,
                                    matchingString, // Use angle folder name as matching string for single-angle
                                    // acquisitions
                                    gui,
                                    project,
                                    compression,
                                    pixelSize,
                                    1,
                                    handler,
                                    stitchParams // Pass metadata
                                    );
                            if (reservation != null) {
                                reservation.dropUnfilled("single-file job finished");
                            }

                            logger.info("Stitching completed for {}, output: {}", annotationName, outPath);

                            // Note: Dialog completion is handled in TileProcessingUtilities after project import
                            // But we complete the DualProgressDialog here since TileProcessingUtilities doesn't have
                            // access to it
                            if (dualProgressDialog != null) {
                                dualProgressDialog.completeStitchingOperation(operationId);
                            }

                        } catch (Exception e) {
                            logger.error("Stitching failed for {}", targetName, e);
                            if (reservation != null) {
                                reservation.failUnfilled(e.getMessage());
                            }

                            // Mark operation as failed
                            if (blockingDialog != null) {
                                blockingDialog.failOperation(operationId, e.getMessage());
                            }
                            // Also mark failed in DualProgressDialog if provided
                            if (dualProgressDialog != null) {
                                dualProgressDialog.failStitchingOperation(operationId, e.getMessage());
                            }
                            if (blockingDialog == null) {
                                Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                        String.format("Stitching failed for %s: %s", targetName, e.getMessage()),
                                        "Stitching Error"));
                            }
                            throw new IllegalStateException(
                                    "Stitching failed for " + targetName + ": " + e.getMessage(), e);
                        }
                    },
                    executor);
        }
    }

    /**
     * Calculates metadata for a region-based acquisition (BoundedAcquisitionWorkflow).
     * Since there's no actual annotation, we create default metadata.
     *
     * @param sampleName The actual sample folder name (from ProjectInfo)
     * @param modeWithIndex Per-acquisition folder name (e.g. {@code "ppm_10x_1"}).
     *                      When non-null and parentEntry is also null, the BoundingBox
     *                      angle/channel entries share a synthesized
     *                      {@code base_image = <regionName>_<modeWithIndex>} so the
     *                      QuPath project sort groups one acquisition's N files
     *                      together. When null the legacy own-name fallback runs.
     */
    private static StitchingMetadata calculateMetadataForRegion(
            String regionName,
            String sampleName,
            Double stageBoundsX1Um,
            Double stageBoundsY1Um,
            Double stageBoundsX2Um,
            Double stageBoundsY2Um,
            SampleSetupResult sample,
            String modeWithIndex) {

        // A region given as stage bounds was not drawn on any image, so it has no parent:
        // whatever image is open in the viewer when the stitch starts is unrelated to it.
        ProjectImageEntry<BufferedImage> parentEntry = null;

        // For Bounded Acquisition, we don't have actual annotation coordinates
        // The offset should be 0,0 since it's a full-slide acquisition
        double xOffset = 0.0;
        double yOffset = 0.0;

        // The flip state of the stitched output is determined by the
        // stitcher (StageImageTransform.stitcherFlipFlags), NOT by the
        // macro flip preferences. The macro flip preferences control scanner/
        // macro image display; the stitcher flip accounts for stage polarity
        // + camera orientation. These can differ (e.g. OWS3 has inverted
        // stage axes -> stitcher flips, but no scanner -> macro flip = false).
        boolean[] stitcherFlips = StageImageTransform.current().stitcherFlipFlags();
        boolean flipX = stitcherFlips[0];
        boolean flipY = stitcherFlips[1];
        logger.info("Region stitching flip flags from StageImageTransform: flipX={}, flipY={}", flipX, flipY);

        // Stamp source microscope (config name) + active detector so the
        // stitched image carries enough metadata for cross-system alignment
        // and per-detector flip / WB lookup. Detector follows the user's
        // most-recent dropdown choice (the same source the WB and BG
        // dialogs use).
        String sourceMicroscope = resolveSourceMicroscope();
        String detector = qupath.ext.qpsc.preferences.PersistentPreferences.getLastDetector();
        if (detector != null && detector.isEmpty()) detector = null;

        // Camera FOV in stage microns. Required by
        // autoRegisterBoundsTransformIfAvailable so it can compute the
        // correct ASYMMETRIC image bounds: TilingUtilities anchors the tile
        // grid with the first tile's CENTER on the annotation top-left, so
        // the top/left extension is always exactly half a FOV, while the
        // bottom/right extension can be more (ceiling rounding adds extra
        // tiles to cover the far edge). Without FOV, the auto-register
        // code's symmetric-halfFOV assumption put pixel(0,0) at the wrong
        // stage corner, giving a half-FOV Y-axis
        // error on the Move-to-Centroid path.
        Double fovXUm = null;
        Double fovYUm = null;
        try {
            qupath.ext.qpsc.config.MicroscopeConfigManager mgr =
                    qupath.ext.qpsc.config.MicroscopeConfigManager.getInstanceIfAvailable();
            if (mgr != null && sample != null) {
                double[] fov = mgr.getCameraFOV(sample.modality(), sample.objective(), sample.detector());
                if (fov != null && fov.length == 2) {
                    fovXUm = fov[0];
                    fovYUm = fov[1];
                }
            }
        } catch (Exception e) {
            logger.warn(
                    "Could not resolve camera FOV for bounded acquisition metadata "
                            + "(modality={}, objective={}, detector={}): {}",
                    sample != null ? sample.modality() : null,
                    sample != null ? sample.objective() : null,
                    sample != null ? sample.detector() : null,
                    e.getMessage());
        }

        // BoundingBox / Bounded acquisitions have no parent entry, so each
        // angle (or channel) entry would otherwise be its own base_image --
        // a single PPM acquisition lands as 4 unrelated rows in the project
        // sort. Synthesize a stable per-acquisition base_image so the N
        // entries land together. Format: "<regionName>_<modeWithIndex>"
        // (e.g. "bounds_ppm_10x_1"). modeWithIndex already encodes
        // modality + objective + acquisition counter, so re-acquiring the
        // same region yields a distinct base_image ("..._1" vs "..._2").
        String baseImageOverride = null;
        if (modeWithIndex != null && !modeWithIndex.isEmpty()) {
            String regionPart = (regionName == null || regionName.isEmpty()) ? "region" : regionName;
            baseImageOverride = regionPart + "_" + modeWithIndex;
        }

        return new StitchingMetadata(
                parentEntry,
                xOffset,
                yOffset,
                flipX,
                flipY,
                sampleName,
                sample != null ? sample.modality() : null,
                sample != null ? sample.objective() : null,
                null, // angle
                null, // annotationName
                null, // imageIndex
                stageBoundsX1Um,
                stageBoundsY1Um,
                stageBoundsX2Um,
                stageBoundsY2Um,
                fovXUm,
                fovYUm,
                detector,
                sourceMicroscope,
                baseImageOverride);
    }

    /**
     * Resolve the source-microscope identifier for stitched-image metadata.
     * Reads {@code MicroscopeConfigManager.getMicroscopeName()} from the
     * active config; on any failure returns {@code null} so the metadata
     * field is omitted rather than populated with a wrong value.
     */
    /** Saves the stamps just put on an entry; a failure is logged, never thrown. */
    private static void syncProject(Project<BufferedImage> project) {
        try {
            project.syncChanges();
        } catch (Exception e) {
            logger.warn("Could not save the project after stamping an imported image: {}", e.getMessage());
        }
    }

    private static String resolveSourceMicroscope() {
        try {
            String configPath = qupath.ext.qpsc.preferences.QPPreferenceDialog.getMicroscopeConfigFileProperty();
            if (configPath == null || configPath.isEmpty()) return null;
            String name = qupath.ext.qpsc.config.MicroscopeConfigManager.getInstance(configPath)
                    .getMicroscopeName();
            return (name == null || name.isEmpty() || "Unknown".equals(name)) ? null : name;
        } catch (Exception e) {
            logger.debug("Could not resolve source microscope name for stitching metadata: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Calculates metadata for a stitched sub-image based on its parent annotation.
     * Computes the annotation's stage bounds from the parent's alignment transform
     * so that the sub-image gets its own auto-registered pixel-to-stage alignment.
     */
    private static StitchingMetadata calculateMetadata(
            PathObject annotation,
            String sampleName,
            QuPathGUI gui,
            Project<BufferedImage> project,
            AffineTransform fullResToStage,
            ProjectImageEntry<BufferedImage> capturedParentEntry,
            String modality,
            String objective) {

        // Use pre-captured parent entry if available (stable across the whole session).
        ProjectImageEntry<BufferedImage> parentEntry = capturedParentEntry;
        if (parentEntry == null && gui.getViewer().hasServer() && gui.getImageData() != null) {
            parentEntry = project.getEntry(gui.getImageData());
        }

        // Calculate offset (annotation top-left in stage coords)
        double[] offset = TransformationFunctions.calculateAnnotationOffsetFromSlideCorner(annotation, fullResToStage);

        // Stitcher flip flags (same as bounding-box path -- the stitcher
        // determines the output image orientation, not the parent's metadata)
        boolean[] stitcherFlips = StageImageTransform.current().stitcherFlipFlags();
        boolean flipX = stitcherFlips[0];
        boolean flipY = stitcherFlips[1];

        // Compute annotation stage bounds so the sub-image gets its own
        // auto-registered alignment via autoRegisterBoundsTransformIfAvailable.
        Double stageBoundsX1 = null, stageBoundsY1 = null;
        Double stageBoundsX2 = null, stageBoundsY2 = null;
        if (annotation != null && annotation.getROI() != null && fullResToStage != null) {
            ROI roi = annotation.getROI();
            double[] topLeft = TransformationFunctions.transformQuPathFullResToStage(
                    new double[] {roi.getBoundsX(), roi.getBoundsY()}, fullResToStage);
            double[] botRight = TransformationFunctions.transformQuPathFullResToStage(
                    new double[] {roi.getBoundsX() + roi.getBoundsWidth(), roi.getBoundsY() + roi.getBoundsHeight()},
                    fullResToStage);
            // Ensure min/max ordering (transform may have negative scales)
            stageBoundsX1 = Math.min(topLeft[0], botRight[0]);
            stageBoundsY1 = Math.min(topLeft[1], botRight[1]);
            stageBoundsX2 = Math.max(topLeft[0], botRight[0]);
            stageBoundsY2 = Math.max(topLeft[1], botRight[1]);
            logger.info(
                    "Sub-image annotation stage bounds: ({},{}) -> ({},{})",
                    String.format("%.1f", stageBoundsX1),
                    String.format("%.1f", stageBoundsY1),
                    String.format("%.1f", stageBoundsX2),
                    String.format("%.1f", stageBoundsY2));
        }

        String annotationName = annotation != null ? annotation.getName() : null;

        String sourceMicroscope = resolveSourceMicroscope();
        String detector = qupath.ext.qpsc.preferences.PersistentPreferences.getLastDetector();
        if (detector != null && detector.isEmpty()) detector = null;

        // Camera FOV in stage microns. Required by
        // autoRegisterBoundsTransformIfAvailable so it can anchor the image's
        // top/left edge at exactly half a FOV before the annotation (the tile
        // grid centers the first tile on the annotation top-left). Without it,
        // auto-register falls back to a symmetric-halfFOV assumption that is
        // wrong whenever the tile grid overshoots the annotation, putting the
        // image origin off by the rounding asymmetry -- the half-FOV-Y
        // Move-to-Centroid error. The
        // BoundingBox-path builder resolves this too; this sub-image /
        // annotation path must not ship null.
        Double fovXUm = null;
        Double fovYUm = null;
        try {
            qupath.ext.qpsc.config.MicroscopeConfigManager mgr =
                    qupath.ext.qpsc.config.MicroscopeConfigManager.getInstanceIfAvailable();
            if (mgr != null && modality != null && objective != null) {
                double[] fov = mgr.getCameraFOV(modality, objective, detector);
                if (fov != null && fov.length == 2) {
                    fovXUm = fov[0];
                    fovYUm = fov[1];
                }
            }
        } catch (Exception e) {
            logger.warn(
                    "Could not resolve camera FOV for sub-image metadata "
                            + "(modality={}, objective={}, detector={}): {} -- "
                            + "auto-register will fall back to symmetric half-FOV",
                    modality,
                    objective,
                    detector,
                    e.getMessage());
        }

        return new StitchingMetadata(
                parentEntry,
                offset[0],
                offset[1],
                flipX,
                flipY,
                sampleName,
                modality,
                objective,
                null,
                annotationName,
                null,
                stageBoundsX1,
                stageBoundsY1,
                stageBoundsX2,
                stageBoundsY2,
                fovXUm,
                fovYUm,
                detector,
                sourceMicroscope);
    }

    /**
     * Queries the modality handler for its channel library and returns the list of
     * channel ids to stitch. Returns an empty list for angle-based modalities. The
     * channel ids double as subdirectory names under the annotation folder (mirroring
     * how PPM uses angle-tick strings as subdirectory names).
     *
     * <p>Channel library lookup is keyed by the enhanced profile name (e.g.
     * {@code "Fluorescence_10x"}), NOT the base modality name
     * ({@code "Fluorescence"}), because {@code acquisition_profiles[]} and the
     * per-profile channel library are indexed by the enhanced key. Passing the
     * base modality here was the second instance of the bug we fixed in
     * {@code AngleResolutionService} / {@code BoundedAcquisitionWorkflow}; the
     * stitcher would silently fall through to the angle-based path on an empty
     * {@code bounds/} folder (because the tiles were in {@code bounds/FITC/}
     * etc.) and the user would see only one channel in the final image.
     */
    private static List<String> resolveChannelIdsForStitching(ModalityHandler handler, SampleSetupResult sample) {
        if (handler == null || sample == null) {
            logger.info("resolveChannelIdsForStitching: early exit -- handler={} sample={}", handler, sample);
            return List.of();
        }
        String profileKey =
                qupath.ext.qpsc.config.ObjectiveUtils.createEnhancedFolderName(sample.modality(), sample.objective());
        logger.info(
                "resolveChannelIdsForStitching: handler={} modality='{}' objective='{}' -> profileKey='{}'",
                handler.getClass().getSimpleName(),
                sample.modality(),
                sample.objective(),
                profileKey);
        try {
            List<Channel> channels = handler.getChannels(profileKey, sample.objective(), sample.detector())
                    .join();
            int count = channels == null ? 0 : channels.size();
            logger.info(
                    "resolveChannelIdsForStitching: handler.getChannels('{}') returned {} channel(s)",
                    profileKey,
                    count);
            if (channels == null || channels.isEmpty()) {
                return List.of();
            }
            List<String> ids = new ArrayList<>(channels.size());
            for (Channel c : channels) {
                ids.add(c.id());
            }
            logger.info("resolveChannelIdsForStitching: resolved ids={}", ids);
            return ids;
        } catch (Exception e) {
            logger.warn(
                    "Failed to resolve channel library for stitching (profile={}): {}", profileKey, e.getMessage(), e);
            return List.of();
        }
    }

    /**
     * Stitches each channel subdirectory sequentially, mirroring the multi-angle
     * flow but keyed by channel id instead of angle tick. Produces one
     * single-channel pyramidal OME-TIFF per channel; a downstream combine step
     * (future work) is expected to merge these into a single multichannel image.
     */
    private static CompletableFuture<Void> stitchChannelDirectories(
            String annotationName,
            List<String> channelIds,
            StitchingMetadata metadata,
            String operationId,
            StitchingQueueWindow blockingDialog,
            DualProgressDialog dualProgressDialog,
            String sampleName,
            String projectsFolder,
            String modeWithIndex,
            double pixelSize,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ExecutorService executor,
            ModalityHandler handler,
            StitchingOptions options,
            ImportContext importContext,
            ProjectEntryReservation reservation) {

        logger.info(
                "Stitching {} channels for: {} (organization={}, splitChannels={})",
                channelIds.size(),
                annotationName,
                options.organization(),
                options.splitChannelIds());

        return CompletableFuture.runAsync(
                () -> {
                    // Set once the pool is running, so a failure can wait for its derived outputs.
                    final StitchingRegistration.Batch[] batchRef = {null};
                    try {
                        if (blockingDialog != null) {
                            blockingDialog.updateStatus(
                                    operationId, "Initializing multi-channel stitching for " + annotationName + "...");
                        }

                        StitchingConfiguration.StitchingParams stitchingConfig =
                                StitchingConfiguration.getStandardConfiguration();
                        String compression = stitchingConfig.compressionType();

                        Map<String, Object> stitchParams = new HashMap<>();
                        stitchParams.put("metadata", metadata);
                        // Pipelined multi-slide acquire: suppress the import's viewer side
                        // effects and await real import completion (per-channel intermediates
                        // are not imported here, but the merged/fallback imports below are).
                        importContext.applyTo(stitchParams);
                        if (reservation != null) {
                            stitchParams.put(ProjectEntryReservation.STITCH_PARAMS_KEY, reservation);
                        }
                        // Skip per-channel project import: only the merged
                        // multichannel file becomes a project entry. The
                        // per-channel files are still stitched and renamed on
                        // disk for forensics, but never appear in the project
                        // tree -- which avoids the qpdata "save?" prompt that
                        // QuPath fires when an entry is created and then
                        // removed in the same run.
                        stitchParams.put("skipProjectImport", Boolean.TRUE);

                        Path tileBaseDir = Paths.get(projectsFolder, sampleName, modeWithIndex, annotationName);

                        // Filter to only channels that were actually acquired. The library
                        // may list DAPI/FITC/TRITC/Cy5 but the user may have picked only a
                        // subset -- the Python side creates per-channel subdirs on demand,
                        // so any missing subdir means "not acquired for this run". Trying
                        // to stitch a non-existent subdir just logs a warning and wastes
                        // time, so drop them before the loop.
                        List<String> acquiredChannelIds = new ArrayList<>();
                        for (String cid : channelIds) {
                            Path channelSubdir = tileBaseDir.resolve(cid);
                            if (Files.isDirectory(channelSubdir)) {
                                acquiredChannelIds.add(cid);
                            } else {
                                logger.debug(
                                        "Skipping channel '{}' -- subdirectory does not exist: {}", cid, channelSubdir);
                            }
                        }
                        logger.info(
                                "Library declared {} channel(s); found {} on disk: {}",
                                channelIds.size(),
                                acquiredChannelIds.size(),
                                acquiredChannelIds);

                        if (acquiredChannelIds.isEmpty()) {
                            logger.error("No channel subdirectories found in {}; nothing to stitch", tileBaseDir);
                            if (reservation != null) {
                                reservation.failUnfilled("No channel tiles found");
                            }
                            if (blockingDialog != null) {
                                blockingDialog.failOperation(operationId, "No channel tiles found");
                            }
                            if (dualProgressDialog != null) {
                                dualProgressDialog.failStitchingOperation(operationId, "No channel tiles found");
                            }
                            return;
                        }

                        List<String> stitchedImages = new ArrayList<>();

                        logger.info(
                                "Starting channel processing for {} channels in directory: {}",
                                acquiredChannelIds.size(),
                                tileBaseDir);

                        // Channels are stitched in parallel, bounded by the "Stitching
                        // concurrency" preference (default 4). Each channel is an
                        // independent writer to its own output file. The result list is
                        // positionally aligned to acquiredChannelIds so the split/merge
                        // partition below keeps its index pairing.
                        //
                        // Outputs the acquisition computed from the channels and wrote to folders
                        // of their own (LC-PolScope retardance/, orientation/, orientation_color/)
                        // are the result of such a run, not an extra. They read their own tiles,
                        // never the per-channel files or the merge, so they stitch on the same pool,
                        // queued behind the channels, and may still be running during the merge.
                        List<String> derivedDirs = findDerivedDirectories(handler, tileBaseDir, acquiredChannelIds);
                        // Off: derived outputs wait for the merge, as before they shared the pool.
                        boolean derivedConcurrent = QPPreferenceDialog.getStitchDerivedConcurrently();
                        long channelsMerged = acquiredChannelIds.stream()
                                .filter(c -> !options.isSplit(c))
                                .count();
                        StitchJobStatus status = new StitchJobStatus(
                                "channels",
                                acquiredChannelIds,
                                derivedDirs,
                                derivedConcurrent ? null : "the merge",
                                statusSink(blockingDialog, dualProgressDialog, operationId));
                        status.phase("Stitching " + annotationName);
                        status.onRemaining(sec -> StitchingQueueWindow.updateRemaining(operationId, sec));
                        StitchingRegistration.Batch batch = stitchTargetsBounded(
                                acquiredChannelIds,
                                "channel",
                                tileBaseDir,
                                projectsFolder,
                                sampleName,
                                modeWithIndex,
                                annotationName,
                                compression,
                                pixelSize,
                                stitchingConfig.downsampleFactor(),
                                gui,
                                project,
                                handler,
                                stitchParams,
                                options.alignmentFor(acquiredChannelIds),
                                derivedDirs,
                                derivedConcurrent,
                                channelsMerged >= 2,
                                status);
                        batchRef[0] = batch;
                        List<String> channelResults = batch.siblings();
                        List<String> successfullyStitchedChannelIds = new ArrayList<>();
                        for (int i = 0; i < acquiredChannelIds.size(); i++) {
                            String outPath = channelResults.get(i);
                            if (outPath != null) {
                                stitchedImages.add(outPath);
                                successfullyStitchedChannelIds.add(acquiredChannelIds.get(i));
                                logger.info("Stitch completed for channel {}: {}", acquiredChannelIds.get(i), outPath);
                            }
                        }

                        logger.info(
                                "Completed multi-channel stitching: {} of {} channels succeeded",
                                stitchedImages.size(),
                                acquiredChannelIds.size());

                        // Partition successfully stitched channels into those the user
                        // chose to write as their own file (split) and those to merge into
                        // one multichannel file. stitchedImages[i] pairs with
                        // successfullyStitchedChannelIds[i]. Default options leave the split
                        // set empty, so every channel merges -- unchanged behavior.
                        List<String> mergeImages = new ArrayList<>();
                        List<String> mergeIds = new ArrayList<>();
                        List<String> splitImages = new ArrayList<>();
                        List<String> splitIds = new ArrayList<>();
                        for (int i = 0; i < stitchedImages.size(); i++) {
                            String cid = successfullyStitchedChannelIds.get(i);
                            if (options.isSplit(cid)) {
                                splitImages.add(stitchedImages.get(i));
                                splitIds.add(cid);
                            } else {
                                mergeImages.add(stitchedImages.get(i));
                                mergeIds.add(cid);
                            }
                        }
                        logger.info(
                                "Channel output grouping: {} to merge ({}), {} written as separate file(s)",
                                mergeIds.size(),
                                mergeIds,
                                splitImages.size());

                        // Channels the user split out become their own project entries.
                        if (!splitImages.isEmpty()) {
                            importPerChannelFallback(
                                    splitImages,
                                    splitIds,
                                    metadata,
                                    tileBaseDir.toFile(),
                                    gui,
                                    project,
                                    handler,
                                    importContext,
                                    reservation);
                        }

                        // Merge the remaining (non-split) per-channel pyramids into a single
                        // multichannel pyramid, imported to the project as one entry. A single
                        // leftover channel cannot be merged (ChannelMerger needs >=2 sources),
                        // so it is imported directly as its own entry.
                        if (mergeImages.size() == 1) {
                            logger.info(
                                    "Only one channel to merge for {}; importing it directly as its own entry",
                                    annotationName);
                            importPerChannelFallback(
                                    mergeImages,
                                    mergeIds,
                                    metadata,
                                    tileBaseDir.toFile(),
                                    gui,
                                    project,
                                    handler,
                                    importContext,
                                    reservation);
                        } else if (mergeImages.size() >= 2) {
                            status.phase("Merging " + mergeImages.size() + " channels into a multichannel pyramid");
                            try {
                                Path firstStitch = Paths.get(mergeImages.get(0));
                                String mergedDir = firstStitch.getParent().toString();

                                // Build merged filename via the standard naming scheme
                                // (ImageNameGenerator), with angle/channel slot null since
                                // the merged file collapses channels into one pyramid.
                                // Substitute the long modality token with the short registry
                                // prefix ("Fluorescence" -> "fl") so the merged file matches
                                // the conventional short-name layout used elsewhere. Combos
                                // like BF+IF use their multi-token prefix verbatim
                                // ("bf_if").
                                String shortModalityPrefix = ModalityRegistry.getShortPrefix(handler);
                                String displayName = (metadata != null
                                                && metadata.sampleName != null
                                                && !metadata.sampleName.isEmpty())
                                        ? metadata.sampleName
                                        : sampleName;
                                String[] modalityParts = ImageNameGenerator.parseImagingMode(modeWithIndex);
                                String parsedModality = modalityParts[0];
                                String objective = modalityParts[1];
                                int imageIndex = ImageNameGenerator.extractImageIndex(modeWithIndex);
                                String mergedModality = parsedModality;
                                if (shortModalityPrefix != null
                                        && !shortModalityPrefix.isBlank()
                                        && parsedModality != null
                                        && parsedModality
                                                .toLowerCase(Locale.ROOT)
                                                .startsWith(shortModalityPrefix.toLowerCase(Locale.ROOT))) {
                                    mergedModality = shortModalityPrefix;
                                }
                                String sanitizedAnnotationName = ImageNameGenerator.sanitizeForFilename(annotationName);
                                int candidateIndex = imageIndex;
                                String mergedBaseName = ImageNameGenerator.generateImageName(
                                        displayName,
                                        candidateIndex,
                                        mergedModality,
                                        objective,
                                        sanitizedAnnotationName,
                                        null,
                                        ".ome.tif");
                                File mergedCandidate = new File(mergedDir, mergedBaseName);
                                while (mergedCandidate.exists()) {
                                    candidateIndex++;
                                    mergedBaseName = ImageNameGenerator.generateImageName(
                                            displayName,
                                            candidateIndex,
                                            mergedModality,
                                            objective,
                                            sanitizedAnnotationName,
                                            null,
                                            ".ome.tif");
                                    mergedCandidate = new File(mergedDir, mergedBaseName);
                                }
                                String mergedStem =
                                        mergedBaseName.substring(0, mergedBaseName.length() - ".ome.tif".length());
                                logger.info(
                                        "Merged filename built from naming scheme: stem='{}' (sample={}, modality={}, objective={}, annotation={}, index={})",
                                        mergedStem,
                                        displayName,
                                        mergedModality,
                                        objective,
                                        sanitizedAnnotationName,
                                        candidateIndex);

                                List<Integer> channelColors = getDefaultChannelColors(mergeIds);
                                String mergedPath = ChannelMerger.merge(
                                        mergeImages,
                                        mergeIds,
                                        channelColors,
                                        mergedDir,
                                        mergedStem,
                                        compression,
                                        stitchingConfig.outputFormat());

                                if (mergedPath != null) {
                                    logger.info("Multichannel merge succeeded for {}: {}", annotationName, mergedPath);
                                    qupath.ext.qpsc.stitching.StitchInfoSupport.appendAcquisition(
                                            mergedPath,
                                            metadata,
                                            tileBaseDir.toFile(),
                                            Map.of("channels merged", String.join(", ", mergeIds)));

                                    // Per-channel intermediates were never imported to the
                                    // project (skipProjectImport=true above), so we only need
                                    // to import the merged file as the single canonical entry.
                                    importMergedImageOnly(
                                            mergedPath,
                                            metadata,
                                            tileBaseDir.toFile(),
                                            gui,
                                            project,
                                            handler,
                                            importContext,
                                            reservation);
                                    deleteMergedIntermediates(mergedPath, mergeImages);
                                } else {
                                    // Merge failed. Because skipProjectImport=true kept the
                                    // per-channel pyramids out of the project, the user would
                                    // otherwise see nothing at all in the project tree. Import
                                    // each per-channel file as a fallback so at least the raw
                                    // channels are usable; mark the failure in the log so the
                                    // next diagnosis pass can chase down why the merge returned
                                    // null (bad pixel dims, corrupted pyramid, lost file,
                                    // ChannelMerger skipped due to <2 sources, etc.).
                                    logger.warn(
                                            "Multichannel merge returned null for {} -- falling back to importing {} per-channel file(s)",
                                            annotationName,
                                            mergeImages.size());
                                    importPerChannelFallback(
                                            mergeImages,
                                            mergeIds,
                                            metadata,
                                            tileBaseDir.toFile(),
                                            gui,
                                            project,
                                            handler,
                                            importContext,
                                            reservation);
                                }
                            } catch (Exception mergeEx) {
                                logger.error(
                                        "Multichannel merge failed for {}: {} -- falling back to per-channel import",
                                        annotationName,
                                        mergeEx.getMessage(),
                                        mergeEx);
                                importPerChannelFallback(
                                        mergeImages,
                                        mergeIds,
                                        metadata,
                                        tileBaseDir.toFile(),
                                        gui,
                                        project,
                                        handler,
                                        importContext,
                                        reservation);
                            }
                        } else {
                            logger.debug(
                                    "No channels to merge for {} (all split out or none stitched successfully)",
                                    annotationName);
                        }

                        // The derived outputs have been stitching on the channels' pool since the
                        // channels left it free; each was imported as it finished. The job is not
                        // done, and its unfilled reservations are not dropped, until they all are.
                        List<String> derivedImages = awaitDerived(batch, status, annotationName);
                        if (!derivedDirs.isEmpty()) {
                            logger.info(
                                    "Derived outputs for {}: {} of {} stitched ({})",
                                    annotationName,
                                    derivedImages.size(),
                                    derivedDirs.size(),
                                    derivedImages);
                        }

                        String unstitched = unstitchedText(
                                "channel",
                                acquiredChannelIds,
                                channelResults,
                                derivedDirs.size(),
                                derivedImages.size());
                        if (unstitched != null) {
                            throw new IOException(unstitched);
                        }
                        if (reservation != null) {
                            reservation.dropUnfilled("channel job finished");
                        }
                        if (blockingDialog != null) {
                            blockingDialog.completeOperation(operationId);
                        }
                        if (dualProgressDialog != null) {
                            dualProgressDialog.completeStitchingOperation(operationId);
                        }
                    } catch (Exception e) {
                        logger.error("Channel stitching failed for {}", annotationName, e);
                        awaitDerivedAfterFailure(batchRef[0], annotationName);
                        if (reservation != null) {
                            reservation.failUnfilled(e.getMessage());
                        }
                        if (blockingDialog != null) {
                            blockingDialog.failOperation(operationId, e.getMessage());
                        }
                        if (dualProgressDialog != null) {
                            dualProgressDialog.failStitchingOperation(operationId, e.getMessage());
                        }
                        if (blockingDialog == null) {
                            Platform.runLater(() -> UIFunctions.notifyUserOfError(
                                    String.format(
                                            "Channel stitching failed for %s: %s", annotationName, e.getMessage()),
                                    "Stitching Error"));
                        }
                        throw new IllegalStateException(
                                "Channel stitching failed for " + annotationName + ": " + e.getMessage(), e);
                    }
                },
                executor);
    }

    /**
     * Removes the per-channel pyramids a successful merge consumed, and nothing else.
     *
     * <p>The merged file holds every channel, so the per-channel files beside it are duplicates
     * that also look like separate images in the folder. Only the exact paths passed to
     * {@code ChannelMerger.merge} are touched -- never a directory scan, which could empty a sample's
     * SlideImages folder -- and only once the merged output exists
     * and is not empty. Channels the user chose to split out are not in {@code consumed} and are
     * kept. Each file's {@code .stitch-info.txt} goes with it; the merged image has its own record.
     * A file that cannot be deleted is logged and left, never a reason to fail the stitch.
     */
    static void deleteMergedIntermediates(String mergedPath, List<String> consumed) {
        File merged = mergedPath == null ? null : new File(mergedPath);
        boolean mergedPresent =
                merged != null && merged.exists() && (merged.isDirectory() ? hasContent(merged) : merged.length() > 0);
        if (!mergedPresent) {
            logger.warn("Not removing per-channel files: the merged output {} is missing or empty", mergedPath);
            return;
        }
        for (String path : consumed) {
            if (path == null) {
                continue;
            }
            File f = new File(path);
            if (!f.exists() || f.getAbsoluteFile().equals(merged.getAbsoluteFile())) {
                continue;
            }
            boolean removed = f.isDirectory() ? deleteTree(f.toPath()) : f.delete();
            if (removed) {
                logger.info("Removed per-channel intermediate merged into {}: {}", merged.getName(), f.getName());
                String name = f.getName();
                String stem = name.endsWith(".ome.tif")
                        ? name.substring(0, name.length() - ".ome.tif".length())
                        : name.endsWith(".ome.zarr") ? name.substring(0, name.length() - ".ome.zarr".length()) : null;
                if (stem != null) {
                    File record = new File(f.getParentFile(), stem + ".stitch-info.txt");
                    if (record.isFile() && !record.delete()) {
                        logger.warn("Could not remove the stitch record {}", record);
                    }
                }
            } else {
                logger.warn(
                        "Could not remove per-channel intermediate {}; it is a duplicate of a channel in {}",
                        f,
                        merged);
            }
        }
    }

    private static boolean hasContent(File dir) {
        String[] names = dir.list();
        return names != null && names.length > 0;
    }

    /** Deletes a directory tree, children first; false if anything could not be removed. */
    private static boolean deleteTree(Path root) {
        File[] children = root.toFile().listFiles();
        boolean ok = true;
        if (children != null) {
            for (File child : children) {
                ok &= child.isDirectory() ? deleteTree(child.toPath()) : child.delete();
            }
        }
        return root.toFile().delete() && ok;
    }

    // -- Default fluorescence channel colors (packed ARGB) --

    private static final java.util.Map<String, Integer> DEFAULT_CHANNEL_COLORS = java.util.Map.ofEntries(
            // Common fluorescence filter names
            java.util.Map.entry("dapi", packRGB(0, 0, 255)), // Blue
            java.util.Map.entry("fitc", packRGB(0, 255, 0)), // Green
            java.util.Map.entry("gfp", packRGB(0, 255, 0)), // Green
            java.util.Map.entry("tritc", packRGB(255, 0, 0)), // Red
            java.util.Map.entry("cy3", packRGB(255, 165, 0)), // Orange
            java.util.Map.entry("cy5", packRGB(255, 0, 255)), // Magenta
            java.util.Map.entry("cy7", packRGB(128, 0, 128)), // Purple
            java.util.Map.entry("bf", packRGB(255, 255, 255)), // White
            java.util.Map.entry("brightfield", packRGB(255, 255, 255)));

    private static int packRGB(int r, int g, int b) {
        return (255 << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Returns default display colors for a list of channel IDs.
     * Matches by case-insensitive channel name (DAPI->blue, FITC->green, etc.).
     * Unknown channels get {@code null} (source default preserved by the merger).
     */
    private static List<Integer> getDefaultChannelColors(List<String> channelIds) {
        List<Integer> colors = new ArrayList<>();
        for (String id : channelIds) {
            Integer color = DEFAULT_CHANNEL_COLORS.get(id.toLowerCase(Locale.ROOT));
            colors.add(color); // null is fine -- merger falls back to source color
        }
        return colors;
    }

    /**
     * Imports the merged multichannel file into the QuPath project as a single entry.
     * Per-channel intermediate files are NOT imported (callers pass
     * {@code skipProjectImport=true} when invoking the per-channel stitch loop), so
     * there is nothing to remove afterward -- the merged file is the only project
     * entry created by the channel-based path.
     */
    /**
     * Register an automatic pixel->stage affine alignment for a just-imported
     * stitched file, when the source {@link StitchingMetadata} carries a
     * fully-specified stage bounds rectangle (BoundingBox acquisitions).
     *
     * <p>This is the "auto-register on import" path that lets Live Viewer
     * Move-to-centroid / click-to-center work on any BoundingBox output
     * without a manual alignment step. The resulting alignment is keyed by
     * the image's on-disk file name (matching
     * {@code QPProjectFunctions.getActualImageFileName}), which is the same
     * key {@link qupath.ext.qpsc.ui.liveviewer.StageControlPanel} uses when
     * it calls {@link AffineTransformManager#loadSlideAlignment}.
     *
     * <p>No-op when {@code metadata.hasStageBounds()} is false, when the file
     * is missing, or when opening the server for pixel dimensions fails.
     * Errors are logged and swallowed so they never break the import flow.
     */
    public static void autoRegisterBoundsTransformIfAvailable(
            File importedFile, StitchingMetadata metadata, Project<BufferedImage> project) {
        if (metadata == null || !metadata.hasStageBounds()) {
            return;
        }
        if (project == null || importedFile == null || !importedFile.exists()) {
            return;
        }
        try {
            int widthPx;
            int heightPx;
            double pixelSizeUm;
            // Prefer reading pixel dimensions from the actual stitched file so
            // the transform reflects any rounding the tile grid introduced.
            try (qupath.lib.images.servers.ImageServer<java.awt.image.BufferedImage> server =
                    qupath.lib.images.servers.ImageServers.buildServer(importedFile.toURI())) {
                widthPx = server.getWidth();
                heightPx = server.getHeight();
                pixelSizeUm = server.getPixelCalibration().getAveragedPixelSizeMicrons();
            }
            // The stage bounds from metadata are the ANNOTATION bounds. The
            // stitched image extends beyond them on both sides, but NOT
            // symmetrically:
            //   - TOP/LEFT extension is ALWAYS exactly half a camera FOV.
            //     TilingUtilities.processBoundingBoxTilingRequest centers the
            //     first tile on the annotation's top-left corner, so the
            //     image's top-left corner sits exactly half a FOV before the
            //     annotation's top-left.
            //   - BOTTOM/RIGHT extension is whatever the tile grid resolves
            //     to: ceil(width / xStep) (+1 for exact divisions) rows /
            //     columns, with each tile's frame extending one full FOV from
            //     its center. For non-exact fits the bottom/right side gets
            //     MORE than half a FOV. Bounded-acquisition output confirms it (the
            //     annotation is offset half a FOV from the image's geometric center
            //     in Y but not X, producing a half-FOV Y error in Move-to-Centroid).
            //
            // Preferred path: anchor TOP/LEFT at exactly half FOV (which we
            // can do when metadata.fovXUm/fovYUm are known) and derive
            // BOTTOM/RIGHT from the actual stitched image extent. Fallback:
            // when FOV is unknown (legacy metadata), average symmetrically;
            // this matches the prior behavior and is byte-identical when the
            // tile grid happens to fit exactly.
            double imageExtentX = widthPx * pixelSizeUm;
            double imageExtentY = heightPx * pixelSizeUm;
            double annotExtentX = metadata.stageBoundsX2Um - metadata.stageBoundsX1Um;
            double annotExtentY = metadata.stageBoundsY2Um - metadata.stageBoundsY1Um;

            double topLeftExtX;
            double topLeftExtY;
            if (metadata.fovXUm != null && metadata.fovYUm != null && metadata.fovXUm > 0 && metadata.fovYUm > 0) {
                topLeftExtX = metadata.fovXUm / 2.0;
                topLeftExtY = metadata.fovYUm / 2.0;
                logger.info(
                        "Anchoring image bounds at top/left = half FOV (fovX={}, fovY={} um); "
                                + "bottom/right derived from imageExtent ({}, {} um) - annotExtent ({}, {} um) - topLeftExt",
                        metadata.fovXUm,
                        metadata.fovYUm,
                        String.format("%.1f", imageExtentX),
                        String.format("%.1f", imageExtentY),
                        String.format("%.1f", annotExtentX),
                        String.format("%.1f", annotExtentY));
            } else {
                topLeftExtX = (imageExtentX - annotExtentX) / 2.0;
                topLeftExtY = (imageExtentY - annotExtentY) / 2.0;
                logger.info(
                        "Camera FOV not in metadata -- falling back to symmetric half-FOV assumption "
                                + "(topLeftExtX={}, topLeftExtY={} um). May be off by tile-grid rounding asymmetry.",
                        String.format("%.1f", topLeftExtX),
                        String.format("%.1f", topLeftExtY));
            }

            // imgX1/Y1 fixed by the tile-grid anchor; imgX2/Y2 derived from
            // the actual stitched image extent so the math stays self-consistent
            // even when bottom/right extension > half FOV.
            double imgX1 = metadata.stageBoundsX1Um - topLeftExtX;
            double imgY1 = metadata.stageBoundsY1Um - topLeftExtY;
            double imgX2 = imgX1 + imageExtentX;
            double imgY2 = imgY1 + imageExtentY;

            double bottomRightExtX = imgX2 - metadata.stageBoundsX2Um;
            double bottomRightExtY = imgY2 - metadata.stageBoundsY2Um;
            logger.info(
                    "Stage bounds adjustment: annotation ({},{}) -> ({},{}), "
                            + "image ({},{}) -> ({},{}) (topLeftExt=({},{}), bottomRightExt=({},{}))",
                    String.format("%.1f", metadata.stageBoundsX1Um),
                    String.format("%.1f", metadata.stageBoundsY1Um),
                    String.format("%.1f", metadata.stageBoundsX2Um),
                    String.format("%.1f", metadata.stageBoundsY2Um),
                    String.format("%.1f", imgX1),
                    String.format("%.1f", imgY1),
                    String.format("%.1f", imgX2),
                    String.format("%.1f", imgY2),
                    String.format("%.1f", topLeftExtX),
                    String.format("%.1f", topLeftExtY),
                    String.format("%.1f", bottomRightExtX),
                    String.format("%.1f", bottomRightExtY));

            // Account for image flips: when the stitched image is displayed
            // flipped (via TransformedServerBuilder), QuPath pixel coordinates
            // are in the flipped space. The alignment must use negative scales
            // and the opposite-corner origin so that pixel (0,0) in the flipped
            // view maps to the correct stage position.
            boolean flipX = metadata.flipX;
            boolean flipY = metadata.flipY;

            double originX = flipX ? imgX2 : imgX1;
            double originY = flipY ? imgY2 : imgY1;
            double scaleX = (flipX ? -1 : 1) * (imgX2 - imgX1) / widthPx;
            double scaleY = (flipY ? -1 : 1) * (imgY2 - imgY1) / heightPx;

            AffineTransform transform = new AffineTransform(scaleX, 0, 0, scaleY, originX, originY);

            logger.info(
                    "Auto-register alignment: flip=({},{}), scale=({},{}), origin=({},{})",
                    flipX,
                    flipY,
                    String.format("%.6f", scaleX),
                    String.format("%.6f", scaleY),
                    String.format("%.1f", originX),
                    String.format("%.1f", originY));

            if (scaleX == 0 || scaleY == 0) {
                logger.warn("Degenerate alignment transform (zero scale), skipping");
                return;
            }
            // Key the alignment by the file name WITHOUT extension. This
            // matches QPProjectFunctions.getActualImageFileName (which calls
            // GeneralTools.stripExtension) and what AlignmentHelper /
            // StageControlPanel use for lookup via loadSlideAlignment.
            String alignmentKey = qupath.lib.common.GeneralTools.stripExtension(importedFile.getName());
            String modality = metadata.modality != null ? metadata.modality : "BoundingBox";
            // Persist the macro-flip frame the transform was built for. Lines above
            // encode metadata.flipX/Y into the transform's origin and scale signs;
            // recording the same booleans on the JSON lets AlignmentHelper bake the
            // matching flip into state.transform on reload, so all downstream callers
            // (SingleTileRefinement, AcquisitionManager, ...) consume unflipped-base
            // pixel coords. Without this, PPM auto-registered alignments load as if
            // unflipped and SingleTileRefinement targets the XY-mirrored stage point.
            // Stamp pixelFrame="sub": this transform is in the sub-image's own pixel frame,
            // not the macro frame.
            // Workflows operating on macro-frame annotations refuse to load this; only the
            // Live Viewer's sub-image Go-To-Centroid path (which renders this sub-image) opts in.
            AffineTransformManager.saveSlideAlignment(
                    project,
                    alignmentKey,
                    modality,
                    transform,
                    null,
                    flipX,
                    flipY,
                    AffineTransformManager.PIXEL_FRAME_SUB,
                    metadata.objective,
                    metadata.detector);
            logger.info(
                    "Auto-registered stage alignment for '{}' (pixelFrame=sub) from BoundingBox metadata "
                            + "(bounds=({},{})->({},{}), image={}x{})",
                    alignmentKey,
                    metadata.stageBoundsX1Um,
                    metadata.stageBoundsY1Um,
                    metadata.stageBoundsX2Um,
                    metadata.stageBoundsY2Um,
                    widthPx,
                    heightPx);

            // Stamp the bounds + stitcher flips directly on the project entry as
            // metadata. This is the SELF-CONTAINED record of where the image lives
            // in stage coordinates: it lives with the entry, survives microscope
            // renames / cross-scope opens / alignment-directory restructures, and
            // lets Live Viewer Move-to-Centroid rebuild the transform on the fly
            // without depending on the alignment-JSON lookup chain (which has
            // the weak link: the cross-scope guard and the derived
            // directory can make loadDerivedAlignment return null for valid bounded
            // acquisitions).
            try {
                ProjectImageEntry<BufferedImage> boundsEntry = project.getImageList().stream()
                        .filter(e -> {
                            try {
                                java.net.URI u = e.getURIs().iterator().hasNext()
                                        ? e.getURIs().iterator().next()
                                        : null;
                                return u != null
                                        && new java.io.File(u).getAbsolutePath().equals(importedFile.getAbsolutePath());
                            } catch (Exception ex) {
                                return false;
                            }
                        })
                        .findFirst()
                        .orElse(null);
                if (boundsEntry != null) {
                    ImageMetadataManager.setBoundingBoxStageBounds(
                            boundsEntry, imgX1, imgY1, imgX2, imgY2, flipX, flipY);
                    project.syncChanges();
                    logger.info(
                            "Stamped bounding-box stage bounds on entry '{}': ({},{}) -> ({},{}) [flip=({},{})]",
                            boundsEntry.getImageName(),
                            String.format("%.1f", imgX1),
                            String.format("%.1f", imgY1),
                            String.format("%.1f", imgX2),
                            String.format("%.1f", imgY2),
                            flipX,
                            flipY);
                } else {
                    logger.debug(
                            "Could not locate project entry for {} to stamp stage bounds metadata",
                            importedFile.getName());
                }
            } catch (Exception entryEx) {
                logger.warn("Failed to stamp bounding-box stage bounds metadata on entry: {}", entryEx.getMessage());
            }
        } catch (Exception e) {
            logger.warn("Failed to auto-register stage alignment for {}: {}", importedFile.getName(), e.getMessage());
        }
    }

    /**
     * Fallback path used when {@link ChannelMerger#merge} returns null or
     * throws: imports each per-channel pyramid as its own project entry so
     * the user still has usable output. The channel-merge path sets
     * {@code skipProjectImport=true} during the stitch loop, so without this
     * fallback a merge failure would leave the user with nothing in the
     * project tree at all -- files on disk, but no entries.
     */
    private static void importPerChannelFallback(
            List<String> stitchedImages,
            List<String> channelKeys,
            StitchingMetadata metadata,
            File tileFolder,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ModalityHandler handler,
            ImportContext importContext,
            ProjectEntryReservation reservation) {
        final boolean pipelinedBatchAcquire = importContext.pipelinedBatchAcquire();
        if (stitchedImages == null || stitchedImages.isEmpty()) {
            return;
        }
        TileProcessingUtilities.runImportOnFxThread(pipelinedBatchAcquire, () -> {
            for (int i = 0; i < stitchedImages.size(); i++) {
                String path = stitchedImages.get(i);
                String key = channelKeys != null && i < channelKeys.size() ? channelKeys.get(i) : null;
                File f = new File(path);
                if (!f.exists()) {
                    logger.warn("Fallback import: file does not exist, skipping: {}", path);
                    continue;
                }
                try {
                    qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage> imported = null;
                    if (reservation != null && reservation.has(key)) {
                        imported = reservation.fill(key, f, handler);
                    } else if (metadata != null) {
                        // Pass false/false for flip flags here -- the stitcher
                        // already baked the flip into the pyramid via
                        // TileConfigurationTxtStrategy.flipStitchingX/Y. Passing
                        // metadata.flipX/Y again applies a second
                        // TransformedServerBuilder flip on import, double-
                        // flipping the channel TIFF relative to the BF
                        // single-pass path (which has always passed false here).
                        // metadata.flipX/Y is still saved by applyImageMetadata
                        // for downstream consumers that need to know the
                        // pyramid's stage-relative orientation.
                        imported = QPProjectFunctions.addImageToProjectWithMetadata(
                                project,
                                f,
                                metadata.parentEntry,
                                metadata.xOffset,
                                metadata.yOffset,
                                false,
                                false,
                                metadata.sampleName,
                                metadata.modality,
                                metadata.objective,
                                metadata.angle,
                                metadata.annotationName,
                                metadata.imageIndex,
                                handler,
                                metadata.detector,
                                metadata.sourceMicroscope,
                                metadata.baseImageOverride);
                    } else {
                        QPProjectFunctions.addImageToProject(f, project, false, false, handler);
                    }
                    // Stamp the acquiring scope so cross-scope sub-image
                    // acquisition can be refused later.
                    if (imported != null) {
                        ImageMetadataManager.setAcquiredOnMicroscope(imported, resolveSourceMicroscope());
                        qupath.ext.qpsc.stitching.StitchInfoSupport.stampEntry(imported, tileFolder);
                        syncProject(project);
                    }
                    // Every per-channel file gets its own alignment keyed by
                    // its own file name, so Move-to-centroid works on any of
                    // them individually (user may open any channel directly).
                    autoRegisterBoundsTransformIfAvailable(f, metadata, project);
                    importContext.record(imported);
                    logger.info("Fallback imported per-channel file: {}", f.getName());
                } catch (Exception e) {
                    logger.error("Fallback import failed for {}: {}", f.getName(), e.getMessage(), e);
                }
            }
            // Refresh the project browser only; a stitch import never opens an image or re-sets
            // the project (the viewer may belong to the next workflow). Suppressed in the
            // pipelined multi-slide acquire pass, where the driver refreshes when the batch
            // settles; the entries are already persisted (addImageToProjectWithMetadata syncs).
            if (!pipelinedBatchAcquire) {
                try {
                    gui.refreshProject();
                } catch (Exception refreshEx) {
                    logger.warn("Failed to refresh project after fallback import: {}", refreshEx.getMessage());
                }
            }
        });
    }

    private static void importMergedImageOnly(
            String mergedPath,
            StitchingMetadata metadata,
            File tileFolder,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ModalityHandler handler,
            ImportContext importContext,
            ProjectEntryReservation reservation) {
        final boolean pipelinedBatchAcquire = importContext.pipelinedBatchAcquire();
        final File mergedFile = new File(mergedPath);

        TileProcessingUtilities.runImportOnFxThread(pipelinedBatchAcquire, () -> {
            try {
                logger.info("Importing merged multichannel file to project: {}", mergedFile.getName());

                qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage> imported = null;
                if (reservation != null && reservation.has(StitchOutputPlanner.MERGED_KEY)) {
                    imported = reservation.fill(StitchOutputPlanner.MERGED_KEY, mergedFile, handler);
                } else if (metadata != null) {
                    // Pass false/false for flip flags -- the per-channel
                    // pyramids were already written with the stitcher's
                    // flipStitchingX/Y baked in, and ChannelMerger preserves
                    // pixel layout. Passing metadata.flipX/Y here ran a
                    // second TransformedServerBuilder flip on the merged
                    // file, rotating multi-channel acquisitions 180 deg
                    // relative to the BF single-pass path on any scope
                    // whose stitcher flags are non-trivial (e.g. OWS3 with
                    // inverted stage polarity). flipX/Y is still applied to
                    // metadata for downstream consumers.
                    imported = QPProjectFunctions.addImageToProjectWithMetadata(
                            project,
                            mergedFile,
                            metadata.parentEntry,
                            metadata.xOffset,
                            metadata.yOffset,
                            false,
                            false,
                            metadata.sampleName,
                            metadata.modality,
                            metadata.objective,
                            metadata.angle,
                            metadata.annotationName,
                            metadata.imageIndex,
                            handler,
                            metadata.detector,
                            metadata.sourceMicroscope,
                            metadata.baseImageOverride);
                } else {
                    QPProjectFunctions.addImageToProject(mergedFile, project, false, false, handler);
                }
                // Stamp the acquiring scope so cross-scope sub-image
                // acquisition can be refused later.
                if (imported != null) {
                    ImageMetadataManager.setAcquiredOnMicroscope(imported, resolveSourceMicroscope());
                    qupath.ext.qpsc.stitching.StitchInfoSupport.stampEntry(imported, tileFolder);
                    syncProject(project);
                }
                logger.info("Merged multichannel file imported to project: {}", mergedFile.getName());

                // Auto-register the pixel->stage alignment from the known
                // BoundingBox acquisition bounds (no-op when metadata lacks
                // bounds, e.g. annotation-based acquisitions). Must happen
                // after addImageToProjectWithMetadata so the merged file is
                // on disk and its pixel dimensions can be read by the server.
                autoRegisterBoundsTransformIfAvailable(mergedFile, metadata, project);

                importContext.record(imported);

                // Refresh the project browser only; a stitch import never opens the merged
                // image or re-sets the project (the viewer may belong to the next workflow).
                // Suppressed in the pipelined multi-slide acquire pass, where the driver
                // refreshes when the batch settles; the entry is already persisted.
                if (!pipelinedBatchAcquire) {
                    gui.refreshProject();
                }
            } catch (Exception e) {
                logger.error(
                        "Failed to import merged multichannel file {}: {}", mergedFile.getName(), e.getMessage(), e);
            }
        });
    }

    /**
     * Processes a single angle directory in isolation to prevent cross-matching issues
     * with the TileConfigurationTxtStrategy contains() logic.
     *
     * <p>Note: despite the "Angle" name, this method is used for any named step
     * directory -- the {@code angleStr} parameter is the subdirectory name and is
     * opaque to the method. The channel-based path calls it with channel ids in
     * place of angle-tick strings.
     *
     * @param projectsFolder The root projects folder path
     * @param sampleName The actual sample folder name (from ProjectInfo)
     */
    private static String processAngleWithIsolation(
            Path tileBaseDir,
            String angleStr,
            String projectsFolder,
            String sampleName,
            String modeWithIndex,
            String regionName,
            String compression,
            double pixelSize,
            int downsampleFactor,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ModalityHandler handler,
            Map<String, Object> stitchParams)
            throws IOException {

        logger.debug("Processing angle {} with directory isolation for region {}", angleStr, regionName);
        logger.debug("Tile base directory: {}", tileBaseDir);
        // The stitching method will look in projects/sample/mode/[regionName/tempDirName]/, which
        // holds only the one directory being processed.
        return runIsolated(
                tileBaseDir,
                angleStr,
                tempDirName -> TileProcessingUtilities.stitchImagesAndUpdateProject(
                        projectsFolder,
                        sampleName,
                        modeWithIndex,
                        regionName + File.separator + tempDirName,
                        angleStr,
                        gui,
                        project,
                        compression,
                        pixelSize,
                        downsampleFactor,
                        handler,
                        stitchParams));
    }

    /** A stitch of one folder moved into {@code tileBaseDir/<tempDirName>/}. */
    @FunctionalInterface
    interface IsolatedStitch {
        String stitch(String tempDirName) throws IOException;
    }

    /**
     * Moves {@code tileBaseDir/<angleStr>} into a fresh {@code _temp_<angleStr>_<uuid>} folder,
     * runs {@code body} on it, and always moves it back and removes the temp folder, on success,
     * failure or interruption. The UUID keeps concurrent isolations of different folders apart;
     * callers never isolate the same folder twice at once (see {@link #findDerivedDirectories}).
     *
     * @return what {@code body} returned, or null when the folder does not exist
     */
    static String runIsolated(Path tileBaseDir, String angleStr, IsolatedStitch body) throws IOException {
        Path angleDir = tileBaseDir.resolve(angleStr);
        if (!Files.exists(angleDir)) {
            logger.warn("Angle directory does not exist: {}", angleDir);
            return null;
        }

        // Create a temporary isolation directory. UUID suffix guarantees two
        // parallel isolations cannot collide on the same path even when they
        // share an angle prefix or when an earlier attempt left an orphan
        // _temp_* directory on disk. Truncate the UUID to keep the path
        // short on Windows (260-char path limit) while still giving us
        // ~10^9 collision space.
        String uuidSuffix =
                java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String tempDirName = "_temp_" + angleStr.replace("-", "neg").replace(".", "_") + "_" + uuidSuffix;
        Path tempIsolationDir = tileBaseDir.resolve(tempDirName);
        Path tempAngleDir = tempIsolationDir.resolve(angleStr);

        logger.debug("Temporary isolation directory: {}", tempIsolationDir);
        logger.debug("Target angle directory: {}", angleDir);

        try {
            // Create temporary structure and move angle directory
            Files.createDirectories(tempIsolationDir);
            logger.debug("Created temporary isolation directory: {}", tempIsolationDir);

            // Move the target angle directory to isolation
            Files.move(angleDir, tempAngleDir);
            logger.debug("Moved {} to isolation: {}", angleDir, tempAngleDir);

            String outPath = body.stitch(tempDirName);

            logger.info("Isolation processing completed for angle {}, output: {}", angleStr, outPath);
            logger.debug("Final stitched file path: {}", outPath);
            return outPath;

        } finally {
            // Always restore the directory structure.
            // On Windows, BioFormats readers / TIFF writers may still hold file handles
            // briefly after close, causing AccessDeniedException on Files.move.
            // Retry with exponential backoff (200ms, 400ms, 800ms, 1600ms, 3200ms);
            // if move-back still fails, fall back to a recursive copy so the
            // original angle directory is always restored -- without that
            // fallback, a stranded _temp_<angle>_<hash> directory leaves the
            // tiles unreachable for any future re-stitch.
            logger.debug("Starting cleanup - restoring directory structure for angle {}", angleStr);
            try {
                if (Files.exists(tempAngleDir)) {
                    logger.debug("Restoring directory from {} to {}", tempAngleDir, angleDir);
                    boolean fastMove =
                            MinorFunctions.moveDirectoryWithRetryAndCopyFallback(tempAngleDir, angleDir, 5, 200);
                    if (fastMove) {
                        logger.debug("Successfully restored {} from isolation", angleStr);
                    } else {
                        logger.warn(
                                "Move-back exhausted retries for angle {}; restored via copy fallback. "
                                        + "Tiles are at {}.",
                                angleStr,
                                angleDir);
                    }
                } else {
                    logger.warn("Temporary angle directory no longer exists: {}", tempAngleDir);
                }
                if (Files.exists(tempIsolationDir)) {
                    logger.debug("Cleaning up temporary isolation directory: {}", tempIsolationDir);
                    MinorFunctions.deleteWithRetry(tempIsolationDir, 5, 200);
                    logger.debug("Successfully cleaned up temporary isolation directory");
                } else {
                    logger.warn("Temporary isolation directory no longer exists: {}", tempIsolationDir);
                }
                logger.debug("Directory structure restoration completed for angle {}", angleStr);
            } catch (IOException e) {
                logger.error(
                        "Failed to restore directory structure after isolation for angle {}: {}",
                        angleStr,
                        e.getMessage(),
                        e);
                logger.error(
                        "Current state - tempAngleDir exists: {}, tempIsolationDir exists: {}, originalAngleDir exists: {}",
                        Files.exists(tempAngleDir),
                        Files.exists(tempIsolationDir),
                        Files.exists(angleDir));
            }
        }
    }

    /**
     * The modality's derived-output folders beside the targets, found before any target is
     * moved into isolation.
     *
     * <p>The Python acquisition side writes outputs it computed per tile into folders of their
     * own (PPM {@code 7.0.biref} / {@code 7.0.sum}, LC-PolScope {@code retardance},
     * {@code orientation}, {@code orientation_color}); the suffixes come from
     * {@link ModalityHandler#getPostProcessingDirectorySuffixes()}. For each suffix, in order, every
     * folder whose name ends with it: the folder named exactly the suffix first, then the others by
     * name. So an LC-PolScope run with drift correction stitches {@code retardance} and
     * {@code driftcorr_retardance} side by side, each its own target with its own output name and
     * project entry. A target folder, an isolation folder ({@code _temp_*}) or a folder already
     * taken by an earlier suffix is never returned, so no folder is isolated by two stitches at once.
     *
     * @param handler the modality handler providing the suffixes
     * @param tileBaseDir folder holding the target and derived folders
     * @param targets the angle or channel folders stitched alongside
     * @return folder names, in suffix order
     */
    static List<String> findDerivedDirectories(ModalityHandler handler, Path tileBaseDir, List<String> targets) {
        List<String> suffixes = handler == null ? List.of() : handler.getPostProcessingDirectorySuffixes();
        if (suffixes.isEmpty()) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        try (var dirs = Files.list(tileBaseDir)) {
            dirs.filter(Files::isDirectory)
                    .map(d -> d.getFileName().toString())
                    .filter(n -> !n.startsWith("_temp_") && !targets.contains(n))
                    .sorted()
                    .forEach(names::add);
        } catch (IOException e) {
            logger.warn("Could not scan {} for derived outputs: {}", tileBaseDir, e.getMessage());
            return List.of();
        }
        List<String> found = new ArrayList<>();
        for (String suffix : suffixes) {
            String label = suffix.startsWith(".") ? suffix.substring(1) : suffix;
            List<String> matches = names.stream()
                    .filter(n -> n.endsWith(suffix) && !found.contains(n))
                    .sorted(java.util.Comparator.comparing((String n) -> !n.equals(suffix))
                            .thenComparing(java.util.Comparator.naturalOrder()))
                    .toList();
            if (matches.isEmpty()) {
                logger.info("No {} directory found in {}", label, tileBaseDir);
                continue;
            }
            for (String match : matches) {
                found.add(match);
                try (var files = Files.list(tileBaseDir.resolve(match))) {
                    logger.info("Found {} directory: {} ({} files)", label, match, files.count());
                } catch (IOException e) {
                    logger.info("Found {} directory: {} (could not list it: {})", label, match, e.getMessage());
                }
            }
        }
        return found;
    }

    /**
     * The stitch parameters for a derived output.
     *
     * <p>The channel path stitches its per-channel pyramids with skipProjectImport, so that only
     * the merged file becomes an entry. The derived outputs are results in their own right and
     * must be imported: with the flag inherited, an LC-PolScope run would add its five-state merge
     * to the project and leave retardance and orientation on disk only. The registration mode is
     * attached per stitch by the pool: derived outputs share the targets' grid, and left at
     * nominal they would be misregistered against the very targets they were computed from.
     */
    private static Map<String, Object> derivedStitchParams(Map<String, Object> stitchParams) {
        Map<String, Object> copy = stitchParams == null ? new HashMap<>() : new HashMap<>(stitchParams);
        copy.remove("skipProjectImport");
        return copy;
    }

    /** Stitch and import one derived output, converting any failure into a null result. */
    private static String stitchDerivedOne(
            String dir,
            int position,
            int total,
            Map<String, Object> stitchParams,
            Path tileBaseDir,
            String projectsFolder,
            String sampleName,
            String modeWithIndex,
            String regionName,
            String compression,
            double pixelSize,
            int downsampleFactor,
            QuPathGUI gui,
            Project<BufferedImage> project,
            ModalityHandler handler) {
        logger.info("Stitching derived output {} ({}/{}) for {}", dir, position, total, regionName);
        try {
            String outPath = processAngleWithIsolation(
                    tileBaseDir,
                    dir,
                    projectsFolder,
                    sampleName,
                    modeWithIndex,
                    regionName,
                    compression,
                    pixelSize,
                    downsampleFactor,
                    gui,
                    project,
                    handler,
                    stitchParams);
            if (outPath != null) {
                logger.info("Successfully processed derived output {} - output: {}", dir, outPath);
            } else {
                logger.error("Derived output {} processing returned null output path", dir);
            }
            return outPath;
        } catch (Exception e) {
            logger.error("Failed to stitch derived output {} for {}: {}", dir, regionName, e.getMessage(), e);
            return null;
        }
    }

    /**
     * After a job failed, releases its derived outputs if they were held and waits for them, so
     * the job does not report failure (and the next job start) while they write and import.
     */
    private static void awaitDerivedAfterFailure(StitchingRegistration.Batch batch, String regionName) {
        if (batch == null) {
            return;
        }
        batch.releaseExtras();
        if (batch.extras().isDone()) {
            return;
        }
        logger.info("Waiting for derived outputs of {} still stitching before reporting the failure", regionName);
        batch.extras().join();
    }

    /**
     * Convert a single .ome.zarr directory to .ome.tif alongside it.
     * Does NOT modify the project or delete the ZARR.
     *
     * <p>Public so "Make Project Portable" can convert ZARR-backed entries that
     * never had a background conversion run (e.g. images produced by re-stitch
     * recovery in OME_ZARR mode). Idempotent: returns {@code true} immediately
     * if the sibling .ome.tif already exists.
     *
     * @return true if the TIFF was written successfully
     */
    public static boolean convertSingleZarrToTiff(String zarrPath, String compression) {
        Path zarr = Path.of(zarrPath);
        if (!Files.isDirectory(zarr)) {
            logger.warn("ZARR path is not a directory, skipping: {}", zarrPath);
            return false;
        }

        String tiffPathStr = zarrPath.replaceAll("\\.ome\\.zarr$", ".ome.tif");
        Path tiff = Path.of(tiffPathStr);

        // Skip if TIFF already exists (idempotent)
        if (Files.exists(tiff)) {
            logger.info("TIFF already exists, skipping conversion: {}", tiff.getFileName());
            return true;
        }

        logger.info("Converting ZARR -> TIFF: {}", zarr.getFileName());
        long start = System.currentTimeMillis();

        try {
            var server = qupath.lib.images.servers.ImageServers.buildServer(zarr.toUri());
            try {
                String baseName = zarr.getFileName().toString().replace(".ome.zarr", "");
                String result = PyramidImageWriter.write(
                        server,
                        zarr.getParent().toString(),
                        baseName,
                        compression,
                        1.0,
                        StitchingConfig.OutputFormat.OME_TIFF);

                if (result == null) {
                    logger.error("PyramidImageWriter returned null for {}", zarr.getFileName());
                    return false;
                }
            } finally {
                server.close();
            }

            long elapsed = (System.currentTimeMillis() - start) / 1000;
            long sizeMB = Files.size(tiff) / (1024 * 1024);
            logger.info(
                    "  Converted {} -> {} ({} MB, {}m {}s)",
                    zarr.getFileName(),
                    tiff.getFileName(),
                    sizeMB,
                    elapsed / 60,
                    elapsed % 60);
            return true;

        } catch (Exception e) {
            logger.error("Failed to convert {} to TIFF: {}", zarr.getFileName(), e.getMessage(), e);
            // Clean up partial TIFF if it exists
            try {
                if (Files.exists(tiff)) Files.delete(tiff);
            } catch (IOException ignored) {
            }
            return false;
        }
    }
}
