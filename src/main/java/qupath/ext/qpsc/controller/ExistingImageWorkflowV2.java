package qupath.ext.qpsc.controller;

import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.QPScopeChecks;
import qupath.ext.qpsc.acquisition.CancellationToken;
import qupath.ext.qpsc.acquisition.StageLimitCheck;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.controller.workflow.*;
import qupath.ext.qpsc.controller.workflow.TileCleanupHelper;
import qupath.ext.qpsc.geometry.AnnotationPreservationService;
import qupath.ext.qpsc.geometry.CrossScopeTransformBuilder;
import qupath.ext.qpsc.geometry.FlipResolver;
import qupath.ext.qpsc.geometry.GreenBoxDetector;
import qupath.ext.qpsc.geometry.HolderTiltRegistry;
import qupath.ext.qpsc.geometry.ImageFlipHelper;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.ext.qpsc.preferences.PersistentPreferences;
import qupath.ext.qpsc.preferences.QPPreferenceDialog;
import qupath.ext.qpsc.project.QPProjectFunctions;
import qupath.ext.qpsc.service.microscope.MicroscopeController;
import qupath.ext.qpsc.service.notification.NotificationEvent;
import qupath.ext.qpsc.service.notification.NotificationPriority;
import qupath.ext.qpsc.service.notification.NotificationService;
import qupath.ext.qpsc.ui.*;
import qupath.ext.qpsc.ui.UserErrors;
import qupath.ext.qpsc.ui.acquisition.AnnotationAcquisitionDialog;
import qupath.ext.qpsc.ui.acquisition.ExistingImageAcquisitionController;
import qupath.ext.qpsc.ui.acquisition.ExistingImageAcquisitionController.ExistingImageAcquisitionConfig;
import qupath.ext.qpsc.ui.acquisition.ExistingImageAcquisitionController.RefinementChoice;
import qupath.ext.qpsc.ui.alignment.AlignmentSelectionController;
import qupath.ext.qpsc.ui.alignment.RefinementSelectionController;
import qupath.ext.qpsc.ui.components.WorkflowDialogs;
import qupath.ext.qpsc.utilities.*;
import qupath.fx.dialogs.Dialogs;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

/**
 * ExistingImageWorkflowV2 - Existing Image acquisition workflow.
 *
 * <p>This workflow uses the {@link ExistingImageAcquisitionController} consolidated
 * dialog to gather all configuration in a single step, then routes to appropriate
 * sub-workflows based on user selections.
 *
 * <p>Key features:
 * <ul>
 *   <li>Single consolidated dialog for all configuration</li>
 *   <li>Confidence-based alignment recommendations</li>
 *   <li>Refinement options presented upfront</li>
 *   <li>Green box detection parameters editable in advanced section</li>
 * </ul>
 *
 * <p>Workflow stages:
 * <ol>
 *   <li>Validate prerequisites</li>
 *   <li>Show consolidated dialog</li>
 *   <li>Check for slide-specific alignment (may skip to acquisition)</li>
 *   <li>Route sub-workflow (existing alignment path or manual alignment)</li>
 *   <li>Handle refinement if selected</li>
 *   <li>Perform acquisition</li>
 *   <li>Wait for stitching completion</li>
 * </ol>
 */
public class ExistingImageWorkflowV2 {
    private static final Logger logger = LoggerFactory.getLogger(ExistingImageWorkflowV2.class);

    /**
     * Starts the workflow (fire-and-forget). The menu entry point; the returned
     * future is ignored.
     */
    public static void start() {
        new WorkflowOrchestrator(Mode.FULL, null, null, null, false).execute();
    }

    /**
     * Starts the workflow and returns a future that completes when the run has
     * fully settled (acquisition + stitching finished, canceled, or errored).
     *
     * <p>Intended for orchestrators that drive the single-slide workflow across
     * several entries in turn (e.g. the multi-slide batch pass): await this future
     * before advancing to the next slide instead of shepherding the user manually.
     *
     * <p>The future NEVER completes exceptionally -- errors are surfaced to the
     * user inside the workflow (dialog + notification via {@code handleError}) and
     * then reported to the caller as a {@code null} result. Completion semantics:
     * <ul>
     *   <li>non-null {@link WorkflowState} -- a real acquisition ran to completion
     *       (the success beep / ACQUISITION_COMPLETE notification fired);</li>
     *   <li>{@code null} -- the run short-circuited (a validation gate, an empty
     *       ROI/annotation set, user cancel, or a handled error). The orchestrator
     *       should treat this slot as "not acquired" and move on.</li>
     * </ul>
     * The future always completes on the JavaFX thread's continuation of the chain.
     */
    public static CompletableFuture<WorkflowState> startAsync() {
        return startAsync(false);
    }

    /**
     * Full single-slide run, with control over whether a saved per-slide alignment is
     * trusted. Pass {@code forceFreshAlignment = true} from the multi-slide batch so a
     * slide's position is re-derived for its current mount instead of reusing a prior
     * alignment (e.g. a standard single-slide layout) that is meaningless in the holder.
     *
     * @param forceFreshAlignment when true, ignore any saved per-slide alignment and
     *     re-derive this slide's position from scratch
     */
    public static CompletableFuture<WorkflowState> startAsync(boolean forceFreshAlignment) {
        return startAsync(forceFreshAlignment, null, null, null);
    }

    /**
     * Full single-slide run with an optional holder slot-center hint. The multi-slide
     * batch passes the slot's absolute stage center so the fresh manual alignment can
     * auto-move the stage near the tissue on tile selection (see
     * {@code WorkflowState.slotCenterStageXY}).
     *
     * @param forceFreshAlignment when true, ignore any saved per-slide alignment
     * @param slotCenterStageXY absolute stage (X, Y) center (um) of this slide's holder
     *     slot, or {@code null} (no auto-move hint)
     * @param neighborSlotCenterStageXY center of the nearest other slot of the holder, or
     *     {@code null}; see {@code WorkflowState.neighborSlotCenterStageXY}
     * @param cancellationToken optional batch-level cancel signal (multi-slide Abort All),
     *     or {@code null} in the single-slide menu path
     */
    public static CompletableFuture<WorkflowState> startAsync(
            boolean forceFreshAlignment,
            double[] slotCenterStageXY,
            double[] neighborSlotCenterStageXY,
            CancellationToken cancellationToken) {
        WorkflowOrchestrator o = new WorkflowOrchestrator(Mode.FULL, null, null, null, forceFreshAlignment);
        o.state.slotCenterStageXY = slotCenterStageXY;
        o.state.neighborSlotCenterStageXY = neighborSlotCenterStageXY;
        o.state.cancellationToken = cancellationToken;
        return o.execute();
    }

    /**
     * Captured product of a setup-only run: everything the unattended acquire pass
     * needs to replay this slide without any dialogs. The alignment itself is NOT
     * carried here -- it is persisted to a per-slide alignment JSON during the setup
     * run (by the manual / existing alignment paths) and re-read fresh from disk on
     * the acquire pass, so there are no stale in-memory {@code PathObject} or transform
     * references across the entry reopen.
     *
     * @param config the acquisition config the operator chose during setup
     * @param selectedAnnotationClasses the annotation classes chosen during setup
     * @param focusZ the focused stage Z (um) captured after setup refinement, or
     *     {@code null} if setup ran no refinement (the acquire pass then falls back to
     *     the current stage Z). Used to seed the acquire pass's first-annotation AF.
     */
    public record SetupResult(
            ExistingImageAcquisitionConfig config,
            List<String> selectedAnnotationClasses,
            Double focusZ,
            java.time.Instant setupAt) {}

    /**
     * Runs the interactive setup half of the workflow -- alignment (manual / existing,
     * which persists a per-slide alignment JSON) plus optional refinement and annotation
     * confirmation -- but STOPS before acquisition. Intended as pass 1 of the two-pass
     * multi-slide batch: the operator confirms alignment/tissue on every slide, nothing
     * is acquired.
     *
     * <p>Normally re-derives alignment fresh ({@code forceFreshAlignment=true}): a slide's
     * position in the holder is independent of any prior alignment (e.g. from a standard
     * single-slide layout), so the setup pass must not trust a saved per-slide JSON. The
     * fresh alignment overwrites that JSON, which the acquire pass then replays. Pass
     * {@code forceFreshAlignment=false} ONLY from the multi-slide batch's TEST-ONLY
     * alignment-reuse escape hatch, where the operator has asserted the holder is untouched
     * and a saved per-slide JSON should be reused instead of re-derived.
     *
     * @param forceFreshAlignment when true, ignore any saved per-slide alignment and
     *     re-derive; when false, reuse a saved per-slide JSON if one exists for this mount
     *     (slots without a valid saved alignment still fall back to fresh alignment)
     * @param neighborSlotCenterStageXY center of the nearest other slot of the holder, or
     *     {@code null}; see {@code WorkflowState.neighborSlotCenterStageXY}
     * @param cancellationToken optional batch-level cancel signal (multi-slide Abort All),
     *     or {@code null}
     * @return a future completing with the captured {@link SetupResult} on success, or
     *     {@code null} on cancel / short-circuit / handled error. Never exceptional.
     */
    public static CompletableFuture<SetupResult> startSetupAsync(
            double[] slotCenterStageXY,
            double[] neighborSlotCenterStageXY,
            boolean forceFreshAlignment,
            CancellationToken cancellationToken) {
        WorkflowOrchestrator o = new WorkflowOrchestrator(Mode.SETUP_ONLY, null, null, null, forceFreshAlignment);
        o.state.slotCenterStageXY = slotCenterStageXY;
        o.state.neighborSlotCenterStageXY = neighborSlotCenterStageXY;
        o.state.cancellationToken = cancellationToken;
        return o.execute().thenApply(st -> {
            if (st == null || o.capturedConfig == null) {
                return null;
            }
            return new SetupResult(
                    o.capturedConfig, o.state.selectedAnnotationClasses, o.capturedFocusZ, java.time.Instant.now());
        });
    }

    /**
     * The two futures a pipelined acquire slot exposes to the multi-slide driver:
     *
     * @param acquisitionComplete resolves when the acquisition (stage work) for this slot has
     *     finished -- non-null {@link WorkflowState} on a real acquisition, {@code null} on
     *     short-circuit / handled error. The driver advances to the NEXT slot on this future,
     *     so in pipelined mode it resolves while this slot is still stitching. Never exceptional.
     * @param stitchingComplete resolves when this slot's stitching + project imports (and
     *     success-path tile cleanup) have fully settled. The driver collects this into a
     *     batch-scoped list and awaits all of them before the batch summary. Never exceptional
     *     (a stitch failure still settles it, logged), so the batch tail cannot hang.
     */
    public record AcquireHandle(
            CompletableFuture<WorkflowState> acquisitionComplete, CompletableFuture<Void> stitchingComplete) {}

    /**
     * Runs the unattended acquire half of the workflow for a slide that was already set
     * up (pass 2 of the two-pass batch). Replays the captured config with refinement
     * forced to NONE, so {@code checkExistingSlideAlignment} finds the per-slide JSON
     * persisted during setup and routes through the dialog-free
     * {@code processSlideSpecificAlignment} path, then acquires. Annotations are re-read
     * from the freshly opened hierarchy -- no in-memory hand-off from setup.
     *
     * @param setup the product of {@link #startSetupAsync} for this slide's entry
     * @param cancellationToken optional batch-level cancel signal (multi-slide Abort All),
     *     or {@code null}
     * @param pipelined when true, run the ACQUIRE pass in pipelined mode: the returned
     *     {@link AcquireHandle#acquisitionComplete} resolves at acquisition-complete (before
     *     stitching) so the driver can start the next slot while this one stitches, and the
     *     stitched-image import suppresses its viewer side effects. When false, the acquire
     *     pass behaves as a normal single-slide run (acquisitionComplete resolves only after
     *     stitching + imports finish); this preserves the pre-pipelining behavior.
     * @return an {@link AcquireHandle} carrying the acquisition-complete and stitch-complete
     *     futures. Both complete normally (never exceptionally).
     */
    public static AcquireHandle startAcquireAsync(
            SetupResult setup, CancellationToken cancellationToken, boolean pipelined) {
        if (setup == null || setup.config() == null) {
            return new AcquireHandle(CompletableFuture.completedFuture(null), CompletableFuture.completedFuture(null));
        }
        // forceFreshAlignment = false: the acquire pass MUST use the per-slide JSON the
        // setup pass just re-derived for this mount (via processSlideSpecificAlignment).
        WorkflowOrchestrator o = new WorkflowOrchestrator(
                Mode.ACQUIRE_ONLY, setup.config(), setup.selectedAnnotationClasses(), setup.focusZ(), false);
        o.presetSetupAt = setup.setupAt();
        o.state.cancellationToken = cancellationToken;
        o.state.pipelinedBatchAcquire = pipelined;
        // ACQUIRE_ONLY is reached only from the multi-slide driver, pipelined or one
        // slide at a time, so this is exactly the batch case.
        o.state.batchAcquire = true;
        CompletableFuture<WorkflowState> acquisitionComplete = o.execute();
        return new AcquireHandle(acquisitionComplete, o.stitchingSettled);
    }

    /** Execution mode for {@link WorkflowOrchestrator}. */
    private enum Mode {
        /** Interactive dialogs + acquisition (the normal single-slide run). */
        FULL,
        /** Interactive dialogs through alignment/refinement, but stop before acquisition. */
        SETUP_ONLY,
        /** No dialogs: replay a captured config, refinement forced NONE, then acquire. */
        ACQUIRE_ONLY
    }

    /**
     * Internal orchestrator class that manages the workflow execution.
     */
    /**
     * The completion toast: how many images the run added to which project, and the
     * first few names, so the operator can find them in the project browser without the
     * workflow opening any of them.
     */
    static String importedSummary(List<String> addedNames, String projectName) {
        if (addedNames == null || addedNames.isEmpty()) {
            return "All acquisitions have completed successfully.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(addedNames.size())
                .append(addedNames.size() == 1 ? " image" : " images")
                .append(" added to ")
                .append(projectName != null && !projectName.isBlank() ? "project " + projectName : "the project");
        sb.append(": ");
        int shown = Math.min(3, addedNames.size());
        sb.append(String.join(", ", addedNames.subList(0, shown)));
        if (addedNames.size() > shown) {
            sb.append(" and ").append(addedNames.size() - shown).append(" more");
        }
        sb.append(". Open them from the project browser.");
        return sb.toString();
    }

    private static class WorkflowOrchestrator {
        private final QuPathGUI gui;
        private final WorkflowState state;
        private final Mode mode;
        /** Non-null only in ACQUIRE_ONLY: the config to replay instead of showing dialogs. */
        private final ExistingImageAcquisitionConfig presetConfig;
        /** Annotation classes to re-read in ACQUIRE_ONLY (from the setup pass). */
        private final List<String> presetClasses;
        /** Focused Z (um) captured during setup, to seed the ACQUIRE_ONLY first-annotation AF. */
        private final Double presetSeedZ;
        /** When the set-up pass ran; a focus an alignment check saved after it is newer than presetSeedZ. */
        private java.time.Instant presetSetupAt;
        /** Captured in SETUP_ONLY when initializeFromConfig runs, for the acquire pass to replay. */
        private ExistingImageAcquisitionConfig capturedConfig;
        /** Captured in SETUP_ONLY at the terminal when refinement ran, to seed the acquire pass. */
        private Double capturedFocusZ;

        /**
         * True when THIS run armed the safe-Z clearance monitor and must therefore report it.
         * False inside a multi-slide batch, where the batch armed it first and reports once
         * across all slides rather than once per slot.
         */
        private boolean ownsClearanceMonitor = false;

        /**
         * Completes when THIS slot's stitching + project imports (and success-path tile
         * cleanup) have fully settled. In the pipelined ACQUIRE pass the driver-advancing
         * future ({@link #execute()} result) resolves earlier -- at acquisition-complete --
         * so the multi-slide batch tail collects this future to await every slot's stitching
         * before declaring the batch done. Always completes normally (never exceptionally);
         * a stitch failure still settles it (logged) so the batch tail cannot hang. In
         * non-pipelined / SETUP_ONLY / short-circuit / error paths it is completed by
         * {@code finishChain} at the same point the run settles.
         */
        private final CompletableFuture<Void> stitchingSettled = new CompletableFuture<>();

        /**
         * When true, do NOT trust any saved per-slide alignment for this slide -- re-derive
         * its position from scratch. Set by the multi-slide batch, where a slide's position
         * depends on its current mount (which slot, orientation) and a prior alignment (e.g.
         * from a standard single-slide layout) is meaningless for the holder. Per the batch
         * design, Tier-2 per-slide alignment must be re-derived every run, never reused.
         */
        private final boolean forceFreshAlignment;

        /** This run's id in the {@link WorkflowRegistry}; 0 until activated. */
        private long registryId;

        WorkflowOrchestrator(
                Mode mode,
                ExistingImageAcquisitionConfig presetConfig,
                List<String> presetClasses,
                Double presetSeedZ,
                boolean forceFreshAlignment) {
            this.gui = QuPathGUI.getInstance();
            this.state = new WorkflowState();
            this.mode = mode;
            this.presetConfig = presetConfig;
            this.presetClasses = presetClasses;
            this.presetSeedZ = presetSeedZ;
            this.forceFreshAlignment = forceFreshAlignment;
        }

        /**
         * Executes the complete workflow.
         *
         * @return a future that completes when the run has fully settled; non-null
         *     {@link WorkflowState} on a real acquisition, {@code null} on any
         *     short-circuit (validation gate, cancel, or handled error). Never
         *     completes exceptionally -- see {@link #startAsync()}.
         */
        public CompletableFuture<WorkflowState> execute() {
            CompletableFuture<WorkflowState> done = new CompletableFuture<>();

            // A second start while the dialog is up raises that dialog; it does not take the
            // active-workflow slot from the run that owns it.
            if (ExistingImageAcquisitionController.isDialogOpen()) {
                ExistingImageAcquisitionController.bringOpenDialogToFront();
                done.complete(null);
                return done;
            }

            // Watch this run's focus positions against the insert's declared retraction point.
            // beginIfIdle defers to a multi-slide batch that is already watching, so a batch
            // reports once across all its slides instead of once per slot.
            try {
                var clearanceCfg =
                        MicroscopeConfigManager.getInstance(QPPreferenceDialog.getMicroscopeConfigFileProperty());
                String insertId = PersistentPreferences.getStageMapInsert();
                String activeModality =
                        qupath.ext.qpsc.state.ModalityState.getInstance().getModality();
                ownsClearanceMonitor = qupath.ext.qpsc.focus.SafeZClearanceMonitor.beginIfIdle(
                        clearanceCfg.getSafeZUm(insertId, activeModality), insertId + " / " + activeModality);
            } catch (Exception e) {
                logger.debug("Safe-Z clearance monitor not armed: {}", e.getMessage());
            }

            // Step 1: Validate prerequisites
            if (!validatePrerequisites()) {
                done.complete(null);
                return done;
            }

            // Step 1.0: claim the active-workflow slot. A run that is only stitching gives it
            // up to this one; a run that is acquiring was refused in validatePrerequisites.
            WorkflowRegistry.Activation activation =
                    WorkflowRegistry.get().tryActivate("existing-image", openEntryNameForLog());
            if (!activation.activated()) {
                Platform.runLater(() -> UserErrors.show(logger, "Acquisition running", activation.refusal()));
                done.complete(null);
                return done;
            }
            registryId = activation.id();

            // Step 1a: If the open entry's source_microscope disagrees with the
            // active microscope, surface that before any further setup runs.
            // The user can fix the tag in-place (treat as native) or proceed
            // explicitly with cross-scope alignment.
            if (!checkAndHandleSourceMismatch()) {
                done.complete(null);
                return done;
            }

            // Step 1b: If the open entry is a flipped sibling whose base is
            // already in the active scope's frame, the sibling is an orphan
            // left over from a previous (now-corrected) run. It carries no
            // stage-bounds metadata of its own, so ManualAlignmentPath would
            // run with the scanner's macro pixel size and produce a transform
            // that is wrong by ~125x. Refuse with a clear pointer to the base.
            if (!checkAndHandleOrphanedFlippedSibling()) {
                done.complete(null);
                return done;
            }

            // Step 1.5: Preserve annotations if this is a standalone image (no project)
            // This handles the case where user drags image into QuPath, draws annotations,
            // then starts the workflow. Without preservation, annotations would be lost
            // when the new project is created.
            if (gui.getProject() == null) {
                ImageData<?> imageData = gui.getImageData();
                if (imageData != null
                        && imageData.getHierarchy() != null
                        && !imageData.getHierarchy().getAnnotationObjects().isEmpty()) {
                    logger.info("Standalone image with annotations detected - preserving for project creation");
                    boolean captured = state.annotationPreservation.captureAnnotations(gui);
                    if (captured) {
                        logger.info(
                                "Preserved {} annotations from standalone image",
                                state.annotationPreservation.getPreservedAnnotationCount());
                    }
                }
            }

            // ACQUIRE_ONLY (pass 2): no dialogs. Replay the captured config + classes,
            // let checkExistingSlideAlignment find the per-slide JSON persisted during
            // setup, and route through the dialog-free processSlideSpecificAlignment.
            if (mode == Mode.ACQUIRE_ONLY) {
                logger.info("ACQUIRE_ONLY: replaying captured config for unattended acquisition");
                state.selectedAnnotationClasses = presetClasses != null ? presetClasses : new ArrayList<>();
                // G4: seed the first-annotation AF with the focus Z captured during setup.
                state.seedZ = presetSeedZ;
                CompletableFuture<WorkflowState> chain = initializeFromConfig(presetConfig)
                        .thenApply(this::forceRefinementNone)
                        .thenCompose(this::checkExistingSlideAlignment)
                        .thenCompose(this::routeSubWorkflow)
                        .thenCompose(this::reReadAnnotationsAfterRouting)
                        .thenCompose(this::handleRefinement)
                        .thenCompose(this::maybeAcquire);
                finishChain(chain, done);
                return done;
            }

            // Step 1.6: If the open entry is an EMPTY rotated/(Camera View) companion --
            // e.g. a multi-slide slot's "(rotated N) (Camera View)" working entry, built
            // directly by createRotatedFlippedDuplicate and opened WITHOUT passing through
            // the base->sibling annotation mirror -- bring the source macro's annotations
            // onto it (transformed by the same rotate+flip that produced its pixels) and
            // persist, BEFORE Step 2 reads its annotation classes. Otherwise the operator's
            // macro annotations are invisible here and the workflow takes the "no annotations"
            // branch. No-op unless the open entry is an empty companion with an annotated
            // source macro.
            populateCompanionAnnotationsFromSource();

            // Step 2: Check if annotations exist and show annotation dialog FIRST
            Set<String> existingClasses = getExistingAnnotationClasses();

            if (!existingClasses.isEmpty()) {
                // Annotations exist - show annotation selection dialog first
                logger.info(
                        "Found {} annotation classes in image, showing selection dialog first", existingClasses.size());

                List<String> preselected = PersistentPreferences.getSelectedAnnotationClasses();
                String defaultSampleName = getDefaultSampleName();

                // Show annotation selection dialog (modality options are in the combined dialog's Advanced Options)
                CompletableFuture<WorkflowState> chain = AnnotationAcquisitionDialog.showDialog(
                                existingClasses, preselected)
                        .thenCompose(annotationResult -> {
                            if (!annotationResult.proceed || annotationResult.selectedClasses.isEmpty()) {
                                throw new CancellationException("Annotation selection canceled");
                            }

                            // Store selected classes in state for later use
                            // Note: angle overrides will come from the combined dialog's Advanced Options
                            state.selectedAnnotationClasses = annotationResult.selectedClasses;
                            logger.info(
                                    "User selected {} classes: {}",
                                    annotationResult.selectedClasses.size(),
                                    annotationResult.selectedClasses);

                            // Get actual annotations for the selected classes. Carrying
                            // these across a flip switch is handled by
                            // ImageFlipHelper.mirrorAnnotationsToSibling, which mirrors the
                            // base's LIVE hierarchy onto the flipped sibling; the workflow
                            // re-reads by class post-routing.
                            List<PathObject> selectedAnnotations =
                                    getAnnotationsForClasses(annotationResult.selectedClasses);
                            return ExistingImageAcquisitionController.showDialog(
                                    defaultSampleName,
                                    selectedAnnotations,
                                    forceFreshAlignment,
                                    mode == Mode.SETUP_ONLY);
                        })
                        .thenCompose(this::initializeFromConfig)
                        .thenCompose(this::checkExistingSlideAlignment)
                        .thenCompose(this::routeSubWorkflow)
                        .thenCompose(this::reReadAnnotationsAfterRouting)
                        .thenCompose(this::handleRefinement)
                        .thenCompose(this::maybeAcquire);
                finishChain(chain, done);
            } else {
                // No annotations - proceed with consolidated dialog which will handle annotation creation
                logger.info("No annotations found in image, proceeding with consolidated dialog");

                String defaultSampleName = getDefaultSampleName();
                List<PathObject> emptyAnnotations = new ArrayList<>();

                CompletableFuture<WorkflowState> chain = ExistingImageAcquisitionController.showDialog(
                                defaultSampleName, emptyAnnotations, forceFreshAlignment, mode == Mode.SETUP_ONLY)
                        .thenCompose(this::initializeFromConfig)
                        .thenCompose(this::checkExistingSlideAlignment)
                        .thenCompose(this::routeSubWorkflow)
                        .thenCompose(this::reReadAnnotationsAfterRouting)
                        .thenCompose(this::handleRefinement)
                        .thenCompose(this::maybeAcquire);
                finishChain(chain, done);
            }
            return done;
        }

        /**
         * Setup pass of a multi-slide batch: checks the slide's tile grid, mapped through the
         * alignment just saved, against the stage limits, and asks the operator while they are
         * still there. The acquire pass runs unattended and only notifies. The grid is the one
         * refinement wrote (TileConfiguration_QP.txt); a slide set up without refinement has
         * none yet and is checked when its acquisition starts.
         *
         * @return false when the operator chose to cancel this slide's setup
         */
        private boolean confirmStageLimitsAtSetup(WorkflowState state) {
            if (state.transform == null || state.projectInfo == null || state.annotations == null) {
                return true;
            }
            double[] limits = qupath.ext.qpsc.ui.acquisition.StageLimitPrompt.configuredLimits();
            if (limits == null) {
                return true;
            }
            List<String> regions = new ArrayList<>();
            for (PathObject annotation : state.annotations) {
                regions.add(annotation.getName());
            }
            var overruns = StageLimitCheck.checkRegionDirs(
                    java.nio.file.Paths.get(state.projectInfo.getTempTileDirectory()),
                    regions,
                    state.transform,
                    limits);
            return overruns.isEmpty()
                    || qupath.ext.qpsc.ui.acquisition.StageLimitPrompt.askToContinue(
                            overruns, "while setting up this slide");
        }

        /**
         * In SETUP_ONLY, stop here: the per-slide alignment JSON has already been
         * persisted by the alignment path, so the acquire pass can replay it. In FULL /
         * ACQUIRE_ONLY, run the acquisition + wait for stitching.
         */
        private CompletableFuture<WorkflowState> maybeAcquire(WorkflowState state) {
            if (mode == Mode.SETUP_ONLY) {
                if (state != null) {
                    if (!confirmStageLimitsAtSetup(state)) {
                        throw new CancellationException("Setup canceled: tiles past the stage limit");
                    }
                    // Ask now, while the operator is here: the acquire pass runs unattended.
                    if (state.sample != null
                            && !qupath.ext.qpsc.ui.background.ProfileWhiteBalanceGate.confirm(
                                    state.sample.modality(),
                                    state.sample.objective(),
                                    state.sample.detector(),
                                    state.wbMode,
                                    "This slide's acquisition",
                                    false)) {
                        throw new CancellationException("Setup canceled: the background profile has no white balance");
                    }
                    logger.info("SETUP_ONLY: alignment prepared and persisted; skipping acquisition");
                }
                return CompletableFuture.completedFuture(state);
            }
            if (mode == Mode.ACQUIRE_ONLY && state != null && state.pipelinedBatchAcquire) {
                // Pipelined multi-slide acquire: resolve the driver-advancing future as soon as
                // the acquisition (stage work) is done, and wait for stitching + imports + tile
                // cleanup in a DETACHED continuation so the driver can start the next slot while
                // this one is still stitching. The detached tail completes stitchingSettled,
                // which the batch tail awaits before the run summary.
                return performAcquisition(state).thenApply(st -> {
                    logger.info(
                            "Pipelined acquire: acquisition complete; advancing driver while {} stitching op(s) finish in the background",
                            st != null ? st.stitchingFutures.size() : 0);
                    waitForCompletion(st).whenComplete((settledState, ex) -> {
                        try {
                            if (ex != null) {
                                logger.warn(
                                        "Pipelined acquire: stitching for this slot did not fully complete: {}",
                                        ex.toString());
                            } else if (settledState != null) {
                                cleanupTilesAfterStitching();
                            }
                        } finally {
                            stitchingSettled.complete(null);
                        }
                    });
                    return st;
                });
            }
            return performAcquisition(state).thenCompose(this::waitForCompletion);
        }

        /**
         * G4: after a SETUP_ONLY run whose refinement acquired a tile, the stage is left
         * at that tile's focus Z. Read it as the seed Z for the acquire pass's first
         * annotation. Skipped (leaves {@code capturedFocusZ} null) when refinement was
         * NONE -- there is no focus event, so the current stage Z would be arbitrary and a
         * worse hint than the acquire pass's own current-Z fallback. Any socket error is
         * non-fatal: the seed is an optimization, not a correctness requirement.
         */
        private void captureFocusZForSeed() {
            if (state == null || state.refinementChoice == RefinementSelectionController.RefinementChoice.NONE) {
                return;
            }
            try {
                double focusZ =
                        MicroscopeController.getInstance().getSocketClient().getStageXYZ()[2];
                capturedFocusZ = focusZ;
                logger.info(
                        "SETUP_ONLY captured focus Z={} um to seed the acquire pass", String.format("%.2f", focusZ));
            } catch (Exception e) {
                logger.warn(
                        "Could not read stage Z to seed the acquire pass; acquire will use current Z: {}",
                        e.getMessage());
            }
        }

        /**
         * Persists the currently open image's annotations to its project entry so the
         * unattended acquire pass finds them.
         *
         * <p>Multi-slide runs draw / detect annotations on the (rotated)(flipped) sibling
         * entry during setup, but the sibling's hierarchy lives only in memory. Both passes
         * reopen the base entry via {@code gui.openImageEntry(...)} and the workflow switches
         * to the sibling again; when the setup pass advances to the next slot the sibling's
         * ImageData is abandoned WITHOUT saving, so the acquire pass reopens a sibling with no
         * annotations and stops on the "No annotations detected" dialog -- defeating the
         * walk-away acquire pass. Saving the hierarchy to disk here (plus a project sync) makes
         * the annotations survive the slot round-trip. Best-effort: any failure is logged, not
         * fatal (the acquire pass would then re-prompt, the pre-fix behavior).
         */
        @SuppressWarnings("unchecked")
        private void persistAnnotationsForAcquirePass() {
            try {
                QuPathGUI gui = QuPathGUI.getInstance();
                if (gui == null) {
                    return;
                }
                // Save the open (sibling) hierarchy to its entry quietly, then flush the project
                // so the annotations survive the slot round-trip into the unattended acquire pass.
                ProjectImageEntry<BufferedImage> entry = WorkflowHelpers.saveOpenImageDataQuietly(gui);
                if (entry == null) {
                    logger.warn("SETUP_ONLY: no project entry for the open image; annotations not persisted");
                    return;
                }
                Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                if (project != null) {
                    project.syncChanges();
                }
                ImageData<BufferedImage> imageData = gui.getImageData();
                logger.info(
                        "SETUP_ONLY: persisted {} annotation(s) to entry '{}' for the acquire pass",
                        imageData != null
                                ? imageData
                                        .getHierarchy()
                                        .getAnnotationObjects()
                                        .size()
                                : 0,
                        entry.getImageName());
            } catch (Exception e) {
                logger.error(
                        "SETUP_ONLY: failed to persist annotations for the acquire pass (acquire may re-prompt): {}",
                        e.getMessage(),
                        e);
            }
        }

        /**
         * Forces refinement to NONE for the acquire pass so the saved per-slide alignment
         * is consumed as-is (no reference-tile refinement dialog). A no-op on a null state.
         */
        private WorkflowState forceRefinementNone(WorkflowState state) {
            if (state != null) {
                state.refinementChoice = RefinementSelectionController.RefinementChoice.NONE;
            }
            return state;
        }

        /**
         * Terminal handling shared by both dialog branches: applies the success-only
         * side effects (beep, ACQUISITION_COMPLETE notification, tile cleanup) on a
         * non-null result, runs {@link #cleanup()} on every path, routes exceptions
         * through {@link #handleError(Throwable)}, and settles {@code done}.
         *
         * <p>Gate rationale: the chain's null-state-propagation
         * pattern (every internal method returns {@code completedFuture(null)} on
         * cancel/short-circuit) means we can reach the accept branch after the
         * pixel-size gate, the camera-ROI gate, or any internal cancel -- without
         * distinguishing them from real success. Without the null gate the operator
         * could hear the success beep + see ACQUISITION_COMPLETE after canceling at a
         * gate. {@code cleanup()} must still run on both paths so resource leaks
         * (preserved annotations, currentTransform singleton) are cleared either way.
         *
         * <p>{@code done} always completes normally -- with the {@link WorkflowState}
         * on success/short-circuit, or {@code null} after a handled error -- so an
         * orchestrator awaiting it never has to unwrap a CompletionException.
         */
        private void finishChain(CompletableFuture<WorkflowState> chain, CompletableFuture<WorkflowState> done) {
            chain.thenAccept(result -> {
                        if (result == null) {
                            logger.info("Workflow short-circuited; skipping success notification");
                            cleanup();
                            // Nothing acquired/stitched: settle the batch stitch future so a
                            // pipelined driver tail cannot hang on a slot that never ran.
                            stitchingSettled.complete(null);
                            done.complete(null);
                            return;
                        }
                        if (mode == Mode.ACQUIRE_ONLY && state.pipelinedBatchAcquire) {
                            // Pipelined acquire: stitching + tile cleanup run in a detached
                            // continuation (see maybeAcquire), which completes stitchingSettled.
                            // Do NOT clean tiles or beep here -- tiles are still being stitched
                            // and the batch driver owns the final summary. Clear the transform /
                            // acquisitionActive flag and let the driver advance to the next slot.
                            cleanup();
                            done.complete(result);
                            return;
                        }
                        if (mode == Mode.SETUP_ONLY) {
                            // G4: capture the focused Z (stage is still at the refinement
                            // tile's focus) so the acquire pass can seed its first-annotation
                            // AF. Only meaningful when refinement actually ran; on NONE we
                            // leave capturedFocusZ null and the acquire pass falls back to the
                            // current stage Z.
                            captureFocusZForSeed();
                            // Persist the sibling's annotations to disk so the unattended
                            // acquire pass finds them instead of stopping on the "No
                            // annotations detected" dialog (they are otherwise only in the
                            // in-memory hierarchy and lost when the next slot opens).
                            persistAnnotationsForAcquirePass();
                            // Setup succeeded but nothing was acquired -- no tiles to clean,
                            // no ACQUISITION_COMPLETE beep. cleanup() still clears the
                            // currentTransform singleton + acquisitionActive flag.
                            cleanup();
                            logger.info("SETUP_ONLY run complete; slide alignment is ready for the acquire pass");
                            stitchingSettled.complete(null);
                            done.complete(result);
                            return;
                        }
                        // Non-pipelined FULL / ACQUIRE: stitching + imports were already awaited
                        // by maybeAcquire's thenCompose(waitForCompletion), so settle everything
                        // here (including the batch stitch future) at the same point.
                        cleanupTilesAfterStitching();
                        cleanup();
                        showSuccessNotification();
                        stitchingSettled.complete(null);
                        done.complete(result);
                    })
                    .exceptionally(ex -> {
                        handleError(ex);
                        // Settle the batch stitch future on the error path too, so a pipelined
                        // driver tail never hangs waiting on a slot that failed before or during
                        // stitching.
                        stitchingSettled.complete(null);
                        done.complete(null);
                        return null;
                    });
        }

        /**
         * Gets all annotation class names from the current image.
         */
        /**
         * If the open entry is an empty rotated/(Camera View) companion, populate it from its
         * source macro before the acquisition dialogs read its annotations. Handles the
         * multi-slide case where the working "(rotated N) (Camera View)" entry is created and
         * opened directly (bypassing the single-slide base->sibling mirror), so it starts
         * empty even though the operator drew annotations on the base macro. The flip axes come
         * from the companion's stamped baked parity; rotation from its name. Best-effort: any
         * failure is logged, not thrown, so a populate hiccup never aborts setup. No-op unless
         * the open entry is an empty companion with an annotated source macro.
         */
        @SuppressWarnings("unchecked")
        private void populateCompanionAnnotationsFromSource() {
            try {
                Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                ImageData<BufferedImage> imageData = (ImageData<BufferedImage>) gui.getImageData();
                if (project == null || imageData == null || imageData.getHierarchy() == null) {
                    return;
                }
                ProjectImageEntry<BufferedImage> openEntry = project.getEntry(imageData);
                if (openEntry == null) {
                    return;
                }
                String name = openEntry.getImageName();
                boolean companion =
                        ImageMetadataManager.isCameraView(openEntry) || (name != null && name.contains("(rotated"));
                if (!companion) {
                    return;
                }
                boolean alreadyHasAnnotations = imageData.getHierarchy().getAnnotationObjects().stream()
                        .anyMatch(a -> a.getROI() != null && !a.getROI().isEmpty());
                if (alreadyHasAnnotations) {
                    return;
                }
                boolean[] parity = ImageMetadataManager.bakedParity(openEntry);
                AnnotationHelper.bringSourceAnnotationsOntoOpenEntry(gui, project, openEntry, parity[0], parity[1]);
            } catch (Exception e) {
                logger.warn("populateCompanionAnnotationsFromSource failed: {}", e.getMessage());
            }
        }

        private Set<String> getExistingAnnotationClasses() {
            ImageData<?> imageData = gui.getImageData();
            if (imageData == null || imageData.getHierarchy() == null) {
                return Collections.emptySet();
            }

            return imageData.getHierarchy().getAnnotationObjects().stream()
                    .filter(ann -> ann.getPathClass() != null)
                    .map(ann -> ann.getPathClass().getName())
                    .collect(Collectors.toSet());
        }

        /**
         * Counts annotations matching the selected classes.
         */
        private int countAnnotationsForClasses(List<String> selectedClasses) {
            return getAnnotationsForClasses(selectedClasses).size();
        }

        /**
         * Gets annotations matching the selected classes.
         */
        private List<PathObject> getAnnotationsForClasses(List<String> selectedClasses) {
            ImageData<?> imageData = gui.getImageData();
            if (imageData == null || imageData.getHierarchy() == null) {
                return new ArrayList<>();
            }

            return imageData.getHierarchy().getAnnotationObjects().stream()
                    .filter(ann -> ann.getPathClass() != null
                            && selectedClasses.contains(ann.getPathClass().getName()))
                    .collect(Collectors.toList());
        }

        /**
         * Ensures annotations exist for acquisition, prompting for creation if needed.
         * Shows a user-friendly dialog with options when no annotations are detected.
         */
        /**
         * Centralized post-routing annotation re-read. Sits after
         * {@code routeSubWorkflow} returns and before {@code handleRefinement}: nulls
         * {@code state.annotations} and re-reads against the current open entry's
         * hierarchy. The slide-specific routing branch already nulled + re-read
         * internally; the other branches rely on inner helpers
         * ({@code ExistingAlignmentPath.ensureAnnotationsForTransform},
         * {@code AnnotationHelper.ensureAnnotationsExist}). This holds the
         * invariant -- "after routing, annotations are always read against the
         * post-flip hierarchy" -- in one place.
         *
         * <p>Carrying annotations across a flip switch is handled upstream by
         * {@code ImageFlipHelper.mirrorAnnotationsToSibling}, which makes the
         * flipped sibling's annotation set a deterministic mirror of the base's
         * LIVE hierarchy. This method only re-reads; it does not transfer.
         */
        private CompletableFuture<WorkflowState> reReadAnnotationsAfterRouting(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);
            // If the current (post-routing, post-flip) entry already carries
            // annotations, use them directly. The manual-alignment path (and the
            // slide-specific path) establish annotations on this entry as part of
            // routing; re-prompting here -- which the empty-validClasses branch of
            // ensureAnnotationsExist would otherwise do -- is a redundant second
            // dialog. We are on the final entry now, so this is not the "stale from
            // a previous run / wrong image" case that branch guards against.
            List<PathObject> present = AnnotationHelper.getCurrentValidAnnotations(gui, null);
            if (!present.isEmpty()) {
                state.annotations = present;
                pinSource(state, null);
                logger.info("Post-routing entry already has {} annotation(s); skipping re-prompt", present.size());
                return CompletableFuture.completedFuture(state);
            }
            // Race guard: validateAndFlipIfNeeded switches the open entry to the flipped
            // sibling, but switchOpenEntry's listener can complete before gui.getImageData()
            // settles -- so this read can still hit the PRE-FLIP base entry (observed on the
            // acquire pass: annotations live on '...(rotated 270)(flipped XY)' but the read
            // saw '...(rotated 270)' FLIP_X=0 and popped "No annotations detected"). If the
            // current entry lacks the required flip but the matching flipped sibling has
            // annotations, use those directly instead of prompting.
            SiblingRead sibling = readFlippedSiblingAnnotationsIfStale(state);
            if (sibling != null && !sibling.annotations().isEmpty()) {
                state.annotations = sibling.annotations();
                pinSource(state, sibling.entry());
                logger.info(
                        "Post-routing entry is the pre-flip base; using {} annotation(s) from the flipped sibling "
                                + "(entry switch had not committed yet)",
                        sibling.annotations().size());
                return CompletableFuture.completedFuture(state);
            }
            state.annotations = null;
            return ensureAnnotationsExist(state).thenApply(s -> {
                if (s != null && s.sourceEntry == null) {
                    pinSource(s, null);
                }
                return s;
            });
        }

        /** A flipped sibling's persisted annotations, with the sibling entry they came from. */
        private record SiblingRead(ProjectImageEntry<BufferedImage> entry, List<PathObject> annotations) {}

        /**
         * Pins the entry this run acquires from. With {@code entry} null the viewer's open entry
         * is pinned (the normal case, right after routing settled on it); a non-null entry pins
         * that one even though the viewer still shows something else (the flipped-sibling race),
         * and {@link #assertSourceImageOpen} opens it before the stages that need it.
         */
        private void pinSource(WorkflowState state, ProjectImageEntry<BufferedImage> entry) {
            if (state == null) {
                return;
            }
            if (entry != null) {
                state.sourceEntry = entry;
                state.sourceImageData = null;
                logger.info("Pinned source entry '{}' (not yet open in the viewer)", entry.getImageName());
                return;
            }
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
            ImageData<BufferedImage> open = gui.getImageData();
            if (project == null || open == null) {
                logger.warn("Cannot pin the source entry: no project or no open image");
                return;
            }
            ProjectImageEntry<BufferedImage> openEntry = project.getEntry(open);
            if (openEntry == null) {
                logger.warn("Cannot pin the source entry: the open image is not a project entry");
                return;
            }
            state.sourceEntry = openEntry;
            state.sourceImageData = open;
            logger.info("Pinned source entry '{}'", openEntry.getImageName());
        }

        /**
         * Makes sure the pinned {@link WorkflowState#sourceEntry} is the image open in the
         * viewer, re-opening it when something else is showing. Runs before refinement and
         * before acquisition, which both create tiles on and read annotations from "the open
         * image". No-op when nothing is pinned.
         */
        private CompletableFuture<WorkflowState> assertSourceImageOpen(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);
            if (state.sourceEntry == null) {
                return CompletableFuture.completedFuture(state);
            }
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
            ImageData<BufferedImage> open = gui.getImageData();
            ProjectImageEntry<BufferedImage> openEntry =
                    project != null && open != null ? project.getEntry(open) : null;
            if (openEntry != null && openEntry.getID().equals(state.sourceEntry.getID())) {
                state.sourceImageData = open;
                return CompletableFuture.completedFuture(state);
            }
            logger.warn(
                    "The viewer shows '{}' but this run's source is '{}'; re-opening the source",
                    openEntry != null ? openEntry.getImageName() : "<none>",
                    state.sourceEntry.getImageName());
            WorkflowHelpers.saveOpenImageDataQuietly(gui);
            return ImageFlipHelper.openEntryAndAwaitInstall(gui, state.sourceEntry)
                    .thenApply(installed -> {
                        if (!installed) {
                            throw new WorkflowBlockedException("the source image '" + state.sourceEntry.getImageName()
                                    + "' could not be re-opened");
                        }
                        state.sourceImageData = gui.getImageData();
                        return state;
                    });
        }

        /**
         * Race guard for the flipped-sibling entry switch. When a flip is required but the
         * currently-open entry is still the pre-flip base (the {@code switchOpenEntry} listener
         * completed before {@code gui.getImageData()} settled), reads the matching flipped
         * sibling's persisted annotations directly. Returns null when no flip is required, the
         * current entry already carries the required flip (not stale), or no sibling exists.
         */
        private SiblingRead readFlippedSiblingAnnotationsIfStale(WorkflowState state) {
            try {
                @SuppressWarnings("unchecked")
                Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                if (project == null || gui.getImageData() == null) {
                    return null;
                }
                ProjectImageEntry<BufferedImage> openEntry = project.getEntry(gui.getImageData());
                if (openEntry == null) {
                    return null;
                }
                AffineTransformManager.TransformPreset preset =
                        state.alignmentChoice != null ? state.alignmentChoice.selectedTransform() : null;
                boolean requiresFlipX = FlipResolver.resolveFlipX(null, preset, null);
                boolean requiresFlipY = FlipResolver.resolveFlipY(null, preset, null);
                if (!requiresFlipX && !requiresFlipY) {
                    // state.alignmentChoice is null on the reuse / slide-specific / acquire path,
                    // so the choice-based resolve yields no-flip and would skip the lookup. Fall
                    // back to the entry's scanner preset -- the same source validateAndFlipIfNeeded
                    // uses when no explicit flags are passed.
                    boolean[] fromEntry = ImageFlipHelper.resolveRequiredFlipFromPreset(openEntry);
                    requiresFlipX = fromEntry[0];
                    requiresFlipY = fromEntry[1];
                }
                if (!requiresFlipX && !requiresFlipY) {
                    return null; // no flip required -> current entry is authoritative
                }
                boolean[] openParity = ImageMetadataManager.bakedParity(openEntry);
                boolean currentHasFlip = (!requiresFlipX || openParity[0]) && (!requiresFlipY || openParity[1]);
                if (currentHasFlip) {
                    return null; // current entry already in the required flip frame -> not stale
                }
                ProjectImageEntry<BufferedImage> sibling =
                        ImageFlipHelper.findFlippedSibling(project, openEntry, requiresFlipX, requiresFlipY);
                if (sibling == null) {
                    return null;
                }
                ImageData<BufferedImage> sibData = sibling.readImageData();
                try {
                    return new SiblingRead(
                            sibling,
                            sibData.getHierarchy().getAnnotationObjects().stream()
                                    .filter(a ->
                                            a.getROI() != null && !a.getROI().isEmpty())
                                    .collect(java.util.stream.Collectors.toList()));
                } finally {
                    try {
                        sibData.getServer().close();
                    } catch (Exception ignore) {
                        // best-effort: annotations do not touch pixels
                    }
                }
            } catch (Exception e) {
                logger.debug("Flipped-sibling annotation fallback failed: {}", e.getMessage());
                return null;
            }
        }

        private CompletableFuture<WorkflowState> ensureAnnotationsExist(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            // If we already have annotations from the annotation dialog, skip
            if (state.annotations != null && !state.annotations.isEmpty()) {
                return CompletableFuture.completedFuture(state);
            }

            // Determine valid annotation classes
            List<String> validClasses =
                    state.selectedAnnotationClasses != null && !state.selectedAnnotationClasses.isEmpty()
                            ? state.selectedAnnotationClasses
                            : PersistentPreferences.getSelectedAnnotationClasses();

            // CRITICAL: If no annotation classes are configured, we MUST show the dialog
            // to let the user either run tissue detection or create annotations manually.
            // We should NOT search for existing annotations when validClasses is empty because:
            // 1. It would find ANY annotations (including stale ones from previous runs)
            // 2. Those annotations might be from the wrong image (original vs flipped)
            // 3. It bypasses the user's ability to configure what they want
            if (validClasses == null || validClasses.isEmpty()) {
                logger.info("No annotation classes configured - showing dialog to guide user");
                return handleNoAnnotations(state, validClasses);
            }

            // Check for existing annotations with the specified classes
            state.annotations = AnnotationHelper.getCurrentValidAnnotations(gui, validClasses);

            if (!state.annotations.isEmpty()) {
                logger.info("Found {} existing annotations matching selected classes", state.annotations.size());
                return CompletableFuture.completedFuture(state);
            }

            // Class-filtered detection found none -- but annotations may plainly EXIST in a
            // class that is not pre-selected (or be unclassified). Showing "No annotations
            // detected" then is wrong and confusing: the user has drawn annotations, they
            // just do not carry a pre-selected class (which the user was never shown). In
            // that case skip the warning dialog and route straight to post-detection class
            // selection -- the same step the dialog's "Use Annotations and Continue" leads
            // to -- so the user picks from the classes that actually exist.
            List<PathObject> anyClassAnnotations = AnnotationHelper.getCurrentValidAnnotations(gui, null);
            if (!anyClassAnnotations.isEmpty()) {
                logger.info(
                        "{} annotation(s) exist but none match pre-selected classes {} -- skipping the "
                                + "no-annotations dialog and going straight to class selection",
                        anyClassAnnotations.size(),
                        validClasses);
                return selectClassesAfterDetection(state);
            }

            // Race guard (covers every path into this method, e.g. the reuse/slide-specific
            // path): the flip-switch to the (rotated N)(flipped XY) sibling may not have
            // committed, so the open entry can still be the pre-flip base -- which is the
            // annotation-free (rotated N) intermediate. Before declaring "no annotations",
            // read the flipped sibling's persisted annotations and use them.
            SiblingRead sibling = readFlippedSiblingAnnotationsIfStale(state);
            if (sibling != null && !sibling.annotations().isEmpty()) {
                state.annotations = sibling.annotations();
                pinSource(state, sibling.entry());
                logger.info(
                        "Using {} annotation(s) from the flipped sibling before prompting (open entry was the "
                                + "pre-flip base)",
                        sibling.annotations().size());
                return CompletableFuture.completedFuture(state);
            }

            // Genuinely no annotations - show warning dialog with options
            logger.info("No annotations found, showing warning dialog");
            return handleNoAnnotations(state, validClasses);
        }

        /**
         * Handles the case when no annotations are found by showing a dialog
         * that lets the user run tissue detection and/or draw annotations
         * manually, review the results, then confirm.
         */
        private CompletableFuture<WorkflowState> handleNoAnnotations(WorkflowState state, List<String> validClasses) {
            // Pass null (not validClasses) so the warning dialog's "Use Annotations and
            // Continue" gate counts ANY annotation, not only the pre-selected classes.
            // The class choice happens AFTER detection (selectClassesAfterDetection),
            // because the class tissue detection produces (e.g. "Tissue") may not be
            // among the pre-selected classes. Filtering by validClasses here would
            // leave the user stuck whenever "Tissue" was not pre-selected, with no way to
            // pick it.
            return WorkflowDialogs.showAnnotationWarningDialog(gui, null).thenCompose(action -> {
                switch (action) {
                    case ANNOTATIONS_CONFIRMED:
                        return selectClassesAfterDetection(state);

                    case CANCEL:
                        logger.info("User canceled workflow due to no annotations");
                        throw new CancellationException("Workflow canceled - no annotations available");

                    default:
                        throw new RuntimeException("Unexpected annotation action: " + action);
                }
            });
        }

        /**
         * After tissue detection (or manual drawing) created annotations, let the user
         * choose which annotation CLASS(es) to acquire. The class-selection dialog is
         * shown HERE -- not before detection -- because the classes that now exist
         * (notably "Tissue" from the detection script) may not have been pre-selected.
         * Filters the live hierarchy to the chosen classes and stores them so the
         * post-routing re-read finds the same set without re-prompting.
         */
        private CompletableFuture<WorkflowState> selectClassesAfterDetection(WorkflowState state) {
            Set<String> existing = getExistingAnnotationClasses();
            if (existing.isEmpty()) {
                // Annotations exist but are unclassified -- no class to choose; use them all.
                state.annotations = AnnotationHelper.getCurrentValidAnnotations(gui, null);
                logger.info("Using {} unclassified annotation(s) after detection", state.annotations.size());
                return CompletableFuture.completedFuture(state);
            }
            List<String> preselected = PersistentPreferences.getSelectedAnnotationClasses();
            return AnnotationAcquisitionDialog.showDialog(existing, preselected).thenApply(result -> {
                if (result == null || !result.proceed || result.selectedClasses.isEmpty()) {
                    throw new CancellationException("Annotation class selection canceled after detection");
                }
                state.selectedAnnotationClasses = result.selectedClasses;
                state.annotations = AnnotationHelper.getCurrentValidAnnotations(gui, result.selectedClasses);
                logger.info(
                        "After detection, user selected classes {} -> {} annotation(s)",
                        result.selectedClasses,
                        state.annotations.size());
                if (state.annotations.isEmpty()) {
                    throw new CancellationException("No annotations match the selected classes after detection");
                }
                return state;
            });
        }

        /**
         * Warns when the open entry's {@code source_microscope} disagrees with the
         * active microscope. Two scenarios collapse to the same observed state, and
         * the dialog only fires when the system genuinely cannot tell them apart:
         *
         * <ul>
         *   <li><b>Wrong tag</b> -- the image was acquired on this scope but a stale
         *       {@code source_microscope} survived (default-fill during import, etc.).
         *       Detected when {@code acquired_on_microscope == active}: auto-fixed in
         *       place, no dialog.</li>
         *   <li><b>Genuine cross-scope</b> -- the macro really did come from a
         *       different scanner. Detected when {@code acquired_on_microscope} is
         *       present and differs from {@code active}: proceed silently and use
         *       the source scanner's alignment preset.</li>
         *   <li><b>Ambiguous</b> -- {@code acquired_on_microscope} is missing
         *       (typical for legacy entries imported before that tag existed). The
         *       dialog asks the user to choose between {@code Fix source} (treat as
         *       native to active) or {@code Proceed} (cross-scope).</li>
         * </ul>
         *
         * <p>Returns {@code true} to proceed, {@code false} when the user cancels.
         * Must be called on the JavaFX thread when the dialog branch is taken.
         */
        /**
         * True if a saved (source -> active) transform preset exists -- i.e. the source is a
         * known scanner that legitimately feeds the active scope (a normal cross-scope
         * acquisition), not a stale/wrong tag.
         */
        private boolean hasCrossScopePreset(String source, String active) {
            try {
                String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                if (configPath == null || configPath.isEmpty()) return false;
                java.io.File dir = new java.io.File(configPath).getParentFile();
                if (dir == null) return false;
                AffineTransformManager tm = new AffineTransformManager(dir.getAbsolutePath());
                return tm.getBestPresetForPair(source, active) != null;
            } catch (Exception e) {
                logger.debug("hasCrossScopePreset check failed: {}", e.getMessage());
                return false;
            }
        }

        private boolean checkAndHandleSourceMismatch() {
            if (gui.getProject() == null || gui.getImageData() == null) return true;
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
            ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());
            if (entry == null) return true;
            String source = entry.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
            if (source == null || source.isBlank()) {
                // Missing source is handled by the downstream hard-cancel gate in
                // ImageFlipHelper for flip-needing scopes; nothing to warn about here.
                return true;
            }
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
            String active = (mgr != null) ? mgr.getMicroscopeName() : null;
            if (active == null || active.isBlank() || source.equals(active)) return true;

            String acquiredOn = entry.getMetadata().get(ImageMetadataManager.ACQUIRED_ON_MICROSCOPE);

            // Auto-resolve when acquired_on_microscope decides the question for us.
            if (acquiredOn != null && !acquiredOn.isBlank()) {
                if (active.equals(acquiredOn)) {
                    // Tag is provably wrong -- the image was acquired on the active scope.
                    entry.getMetadata().put(ImageMetadataManager.SOURCE_MICROSCOPE, active);
                    try {
                        project.syncChanges();
                        logger.info(
                                "Source mismatch auto-corrected: stamped source_microscope='{}' on '{}' (was '{}', acquired_on='{}')",
                                active,
                                entry.getImageName(),
                                source,
                                acquiredOn);
                    } catch (Exception e) {
                        logger.warn("Source mismatch auto-correction: failed to sync project: {}", e.getMessage());
                    }
                    return true;
                }
                // Cross-scope is confirmed -- macro came from a different scanner that
                // also is not the active scope. Proceed using the source scanner's preset.
                logger.info(
                        "Source mismatch auto-proceeded cross-scope: source='{}' active='{}' acquired_on='{}'",
                        source,
                        active,
                        acquiredOn);
                return true;
            }

            // acquired_on_microscope is missing. Before treating this as ambiguous, check
            // whether the source is a KNOWN SCANNER with a saved (source -> active) preset.
            // If so, this is a legitimate cross-scope acquisition (e.g. an Ocus40 macro
            // acquired on PPM) -- the source is correct, not a mismatch to resolve -- so
            // proceed silently. Only prompt when the source cannot reach the active scope
            // (no preset), which is the genuinely suspicious case.
            if (hasCrossScopePreset(source, active)) {
                logger.info(
                        "Source mismatch: source='{}' has a preset to active='{}' -- legitimate cross-scope, "
                                + "proceeding without prompt",
                        source,
                        active);
                return true;
            }
            // No preset can carry this source to the active scope, and no operator is here to
            // choose between re-tagging the source and proceeding cross-scope anyway. Both are
            // consequential and neither is safe to assume, so refuse this slide and let the
            // batch continue -- rather than waiting on a modal nobody will answer.
            if (qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.deferBlockingPrompt(
                    "Source-microscope mismatch",
                    "image is tagged source='" + source + "' with no preset reaching the active scope '" + active
                            + "'")) {
                logger.warn(
                        "Automatic batch: refusing slide on source mismatch source='{}' active='{}' "
                                + "(no cross-scope preset, and the choice needs a human)",
                        source,
                        active);
                return false;
            }

            // No preset from source to active -- genuinely ambiguous, ask the user.
            javafx.scene.control.Alert alert =
                    new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
            alert.setTitle("Source microscope mismatch");
            alert.setHeaderText(
                    String.format("Image is tagged source='%s', but acquisition is on '%s'.", source, active));
            StringBuilder body = new StringBuilder();
            body.append("This entry has no acquired_on_microscope tag, so the system cannot tell")
                    .append(" whether the macro really came from '")
                    .append(source)
                    .append("' or whether the source tag is stale from import.\n\n");
            body.append("Fix source to '")
                    .append(active)
                    .append("' -- treat as native (same-scope identity, no flip).\n\n");
            body.append("Proceed (cross-scope) -- keep source='")
                    .append(source)
                    .append("' and use the saved alignment for that scanner.\n\n");
            body.append("Cancel -- abort the workflow.");
            alert.setContentText(body.toString());
            javafx.scene.control.ButtonType fix = new javafx.scene.control.ButtonType("Fix source to " + active);
            javafx.scene.control.ButtonType proceed = new javafx.scene.control.ButtonType("Proceed (cross-scope)");
            javafx.scene.control.ButtonType cancel = new javafx.scene.control.ButtonType(
                    "Cancel", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
            alert.getButtonTypes().setAll(fix, proceed, cancel);
            DialogOwner.own(alert);
            Optional<javafx.scene.control.ButtonType> result = alert.showAndWait();
            if (result.isEmpty() || result.get() == cancel) {
                logger.info(
                        "Source mismatch dialog: user canceled (source='{}' active='{}' acquired_on='{}')",
                        source,
                        active,
                        acquiredOn);
                return false;
            }
            if (result.get() == fix) {
                entry.getMetadata().put(ImageMetadataManager.SOURCE_MICROSCOPE, active);
                try {
                    project.syncChanges();
                    logger.info(
                            "Source mismatch dialog: stamped source_microscope='{}' on '{}' (was '{}')",
                            active,
                            entry.getImageName(),
                            source);
                } catch (Exception e) {
                    logger.warn("Source mismatch dialog: failed to sync project after fix: {}", e.getMessage());
                }
            } else {
                logger.info(
                        "Source mismatch dialog: proceeding with cross-scope source='{}' active='{}'", source, active);
            }
            return true;
        }

        /**
         * Refuses the workflow when the open entry is an orphaned flipped sibling
         * -- a {@code (flipped X|Y|XY)} entry whose base's {@code source_microscope}
         * matches the active microscope. Such siblings only get created when the
         * previous workflow ran under a (now-corrected) wrong source tag; once
         * the base is in the active scope's frame, no flip is needed and the
         * sibling carries no {@code STAGE_BOUNDS_*} metadata of its own.
         * ManualAlignmentPath then reaches for the scanner's macro pixel size
         * (e.g. 81 um/px) instead of the image's actual pixel calibration
         * (e.g. 0.6502 um/px on a 10x OWS3 stitch), produces a transform off
         * by ~125x, and the first refinement tile lands hundreds of thousands
         * of microns outside the stage limits.
         *
         * <p>Returns {@code true} to proceed, {@code false} when refused.
         * Genuine cross-scope flipped siblings (PPM running on an Ocus40 macro)
         * are unaffected: the base's source there is the external scanner, not
         * the active microscope, so the orphan condition does not match.
         */
        private boolean checkAndHandleOrphanedFlippedSibling() {
            if (gui.getProject() == null || gui.getImageData() == null) return true;
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
            ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());
            if (entry == null) return true;
            if (!ImageMetadataManager.isCameraView(entry)) return true;

            String baseId = entry.getMetadata().get(ImageMetadataManager.ORIGINAL_IMAGE_ID);
            if (baseId == null || baseId.isBlank()) return true;
            ProjectImageEntry<BufferedImage> baseEntry = null;
            for (ProjectImageEntry<BufferedImage> e : project.getImageList()) {
                if (baseId.equals(e.getID())) {
                    baseEntry = e;
                    break;
                }
            }
            if (baseEntry == null) return true;

            String baseSource = baseEntry.getMetadata().get(ImageMetadataManager.SOURCE_MICROSCOPE);
            MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
            String active = (mgr != null) ? mgr.getMicroscopeName() : null;
            if (active == null || active.isBlank() || !active.equals(baseSource)) {
                // Not orphaned -- could be a legitimate cross-scope sibling
                // (e.g. PPM running on an Ocus40 macro). Defer to existing behavior.
                return true;
            }

            // Real-alignment carve-out: when a per-slide alignment JSON already exists
            // for this image's macro-lookup key, the off-by-125x failure mode this guard
            // was built for cannot fire -- AlignmentHelper.checkForSlideAlignment will
            // load that JSON and route through processSlideSpecificAlignment, never
            // reaching ManualAlignmentPath. MicroscopeAlignmentWorkflow writes this
            // JSON alongside the saved preset, so the legitimate "I just ran Microscope
            // Alignment on this sibling" case is unblocked. Truly orphaned siblings
            // (created in a pre-fix run, no JSON ever written) still get refused.
            try {
                String rawImageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
                String lookupKey = rawImageName != null
                        ? AlignmentHelper.resolveMacroLookupKey(project, gui.getImageData(), rawImageName)
                        : null;
                if (lookupKey != null && AffineTransformManager.loadSlideAlignment(project, lookupKey) != null) {
                    logger.info(
                            "Orphaned-sibling guard: allowing '{}' -- per-slide alignment JSON exists "
                                    + "for lookup key '{}' (real alignment available, off-by-125x cannot fire)",
                            entry.getImageName(),
                            lookupKey);
                    return true;
                }
            } catch (Exception e) {
                logger.debug("Orphaned-sibling guard: per-slide lookup failed: {}", e.getMessage());
            }

            // The workflow is refused either way -- this dialog only explains why. Skipping it
            // unattended changes no outcome; it stops the batch waiting on an OK nobody will
            // click. The notification carries the same message to whoever is not in the room.
            if (qupath.ext.qpsc.ui.acquisition.AutoAdvanceController.deferBlockingPrompt(
                    "Orphaned flipped sibling",
                    "'" + entry.getImageName() + "' has no stage-bounds metadata; re-run from its base image")) {
                logger.warn(
                        "Automatic batch: refusing workflow on orphaned sibling '{}' without showing the dialog",
                        entry.getImageName());
                return false;
            }
            javafx.scene.control.Alert alert =
                    new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
            alert.setTitle("Orphaned flipped sibling");
            alert.setHeaderText(String.format(
                    "'%s' is a flipped sibling of '%s', which is in the active scope's frame.",
                    entry.getImageName(), baseEntry.getImageName()));
            alert.setContentText(
                    "The sibling was created during a previous run when the source tag was wrong. "
                            + "It carries no stage-bounds metadata of its own, so the workflow cannot acquire against it -- "
                            + "manual alignment here would use the scanner's macro pixel size and produce an off-by-125x transform.\n\n"
                            + "Open '"
                            + baseEntry.getImageName()
                            + "' from the project pane and re-run the workflow.\n\n"
                            + "You can delete this orphaned sibling from the project pane when convenient -- it is no longer needed.");
            alert.getButtonTypes().setAll(javafx.scene.control.ButtonType.OK);
            DialogOwner.own(alert);
            alert.showAndWait();
            logger.info(
                    "Orphaned-sibling guard: refused workflow on '{}' (base '{}' source='{}' active='{}')",
                    entry.getImageName(),
                    baseEntry.getImageName(),
                    baseSource,
                    active);
            return false;
        }

        /**
         * Validates prerequisites before starting.
         */
        private boolean validatePrerequisites() {
            if (gui.getImageData() == null) {
                Platform.runLater(() ->
                        UserErrors.show(logger, "No Image Open", "Please open an image before starting the workflow."));
                return false;
            }

            if (!MicroscopeController.getInstance().isConnected()) {
                Platform.runLater(() ->
                        UserErrors.show(logger, "Not Connected", "Please connect to the microscope server first."));
                return false;
            }

            if (MicroscopeController.getInstance().isAcquisitionActive()) {
                // Two runs cannot drive one stage. Offer the stop control instead of a second
                // run that would wait on the server and then collide with the first.
                logger.warn("Refusing to start an Existing Image run: an acquisition is running");
                Platform.runLater(() -> {
                    javafx.scene.control.Alert ask = new javafx.scene.control.Alert(
                            javafx.scene.control.Alert.AlertType.WARNING,
                            "An acquisition is still running, so a new run cannot start.\n\n"
                                    + "Stop it now? The current tile finishes, then the microscope stops; "
                                    + "already-acquired data is kept and stitched. Then start the run again.",
                            javafx.scene.control.ButtonType.YES,
                            javafx.scene.control.ButtonType.NO);
                    ask.setTitle("Acquisition running");
                    ask.setHeaderText(null);
                    UserErrors.logAlert(logger, ask);
                    if (ask.showAndWait().orElse(javafx.scene.control.ButtonType.NO)
                            == javafx.scene.control.ButtonType.YES) {
                        Thread stopper =
                                new Thread(AcquisitionManager::stopActiveAcquisition, "StopAcquisitionFromStart");
                        stopper.setDaemon(true);
                        stopper.start();
                    }
                });
                return false;
            }

            return true;
        }

        /** The open entry's name for the registry log, or a placeholder. */
        private String openEntryNameForLog() {
            try {
                if (gui.getProject() != null && gui.getImageData() != null) {
                    @SuppressWarnings("unchecked")
                    Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
                    ProjectImageEntry<BufferedImage> e = project.getEntry(gui.getImageData());
                    if (e != null) {
                        return e.getImageName();
                    }
                }
            } catch (Exception ignore) {
                // name is for the log only
            }
            return "<open image>";
        }

        /**
         * Gets the default sample name from the current image.
         * Uses the actual image file name, not metadata which may be project name.
         */
        private String getDefaultSampleName() {
            String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
            if (imageName != null) {
                return imageName;
            }
            return "Sample_" + System.currentTimeMillis();
        }

        /**
         * Initializes workflow state from the consolidated dialog config.
         */
        private CompletableFuture<WorkflowState> initializeFromConfig(ExistingImageAcquisitionConfig config) {
            if (config == null) {
                // Explicit cancellation so handleError is the single
                // workflow terminal, not the null-state propagation pattern. The
                // .exceptionally chain treats CancellationException as user cancel
                // (logs "Workflow cancelled by user" without an error dialog).
                return CompletableFuture.failedFuture(
                        new CancellationException("Acquisition configuration dialog canceled"));
            }

            logger.info("Initializing workflow from consolidated config");

            // Capture the config so a SETUP_ONLY run can hand it to the acquire pass.
            this.capturedConfig = config;

            // Create sample setup result
            state.sample = new SampleSetupResult(
                    config.sampleName(),
                    config.projectsFolder(),
                    config.modality(),
                    config.objective(),
                    config.detector());

            // Store alignment choice
            state.alignmentChoice = new AlignmentSelectionController.AlignmentChoice(
                    config.useExistingAlignment(),
                    config.selectedTransform(),
                    false // Not auto-selected since user explicitly chose
                    );

            // Store hardware selections
            state.modality = config.modality();
            state.objective = config.objective();
            state.detector = config.detector();

            // Store refinement choice
            state.refinementChoice = convertRefinementChoice(config.refinementChoice());

            // Note: Green box params are handled by ExistingAlignmentPath, not stored here

            // Store angle + channel-intensity overrides + focus channel + AF strategy
            state.angleOverrides = config.angleOverrides();
            state.channelIntensityOverrides =
                    config.channelIntensityOverrides() == null ? Map.of() : config.channelIntensityOverrides();
            state.focusChannelId = config.focusChannelId();
            state.dedicatedFocusChannel = config.dedicatedFocusChannel();
            state.afStrategy = config.afStrategy();
            state.innerAxis = config.innerAxis();
            state.saveWorkflowOnly = qupath.ext.qpsc.controller.chain.SaveWorkflowRequest.take();

            // Store whether this is an existing project
            state.isExistingProject = config.isExistingProject();

            // Store JAI camera white balance settings
            state.enableWhiteBalance = config.enableWhiteBalance();
            state.perAngleWhiteBalance = config.perAngleWhiteBalance();
            state.wbMode = config.wbMode();
            state.saveRawTiles = config.saveRawTiles();

            // Store stitched-output grouping (channel split + organization).
            state.splitChannelIds = config.splitChannelIds() == null ? java.util.Set.of() : config.splitChannelIds();
            state.alignmentChannelIds =
                    config.alignmentChannelIds() == null ? java.util.List.of() : config.alignmentChannelIds();
            state.stitchingOrganization = config.stitchingOrganization() == null
                    ? qupath.ext.qpsc.service.OutputFormat.OME_SINGLE
                    : config.stitchingOrganization();

            // Re-fetch annotations for the selected classes from the current image.
            // The annotation dialog loaded them earlier but they weren't passed through
            // the config record -- re-read them from the hierarchy using the stored classes.
            if (state.selectedAnnotationClasses != null
                    && !state.selectedAnnotationClasses.isEmpty()
                    && (state.annotations == null || state.annotations.isEmpty())) {
                state.annotations = AnnotationHelper.getCurrentValidAnnotations(gui, state.selectedAnnotationClasses);
                logger.info(
                        "Loaded {} annotations for selected classes: {}",
                        state.annotations.size(),
                        state.selectedAnnotationClasses);
            }

            logger.info(
                    "Config initialized: sample={}, modality={}, useExisting={}, refinement={}, wbMode={}, annotations={}",
                    config.sampleName(),
                    config.modality(),
                    config.useExistingAlignment(),
                    config.refinementChoice(),
                    config.wbMode(),
                    state.annotations != null ? state.annotations.size() : 0);

            return CompletableFuture.completedFuture(state);
        }

        /**
         * Converts the dialog's refinement choice to the workflow's enum.
         */
        private RefinementSelectionController.RefinementChoice convertRefinementChoice(RefinementChoice choice) {
            return switch (choice) {
                case NONE -> RefinementSelectionController.RefinementChoice.NONE;
                case SINGLE_TILE -> RefinementSelectionController.RefinementChoice.SINGLE_TILE;
                case MULTI_TILE -> RefinementSelectionController.RefinementChoice.MULTI_TILE;
                case CLICK_POSITION -> RefinementSelectionController.RefinementChoice.CLICK_POSITION;
                case FULL_MANUAL -> RefinementSelectionController.RefinementChoice.FULL_MANUAL;
            };
        }

        /**
         * Whether a saved per-slide alignment puts this slide's image center outside the slot
         * it is mounted in now (nearer another slot of the holder). False outside a multi-slide
         * batch, or when the image size or the transform is unavailable.
         */
        private boolean savedAlignmentPlacesSlideInAnotherSlot(WorkflowState state, AffineTransform saved) {
            if (saved == null || state.slotCenterStageXY == null || state.neighborSlotCenterStageXY == null) {
                return false;
            }
            var imageData = gui.getImageData();
            if (imageData == null) {
                return false;
            }
            var server = imageData.getServer();
            java.awt.geom.Point2D centre = saved.transform(
                    new java.awt.geom.Point2D.Double(server.getWidth() / 2.0, server.getHeight() / 2.0), null);
            double[] at = {centre.getX(), centre.getY()};
            if (WorkflowHelpers.withinSlot(at, state.slotCenterStageXY, state.neighborSlotCenterStageXY)) {
                return false;
            }
            logger.warn(
                    "Saved alignment for '{}' puts the slide's center at stage ({}, {}), outside its slot"
                            + " (slot center ({}, {})): it was measured with the slide mounted elsewhere."
                            + " Aligning this slide fresh instead.",
                    state.sample,
                    String.format("%.0f", at[0]),
                    String.format("%.0f", at[1]),
                    String.format("%.0f", state.slotCenterStageXY[0]),
                    String.format("%.0f", state.slotCenterStageXY[1]));
            return true;
        }

        /**
         * Checks for existing slide-specific alignment.
         */
        private CompletableFuture<WorkflowState> checkExistingSlideAlignment(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            if (forceFreshAlignment) {
                // Multi-slide batch: a slide's position depends on its current mount (slot,
                // orientation), so a saved per-slide alignment -- even for this same slide from
                // a standard single-slide layout -- must NOT be trusted. Skip the lookup (and
                // the cross-scope compose) entirely; useExistingSlideAlignment stays false, so
                // routeSubWorkflow goes to a fresh alignment path that re-derives the position
                // and overwrites the stale JSON. Per the batch design: Tier-2 per-slide
                // alignment is re-derived every run, never reused.
                logger.info("Force-fresh alignment: not trusting any saved per-slide alignment; "
                        + "re-deriving this slide's position for its current mount");
                return CompletableFuture.completedFuture(state);
            }

            logger.info("Checking for existing slide-specific alignment");

            return AlignmentHelper.checkForSlideAlignment(gui, state.sample).thenApply(slideResult -> {
                if (slideResult != null && savedAlignmentPlacesSlideInAnotherSlot(state, slideResult.getTransform())) {
                    // Same outcome as force-fresh: no saved alignment, fresh alignment from the
                    // slot center, which then overwrites the stale JSON.
                    return state;
                }
                if (slideResult != null) {
                    state.useExistingSlideAlignment = true;
                    // The transform is in the pixel frame of the entry the workflow runs
                    // on; used as-is, no flip bake (see processSlideSpecificAlignment).
                    state.transform = slideResult.getTransform();
                    state.alignmentConfidence = slideResult.getConfidence();
                    state.alignmentSource = slideResult.getSource();
                    logger.info(
                            "Found slide-specific alignment - confidence: {}",
                            String.format("%.2f", state.alignmentConfidence));
                    // Reuse the persisted focus-Z seed (if any) so the first-annotation AF
                    // starts near focus instead of re-measuring from scratch -- a real saving
                    // at high magnification. Only when not already seeded in memory (the
                    // two-pass acquire pass sets seedZ from the same-session setup first). The
                    // seed is a bounded hint; AcquisitionManager's clamp degrades a stale value
                    // to normal AF. Same lookup key checkForSlideAlignment used to load the JSON.
                    if (state.seedZ == null) {
                        try {
                            Project<BufferedImage> proj = gui.getProject();
                            String imgName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
                            String key = (proj != null && imgName != null)
                                    ? AlignmentHelper.resolveMacroLookupKey(proj, gui.getImageData(), imgName)
                                    : null;
                            Double savedZ = key != null ? AffineTransformManager.loadSlideFocusZ(proj, key) : null;
                            if (savedZ != null) {
                                state.seedZ = savedZ;
                                logger.info(
                                        "Reusing saved focus Z={} um to seed first-annotation AF",
                                        String.format("%.2f", savedZ));
                            }
                        } catch (Exception e) {
                            logger.debug("Could not load saved focus Z for reuse seed: {}", e.getMessage());
                        }
                    }
                    return state;
                }
                // No per-slide alignment for the active scope. A scanner preset for THIS
                // microscope chosen in the dialog is the direct route (green box on the macro,
                // then the operator's refinement); composing another microscope's per-slide
                // file through the macro frame is only the fallback when there is none. Composing
                // first would acquire through another scope's file and switch off the
                // Single-tile refinement.
                AffineTransformManager.TransformPreset chosen =
                        state.alignmentChoice != null && state.alignmentChoice.useExistingAlignment()
                                ? state.alignmentChoice.selectedTransform()
                                : null;
                String active = MicroscopeConfigManager.getInstance(
                                QPPreferenceDialog.getMicroscopeConfigFileProperty())
                        .getMicroscopeName();
                if (chosen != null && active != null && active.equals(chosen.getMicroscope())) {
                    logger.info(
                            "No per-slide alignment for '{}'; using the selected scanner preset '{}' for this "
                                    + "microscope (green box + refinement), not another microscope's per-slide file",
                            active,
                            chosen.getName());
                    return state;
                }
                // Check whether one exists for a *different* scope that we can route through
                // the macro frame to here.
                tryComposeCrossScopeAlignment(state);
                if (state.crossScope) {
                    // Surface the cross-scope decision so the operator
                    // can opt out before tiles get created against an approximate transform.
                    if (!confirmCrossScopeAlignment(state)) {
                        // Throw rather than return null so handleError is the
                        // single workflow terminal.
                        throw new CancellationException("User canceled cross-scope alignment");
                    }
                    // Refinement on the *target* scope mis-frames the
                    // composed transform's expected pixel input (the source per-slide
                    // alignment was built in the source scope's frame, not this one).
                    // Auto-downgrade so single-tile / full-manual can't silently corrupt
                    // a freshly composed transform. The user is told in the confirmation
                    // dialog and can run Microscope Alignment afterwards for a native
                    // target-scope alignment that future acquisitions can reuse without
                    // composition.
                    if (state.refinementChoice != null
                            && state.refinementChoice != RefinementSelectionController.RefinementChoice.NONE) {
                        logger.info(
                                "Auto-downgrading refinement from {} to NONE for cross-scope acquisition",
                                state.refinementChoice);
                        state.refinementChoice = RefinementSelectionController.RefinementChoice.NONE;
                    }
                }
                return state;
            });
        }

        /**
         * Modal Continue / Cancel confirmation for a freshly composed cross-scope
         * alignment. Returns {@code true} when the user chose to
         * proceed, {@code false} on cancel. Delegates to the shared
         * {@link AlignmentHelper#confirmContinueDialog(String, String, String)}.
         */
        private boolean confirmCrossScopeAlignment(WorkflowState state) {
            String title = "Cross-Scope Alignment Composed";
            String header = "Reusing an alignment from another microscope";
            StringBuilder body = new StringBuilder();
            body.append("No per-slide alignment exists for this microscope.\n");
            body.append("An alignment from a different microscope has been composed\n");
            body.append("through the shared macro frame:\n\n");
            body.append("  ").append(state.alignmentSource).append("\n\n");
            body.append("Cross-scope alignment is approximate. Linear scale and\n");
            body.append("rotation are preserved, but per-tile accuracy depends on\n");
            body.append("how closely both scopes agree on the macro frame.\n\n");
            body.append("Single-tile and full manual refinement are disabled for\n");
            body.append("cross-scope acquisitions -- refinement on the target scope\n");
            body.append("would mis-frame the composed transform.\n\n");
            body.append("Recommended: after acquisition, run Microscope Alignment on\n");
            body.append("this slide to build a native target-scope alignment that\n");
            body.append("future acquisitions can reuse without composition.\n\n");
            body.append("Continue with the cross-scope alignment?");
            return AlignmentHelper.confirmContinueDialog(title, header, body.toString());
        }

        /**
         * Cross-scope path: when no per-slide alignment exists for the active microscope
         * but one was built for another microscope on the same sample, attempt to compose
         * a {@code pixel -> activeStage} transform via the shared macro frame.
         *
         * <p>Mutates {@code state}: on success, sets {@link WorkflowState#useExistingSlideAlignment},
         * {@link WorkflowState#transform}, {@link WorkflowState#crossScope}, and the
         * source/target microscope diagnostics. On failure, leaves state untouched.
         */
        private void tryComposeCrossScopeAlignment(WorkflowState state) {
            try {
                String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                if (configPath == null || configPath.isEmpty()) {
                    return;
                }
                String activeMicroscope =
                        MicroscopeConfigManager.getInstance(configPath).getMicroscopeName();
                if (activeMicroscope == null || activeMicroscope.isEmpty() || "Unknown".equals(activeMicroscope)) {
                    return;
                }
                Project<BufferedImage> project = gui.getProject();
                if (project == null || project.getPath() == null) {
                    return;
                }
                String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
                if (imageName == null) {
                    return;
                }
                // Resolve to the parent macro entry name via base_image metadata so a sub-image
                // entry's name doesn't get used to pull in unrelated sub-image alignments.
                String lookupKey = AlignmentHelper.resolveMacroLookupKey(project, gui.getImageData(), imageName);
                java.io.File projectDir = project.getPath().toFile().getParentFile();
                List<AffineTransformManager.SlideAlignmentRecord> records =
                        AffineTransformManager.loadAllSlideAlignmentsFromDirectory(projectDir, lookupKey);
                if (records.isEmpty()) {
                    return;
                }

                // Deterministic candidate order: newest file wins on ties.
                // Filesystem order would let two operators on the same project see different
                // cross-scope compositions chosen. Sort by lastModified desc and log the
                // sorted list so field diagnostics can confirm which candidate won.
                records = new ArrayList<>(records);
                records.sort((a, b) ->
                        Long.compare(b.getFile().lastModified(), a.getFile().lastModified()));
                if (logger.isInfoEnabled()) {
                    StringBuilder sb = new StringBuilder("Cross-scope candidates (newest first):");
                    for (AffineTransformManager.SlideAlignmentRecord r : records) {
                        sb.append("\n  ")
                                .append(r.getFile().getName())
                                .append(" (scope=")
                                .append(r.getMicroscope())
                                .append(", pixelFrame=")
                                .append(r.getPixelFrame())
                                .append(", lastModified=")
                                .append(r.getFile().lastModified())
                                .append(")");
                    }
                    logger.info(sb.toString());
                }

                AffineTransformManager mgr = new AffineTransformManager(new java.io.File(configPath).getParent());

                // Count cross-scope candidates considered so we can surface a
                // non-modal info dialog when records existed but none could compose to
                // the active scope. Pairs with the cross-scope confirmation dialog.
                int crossScopeCandidatesConsidered = 0;
                for (AffineTransformManager.SlideAlignmentRecord record : records) {
                    String sourceMicroscope = record.getMicroscope();
                    if (sourceMicroscope == null || activeMicroscope.equals(sourceMicroscope)) {
                        continue;
                    }
                    crossScopeCandidatesConsidered++;
                    // Cross-scope composition assumes the source record is in macro pixel
                    // coords -- composing a sub-frame transform with a macro-frame preset
                    // produces a shrunk tile grid. The directory
                    // scanner already separates derived/ from flat alignmentFiles/, so
                    // this gate is defense-in-depth against hand-edited or hand-placed
                    // sub-frame files in the flat directory.
                    if (!AffineTransformManager.PIXEL_FRAME_MACRO.equals(record.getPixelFrame())) {
                        logger.warn(
                                "Skipping cross-scope candidate {}: pixelFrame={} (need 'macro')",
                                record.getFile().getName(),
                                record.getPixelFrame());
                        continue;
                    }
                    // Find a (sourceScanner) shared by a preset on the active scope AND a preset
                    // on the source scope. The macro source must agree -- the composition routes
                    // pixels through the shared macro frame.
                    List<String> targetScanners = mgr.getDistinctSourceScannersForMicroscope(activeMicroscope);
                    for (String scanner : targetScanners) {
                        AffineTransformManager.TransformPreset tgtPreset =
                                mgr.getBestPresetForPair(scanner, activeMicroscope);
                        AffineTransformManager.TransformPreset srcPreset =
                                mgr.getBestPresetForPair(scanner, sourceMicroscope);
                        if (tgtPreset == null || srcPreset == null) continue;
                        if (!tgtPreset.hasFlipState() || !srcPreset.hasFlipState()) continue;
                        try {
                            AffineTransform composed =
                                    CrossScopeTransformBuilder.compose(record.getTransform(), srcPreset, tgtPreset);
                            state.useExistingSlideAlignment = true;
                            state.transform = composed;
                            state.crossScope = true;
                            state.crossScopeSourceMicroscope = sourceMicroscope;
                            state.alignmentConfidence = 0.7;
                            state.alignmentSource = String.format(
                                    "Cross-scope %s -> %s via %s (src=%s, tgt=%s)",
                                    sourceMicroscope,
                                    activeMicroscope,
                                    scanner,
                                    srcPreset.getName(),
                                    tgtPreset.getName());
                            logger.info(
                                    "Cross-scope alignment composed: {} -> {} via {} (source per-slide file: {})",
                                    sourceMicroscope,
                                    activeMicroscope,
                                    scanner,
                                    record.getFile().getName());
                            return;
                        } catch (Exception e) {
                            logger.warn(
                                    "Cross-scope compose failed for src='{}' tgt='{}' scanner='{}': {}",
                                    srcPreset.getName(),
                                    tgtPreset.getName(),
                                    scanner,
                                    e.getMessage());
                        }
                    }
                }
                // Non-modal info dialog when records existed for other scopes but
                // none could compose. Pairs with the cross-scope confirmation dialog. Skipped when
                // there were zero cross-scope candidates -- silence is correct there
                // (this is the common "fresh project on this scope" case).
                if (crossScopeCandidatesConsidered > 0 && !state.crossScope) {
                    final int considered = crossScopeCandidatesConsidered;
                    Platform.runLater(() -> Dialogs.showInfoNotification(
                            "No Cross-Scope Alignment Available",
                            considered
                                    + " per-slide alignment(s) from other microscopes were "
                                    + "considered, but none could be composed through a shared "
                                    + "scanner preset to the active scope. Manual alignment will "
                                    + "be required."));
                }
            } catch (Exception e) {
                logger.warn("Cross-scope alignment probe failed: {}", e.getMessage(), e);
            }
        }

        /**
         * Routes to the appropriate sub-workflow based on selections.
         * All paths delegate to the existing working implementations.
         *
         * <p>When a slide-specific alignment exists (including refined
         * alignments), we always use it as the starting point -- unless the user
         * explicitly requested a full manual re-alignment. This ensures that
         * single-tile refinement builds on top of the saved refined transform
         * instead of discarding it and recomputing from green-box detection.</p>
         */
        private CompletableFuture<WorkflowState> routeSubWorkflow(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            // Sub-acquisitions take priority over slide-specific alignment. Their
            // pixel coords are in the camera's pixel frame, while the slide-specific
            // alignment (resolved via base_image) is the parent
            // macro's transform in macro pixel coords. Applying the macro transform
            // to sub-image annotation coords shrinks every stage move by
            // camera_px / macro_px. Sub-image annotations always go through offset-based
            // targeting, which builds a fresh sub-image-pixel -> stage transform
            // from xy_offset + pixel size.
            if (isSubAcquisition()) {
                logger.info("Routing to sub-acquisition offset-based targeting path");
                return processSubAcquisitionPath(state);
            }

            // Multi-slide batch: force a fresh MANUAL (landmark) alignment. The saved
            // per-slide alignment was already skipped (checkExistingSlideAlignment), and we
            // deliberately do NOT use the existing-alignment / SIFT / green-box path either:
            // that path assumes the macro sits in its canonical scanner orientation and maps
            // it via a preset built for a standard layout, so it mis-places (and mis-orients)
            // a slide mounted in the holder. Only landmark alignment -- where the operator
            // drives to the tissue's actual stage positions -- captures the slide's true
            // position AND rotation for its current mount.
            if (forceFreshAlignment) {
                // "Fresh" means: do NOT reuse a SAVED per-slide alignment (already skipped in
                // checkExistingSlideAlignment). It does NOT mean skip the green-box path. The
                // green-box + scanner-preset path re-detects EACH slide's tissue green box on
                // its own macro -- every slide's tissue sits in a different place, so this is
                // essential; it is what actually locates the tissue. The preset gives the
                // Ocus40->PPM orientation/scale; the per-slot stage offset (the preset was
                // calibrated at one holder position) is then corrected by the operator-selected
                // single-tile refinement in handleRefinement. Only fall back to the 3-point
                // manual landmark when there is no usable scanner preset (no macro / no preset).
                if (state.alignmentChoice != null
                        && state.alignmentChoice.useExistingAlignment()
                        && state.alignmentChoice.selectedTransform() != null) {
                    logger.info("Force-fresh alignment: green-box + preset path (re-detects the tissue green box "
                            + "per slide); single-tile refinement then corrects the per-slot offset");
                    reassertIntendedSlotEntry();
                    return processExistingAlignmentPath(state);
                }
                logger.info("Force-fresh alignment: no usable scanner preset -- falling back to MANUAL landmark "
                        + "alignment (the 3 measured points solve position AND rotation for the current mount)");
                reassertIntendedSlotEntry();
                return processManualAlignmentPath(state);
            }

            // If we have a slide-specific alignment (including refined ones),
            // use it directly -- unless the user wants a full manual re-alignment.
            // SINGLE_TILE and MULTI_TILE refinement are handled later in handleRefinement()
            // and need the saved transform as their starting point.
            if (state.useExistingSlideAlignment
                    && state.refinementChoice != RefinementSelectionController.RefinementChoice.FULL_MANUAL) {
                logger.info(
                        "Using slide-specific alignment (refinement={}) - delegating to existing workflow logic",
                        state.refinementChoice);
                return processSlideSpecificAlignment(state);
            }

            // Route based on alignment choice - both delegate to working implementations
            if (state.alignmentChoice != null && state.alignmentChoice.useExistingAlignment()) {
                logger.info("Routing to existing alignment path");
                return processExistingAlignmentPath(state);
            } else {
                logger.info("Routing to manual alignment path");
                return processManualAlignmentPath(state);
            }
        }

        /**
         * Processes slide-specific alignment (fast path when alignment already exists).
         * Reuses the working workflow logic for proper image validation and annotation handling.
         */
        private CompletableFuture<WorkflowState> processSlideSpecificAlignment(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            logger.info("Processing slide-specific alignment with existing transform");

            // setCurrentTransform is intentionally deferred until after
            // validateAndFlipIfNeeded succeeds (see the .thenApply below): installing it
            // earlier would let a Live Viewer click read an unvalidated transform.
            // Cleanup clears the singleton, so the window is closed at both ends
            // (install only after validation passes; clear on any cleanup or error).

            // Delegate to ProjectHelper for proper project setup
            return ProjectHelper.setupProject(gui, state.sample, state.annotationPreservation)
                    .thenCompose(projectInfo -> {
                        if (projectInfo == null) {
                            throw new RuntimeException("Project setup failed");
                        }
                        state.projectInfo = projectInfo;

                        // Validate and flip image if needed (important for correct coordinates).
                        // Pass the active preset's flip state explicitly -- the 3-arg overload
                        // calls FlipResolver(null,null,null) which defaults to (false,false), so
                        // the workflow would never auto-open or create the flipped duplicate even
                        // when the saved alignment was built in a flipped frame, and a transform
                        // built in the flipped-X frame would send the stage to the X-mirror of
                        // the intended location.
                        @SuppressWarnings("unchecked")
                        Project<BufferedImage> project = (Project<BufferedImage>) projectInfo.getCurrentProject();
                        if (state.crossScope) {
                            // Cross-scope: the composed transform consumes pixel coords in the
                            // open entry's current frame (the source per-slide alignment was built
                            // against this same entry on the source microscope). Flipping to match
                            // the *target* preset would mis-frame the composed transform's input.
                            logger.info(
                                    "Cross-scope alignment in use ({}); skipping flip swap and preset-frame verify",
                                    state.alignmentSource);
                            return CompletableFuture.completedFuture(true);
                        }
                        AffineTransformManager.TransformPreset presetForFlip =
                                state.alignmentChoice != null ? state.alignmentChoice.selectedTransform() : null;
                        boolean requiresFlipX = FlipResolver.resolveFlipX(null, presetForFlip, null);
                        boolean requiresFlipY = FlipResolver.resolveFlipY(null, presetForFlip, null);
                        String sampleNameForFlip = state.sample != null ? state.sample.sampleName() : null;
                        return ImageFlipHelper.validateAndFlipIfNeeded(
                                        gui, project, sampleNameForFlip, requiresFlipX, requiresFlipY)
                                .thenApply(validated -> {
                                    // Post-swap verification: confirm the open entry's pixel frame
                                    // actually matches the saved alignment's expected frame. The saved
                                    // per-slide fullRes->stage transform was built in the flip frame
                                    // of whatever entry was open at save time; running acquisition
                                    // from a mismatched frame produces an X-mirrored stage target
                                    // (Go-to-Centroid on the unflipped entry
                                    // lands at the X-mirror of where the same annotation lands on
                                    // the flipped duplicate, and acquisition follows the same wrong
                                    // path). validateAndFlipIfNeeded is supposed to swap to the
                                    // flipped entry but the swap can race the worker thread that
                                    // reads gui.getImageData() downstream.
                                    if (validated) {
                                        // No flip bake. The per-slide alignment JSON stores the
                                        // transform in the pixel frame of the entry the workflow
                                        // runs on -- the flipped sibling for flip-needing scopes,
                                        // the base otherwise -- because saveRefinedAlignment /
                                        // ManualAlignmentPath / ExistingAlignmentPath all write it
                                        // back from that same entry. validateAndFlipIfNeeded has
                                        // just put us on that entry, so the loaded transform is
                                        // used as-is. Baking a flip delta here would double-flip a
                                        // correct transform and drive the stage to the X/Y mirror
                                        // (tile selected lower-left, stage jumps upper-right). The Stage Map /
                                        // Go-to-Centroid path also
                                        // uses this transform raw for these JSONs.
                                        // Install the transform only after validation passes.
                                        MicroscopeController.getInstance().setCurrentTransform(state.transform);
                                    }
                                    return validated;
                                });
                    })
                    .thenCompose(validated -> {
                        if (!validated) {
                            throw new RuntimeException("Image validation failed");
                        }

                        // Pixel size for tiling. The macro pixel size is NOT needed here: this path
                        // already has a fullRes->stage transform, and tiling uses the camera FOV +
                        // the open image's own calibration (createTilesForAnnotations ignores this
                        // value). Resolve from the image so a missing legacy preference cannot crash
                        // acquisition ("Macro image pixel size is not set" in multi-slide runs).
                        state.pixelSize = resolveTilingPixelSize();

                        // Use selected classes or preferences
                        state.selectedAnnotationClasses =
                                (state.selectedAnnotationClasses != null && !state.selectedAnnotationClasses.isEmpty())
                                        ? state.selectedAnnotationClasses
                                        : PersistentPreferences.getSelectedAnnotationClasses();

                        // CRITICAL: clear any annotations cached from the config dialog. Those
                        // were captured against the UNFLIPPED base entry (state.annotations is
                        // populated at config-dialog return, before validateAndFlipIfNeeded
                        // switches the open entry to the flipped sibling). If we left them in
                        // place, ensureAnnotationsExist short-circuits on `state.annotations !=
                        // null && !isEmpty`, and downstream tile creation reads ROI bounds from
                        // PathObjects that belong to the unflipped base's hierarchy. The
                        // resulting tiles get added to the flipped sibling's hierarchy at
                        // unflipped-frame coordinates -- i.e. at the XY-mirror of where the
                        // (correctly flipped) annotations actually are. User-visible symptom:
                        // "annotations in the right place, tiles somewhere else, not near
                        // the annotations." Force the re-read against the current hierarchy.
                        state.annotations = null;

                        // Use the new dialog-based annotation handling (non-blocking)
                        return ensureAnnotationsExist(state);
                    })
                    .thenApply(finalState -> {
                        logger.info(
                                "Slide-specific alignment ready with {} annotations", finalState.annotations.size());
                        return finalState;
                    });
        }

        /**
         * Resolves a pixel size for the acquire / tiling path from the open image itself.
         *
         * <p>This does not read the "Macro image pixel size in microns" preference, which would throw
         * when unset and is not consumed here: once a {@code fullRes->stage} alignment
         * transform exists -- which is the case in every path that calls this (an already-loaded
         * slide-specific alignment, or a sub-acquisition offset transform) -- tiling needs only the
         * camera FOV and the open image's own pixel calibration. {@code createTilesForAnnotations}'s
         * macro-pixel-size argument is explicitly unused (see {@link TileHelper}), and
         * {@code buildOffsetBasedTransform} reads the pixel size straight from the image server.
         *
         * <p>So we read the open image's full-res pixel size (never throwing on a calibrated image),
         * purely to keep {@code state.pixelSize} a real, positive value for downstream logging /
         * bounds guards. The true macro pixel size is only needed by the <em>alignment</em> paths
         * ({@code ManualAlignmentPath} / {@code ExistingAlignmentPath}), which take it as an explicit
         * argument -- not from here.
         */
        private double resolveTilingPixelSize() {
            return WorkflowHelpers.resolveFullResPixelSize(gui, 1.0);
        }

        /**
         * Processes the existing alignment path (green box detection, transform creation, etc.).
         * Delegates to the existing working ExistingAlignmentPath class.
         */
        private CompletableFuture<WorkflowState> processExistingAlignmentPath(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            logger.info("Delegating to ExistingAlignmentPath for transform pipeline");

            // Delegate to the existing working implementation
            return new ExistingAlignmentPath(gui, state).execute().thenApply(legacyState -> {
                if (legacyState == null) {
                    // ExistingAlignmentPath returned null (e.g. no macro image, user canceled).
                    // Explicit cancellation routes through handleError instead of
                    // propagating null through the chain.
                    throw new CancellationException("ExistingAlignmentPath canceled (no macro / user cancel)");
                }
                // Copy back relevant state from the working implementation
                state.transform = legacyState.transform;
                state.annotations = legacyState.annotations;
                state.projectInfo = legacyState.projectInfo;
                state.pixelSize = legacyState.pixelSize;
                return state;
            });
        }

        /**
         * Processes the manual alignment path.
         * Delegates to the existing working ManualAlignmentPath class.
         */
        private CompletableFuture<WorkflowState> processManualAlignmentPath(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            logger.info("Delegating to ManualAlignmentPath for alignment");

            // Delegate to the existing working implementation
            return new ManualAlignmentPath(gui, state).execute().thenApply(legacyState -> {
                // Copy back relevant state
                state.transform = legacyState.transform;
                state.annotations = legacyState.annotations;
                state.projectInfo = legacyState.projectInfo;
                state.pixelSize = legacyState.pixelSize;
                return state;
            });
        }

        /**
         * Checks whether the current image is a sub-acquisition (derived from a parent
         * image with known stage coordinates). Sub-acquisitions have xy_offset metadata
         * and a base_image that differs from their own name.
         */
        @SuppressWarnings("unchecked")
        private boolean isSubAcquisition() {
            if (gui.getProject() == null || gui.getImageData() == null) {
                return false;
            }
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
            return ImageMetadataManager.isSubAcquisition(project.getEntry(gui.getImageData()));
        }

        /**
         * Processes a sub-acquisition image using offset-based targeting.
         *
         * <p>Sub-acquisitions already know their physical stage position (stored as
         * xy_offset metadata). The pixel-to-stage transform is computed directly from:
         * <ul>
         *   <li>xy_offset (annotation top-left in stage micrometers)</li>
         *   <li>pixel size (from image calibration)</li>
         *   <li>half-FOV correction (tile grid starts half a FOV before annotation edge)</li>
         *   <li>flip correction (if image is displayed flipped via TransformedServer)</li>
         * </ul>
         *
         * <p>This bypasses the macro image / green box detection pipeline entirely,
         * enabling acquisition from any depth of sub-acquisition chain (A -> B -> C -> D).
         */
        private CompletableFuture<WorkflowState> processSubAcquisitionPath(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            // Catch missing sample early with a clear message rather than
            // letting setupProject NPE on state.sample.projectsFolder(). The check
            // is defensive -- initializeFromConfig populates state.sample -- but the
            // resulting error is much clearer than the downstream NPE.
            if (state.sample == null) {
                CompletableFuture<WorkflowState> failed = new CompletableFuture<>();
                failed.completeExceptionally(
                        new IllegalStateException("processSubAcquisitionPath: state.sample is null -- "
                                + "initializeFromConfig did not run or returned null state. "
                                + "This is a workflow-chain bug, not a user error."));
                return failed;
            }

            logger.info("Processing sub-acquisition with offset-based targeting");

            // Read metadata from current entry BEFORE project setup / flip validation,
            // since those steps may switch to a different entry (TransformedServer).
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) gui.getProject();
            ProjectImageEntry<BufferedImage> entry = project.getEntry(gui.getImageData());

            // Cross-scope sub-image gate. The sub-image's xy_offset
            // is in the ACQUIRING scope's stage frame -- meaningless on any other
            // microscope. Refuse the acquisition before any stage motion. Falls back
            // to the derived alignment JSON's filename when the per-entry field is
            // missing (older sub-images).
            String acquiredOn = ImageMetadataManager.getAcquiredOnMicroscope(entry);
            if (acquiredOn == null || acquiredOn.isEmpty()) {
                String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
                if (imageName != null) {
                    acquiredOn = AffineTransformManager.getDerivedAlignmentMicroscope(project, imageName);
                }
            }
            String activeMicroscope = null;
            try {
                MicroscopeConfigManager mgr = MicroscopeConfigManager.getInstanceIfAvailable();
                if (mgr != null) {
                    String name = mgr.getMicroscopeName();
                    if (name != null && !name.isEmpty() && !"Unknown".equals(name)) {
                        activeMicroscope = name;
                    }
                }
            } catch (Exception ignore) {
            }
            if (acquiredOn != null && activeMicroscope != null && !acquiredOn.equals(activeMicroscope)) {
                logger.error(
                        "Refusing sub-image acquisition: entry acquired on '{}' but active scope is '{}'",
                        acquiredOn,
                        activeMicroscope);
                showSubImageCrossScopeMismatchDialog(acquiredOn, activeMicroscope, entry.getImageName());
                CompletableFuture<WorkflowState> cancelled = new CompletableFuture<>();
                cancelled.completeExceptionally(
                        new CancellationException("Sub-image acquired on a different microscope"));
                return cancelled;
            }
            if (acquiredOn == null) {
                logger.warn(
                        "Sub-image cross-scope gate: open entry '{}' has no acquired_on_microscope metadata "
                                + "and no derived alignment JSON exposing one; proceeding without the gate.",
                        entry.getImageName());
            }

            double[] xyOffset = ImageMetadataManager.getXYOffset(entry);
            boolean[] entryParity = ImageMetadataManager.bakedParity(entry);
            boolean flipX = entryParity[0];
            boolean flipY = entryParity[1];
            String entryModality = entry.getMetadata().get(ImageMetadataManager.MODALITY);
            String entryObjective = entry.getMetadata().get(ImageMetadataManager.OBJECTIVE);
            String entryDetector = ImageMetadataManager.getDetectorId(entry);

            logger.info(
                    "Sub-acquisition metadata: offset=({}, {}), flip=({}, {}), modality={}, objective={}, detector={}",
                    xyOffset[0],
                    xyOffset[1],
                    flipX,
                    flipY,
                    entryModality,
                    entryObjective,
                    entryDetector);

            // Missing entry-objective is a hard cancel. buildOffsetBasedTransform
            // falls back to MicroscopeController.getCameraFOV() (live MM state) when the
            // entry's objective metadata is null, silently producing a half-FOV correction
            // based on whatever objective MM happens to be on -- which may not match the
            // saved sub-image. Refuse the acquisition rather than risk a half-FOV shift.
            if (entryObjective == null || entryObjective.isEmpty()) {
                logger.error(
                        "Refusing sub-image acquisition: entry '{}' has no 'objective' metadata; "
                                + "cannot compute the half-FOV correction safely",
                        entry.getImageName());
                showMissingEntryObjectiveDialog(entry.getImageName());
                CompletableFuture<WorkflowState> cancelled = new CompletableFuture<>();
                cancelled.completeExceptionally(
                        new CancellationException("Sub-image entry missing objective metadata"));
                return cancelled;
            }

            // Entry-objective vs wizard-objective advisory. The entry's objective
            // drives the half-FOV correction in buildOffsetBasedTransform; the wizard's
            // objective drives the tile grid. A mismatch shifts tiles by half the
            // FOV-delta with no warning. Continue/Cancel advisory before any stage motion.
            if (state.objective != null
                    && !state.objective.equals(entryObjective)
                    && !confirmContinueWithEntryObjectiveMismatch(
                            entry.getImageName(), entryObjective, state.objective)) {
                logger.info("User canceled at sub-image entry-objective mismatch advisory");
                CompletableFuture<WorkflowState> cancelled = new CompletableFuture<>();
                cancelled.completeExceptionally(new CancellationException("Sub-image entry-objective mismatch"));
                return cancelled;
            }

            // Delegate to ProjectHelper for proper project setup
            return ProjectHelper.setupProject(gui, state.sample, state.annotationPreservation)
                    .thenApply(projectInfo -> {
                        if (projectInfo == null) {
                            throw new RuntimeException("Project setup failed");
                        }
                        state.projectInfo = projectInfo;
                        return state;
                    })
                    .thenCompose(s -> {
                        // No validateAndFlipIfNeeded for sub-images: the sub-image
                        // pyramid is already in the active scope's stage-aligned
                        // frame (the stitcher baked any flip into TileConfiguration),
                        // and sub-image entries do not have flipped siblings. The
                        // (source_scanner, target_microscope) preset flip is a
                        // property of the parent macro -- not of the sub-image's
                        // own pixel coordinates. The flipX/flipY metadata read
                        // above is the sub-image's stage-relative orientation and
                        // is folded into the offset-based transform below.
                        AffineTransform transform = buildOffsetBasedTransform(
                                xyOffset, flipX, flipY, entryModality, entryObjective, entryDetector);

                        state.transform = transform;
                        MicroscopeController.getInstance().setCurrentTransform(transform);
                        logger.info("Offset-based transform created for sub-acquisition");

                        // Tiling pixel size from the image (macro pixel size not needed; the
                        // offset-based transform above already read the image calibration directly).
                        state.pixelSize = resolveTilingPixelSize();

                        // Use selected classes or preferences
                        state.selectedAnnotationClasses =
                                (state.selectedAnnotationClasses != null && !state.selectedAnnotationClasses.isEmpty())
                                        ? state.selectedAnnotationClasses
                                        : PersistentPreferences.getSelectedAnnotationClasses();

                        return ensureAnnotationsExist(state);
                    })
                    .thenApply(finalState -> {
                        logger.info("Sub-acquisition path ready with {} annotations", finalState.annotations.size());
                        return finalState;
                    });
        }

        /**
         * Builds an AffineTransform that maps the current image's pixel coordinates
         * to stage micrometers, using the sub-acquisition's offset metadata.
         *
         * <p>The transform accounts for:
         * <ul>
         *   <li>Image origin = xy_offset - half_FOV (tile grid starts half a FOV before annotation edge)</li>
         *   <li>Pixel scaling from image calibration</li>
         *   <li>Flip correction when the image is displayed via TransformedServer</li>
         * </ul>
         */
        private AffineTransform buildOffsetBasedTransform(
                double[] xyOffset, boolean flipX, boolean flipY, String modality, String objective, String detector) {

            double pixelSize =
                    gui.getImageData().getServer().getPixelCalibration().getAveragedPixelSizeMicrons();
            int width = gui.getImageData().getServer().getWidth();
            int height = gui.getImageData().getServer().getHeight();

            if (Double.isNaN(pixelSize) || pixelSize <= 0) {
                throw new IllegalStateException("Image has no valid pixel calibration");
            }

            logger.info("Building offset-based transform: pixelSize={} um, image={}x{}", pixelSize, width, height);

            // Get half-FOV correction.
            // xy_offset is the annotation top-left in stage microns, but the tile grid
            // (and thus the stitched image origin) starts half a FOV before the annotation edge.
            // Prefer config-based FOV (uses the metadata's objective/detector) over live socket
            // query (which returns the CURRENT hardware state, which may differ).
            double halfFovX = 0;
            double halfFovY = 0;
            try {
                MicroscopeController mc = MicroscopeController.getInstance();
                if (mc != null && modality != null && objective != null && detector != null) {
                    double[] fov = mc.getCameraFOVFromConfig(modality, objective, detector);
                    halfFovX = fov[0] / 2.0;
                    halfFovY = fov[1] / 2.0;
                    logger.info("Half-FOV correction from config: ({}, {}) um", halfFovX, halfFovY);
                } else if (mc != null && mc.isConnected()) {
                    double[] fov = mc.getCameraFOV();
                    halfFovX = fov[0] / 2.0;
                    halfFovY = fov[1] / 2.0;
                    logger.info("Half-FOV correction from socket: ({}, {}) um", halfFovX, halfFovY);
                }
            } catch (Exception e) {
                logger.warn("Could not get FOV for half-FOV correction: {}", e.getMessage());
                logger.warn("Offset-based transform will use raw xy_offset without half-FOV adjustment");
            }

            double imageOriginX = xyOffset[0] - halfFovX;
            double imageOriginY = xyOffset[1] - halfFovY;

            logger.info(
                    "Image origin in stage coords: ({}, {}) um  [offset ({}, {}) - halfFOV ({}, {})]",
                    imageOriginX,
                    imageOriginY,
                    xyOffset[0],
                    xyOffset[1],
                    halfFovX,
                    halfFovY);

            // Build transform: pixel -> stage
            // translate(imageOrigin) * scale(pixelSize) maps unflipped pixels to stage
            AffineTransform pixelToStage = new AffineTransform();
            pixelToStage.translate(imageOriginX, imageOriginY);
            pixelToStage.scale(pixelSize, pixelSize);

            // If the image is flipped (displayed via TransformedServer after validateAndFlipImage),
            // pixel coordinates are in flipped space. Concatenate unflip to map back to original
            // pixel space before applying the scale + translate.
            if (flipX || flipY) {
                AffineTransform unflip = ForwardPropagationWorkflow.createFlip(flipX, flipY, width, height);
                pixelToStage.concatenate(unflip);
                logger.info("Applied flip correction: flipX={}, flipY={}", flipX, flipY);
            }

            // Validate: transform image corners and log for debugging
            double[] topLeft = {0, 0};
            double[] bottomRight = {width, height};
            double[] stageTopLeft = new double[2];
            double[] stageBottomRight = new double[2];
            pixelToStage.transform(topLeft, 0, stageTopLeft, 0, 1);
            pixelToStage.transform(bottomRight, 0, stageBottomRight, 0, 1);
            logger.info("Transform validation: pixel(0,0) -> stage({}, {})", stageTopLeft[0], stageTopLeft[1]);
            logger.info(
                    "Transform validation: pixel({},{}) -> stage({}, {})",
                    width,
                    height,
                    stageBottomRight[0],
                    stageBottomRight[1]);

            return pixelToStage;
        }

        /**
         * Handles refinement based on user's choice.
         *
         * <p>Gates pixel-size + camera-ROI validation here, before any refinement work
         * (tile creation, stage motion). Refinement allocates tiles using the wizard's
         * objective/detector FOV; if MicroManager is on a different objective, the FOV is
         * wrong and {@link qupath.ext.qpsc.acquisition.TilingUtilities} throws an opaque
         * "too many tiles" error 60+ seconds in. The wizard now runs the same check at
         * launch time, but this gate stays as defense-in-depth for cases where the wizard
         * gate could not run (e.g. MM not connected at wizard time, or MM state changed
         * between wizard and refinement). The pre-acquisition gate further downstream is
         * a third layer of defense for state that changes during refinement.
         */
        /**
         * Confirms this slide's stored alignment against the sample before acquiring on it.
         *
         * <p>Returns null to proceed, or the exception to fail the slide with. Failing is what
         * stops the batch: {@link AlignmentVerificationGate} records why, and the multi-slide
         * driver refuses to start another slide while that is set -- every remaining slide's
         * alignment was measured in the same frame, so they would be wrong the same way.
         *
         * <p>Honors the {@code alignmentCheckMode} preference. {@code warn} measures and
         * reports but acquires anyway, which is the setting to use while learning what the
         * numbers look like on a given rig.
         */
        private CancellationException verifyAlignmentBeforeUnattendedAcquire(WorkflowState state) {
            String checkMode = QPPreferenceDialog.getAlignmentCheckMode();
            if ("off".equalsIgnoreCase(checkMode)) {
                return null;
            }
            if (state.transform == null || state.annotations == null || state.annotations.isEmpty()) {
                logger.info("Alignment check skipped: no transform or no annotations to check against");
                return null;
            }

            double[] fov = resolveFovUm(state);
            if (fov == null) {
                logger.info("Alignment check skipped: the camera field of view could not be resolved");
                return null;
            }

            String slide = state.sample != null ? state.sample.sampleName() : "this slide";

            // Put the camera into the modality's alignment state before any snap. SIFT matches
            // the live frame against the overview, and without this the three snaps use whatever
            // the last step left behind -- on PPM often a near-extinction angle or an exposure
            // from another objective, which fails every point as "insufficient features". The
            // refinement dialogs do this too. Nobody is watching an unattended acquire, so a state we
            // cannot set stops the slide unless the operator chose 'warn'.
            AlignmentLivePrep.Result prep = AlignmentLivePrep.prepare(
                    state.sample != null ? state.sample.modality() : null,
                    state.sample != null ? state.sample.objective() : null,
                    state.sample != null ? state.sample.detector() : null);
            String cameraState = prep.stateApplied().orElse("the current camera state");
            if (!prep.ok()) {
                if ("warn".equalsIgnoreCase(checkMode)) {
                    logger.warn(
                            "Alignment check for {} skipped: the camera could not be set up for it, and the"
                                    + " mode is 'warn', so acquiring anyway: {}",
                            slide,
                            prep.summary());
                    return null;
                }
                String why = "The alignment check could not set up the camera: " + prep.summary();
                logger.error("Alignment check for {} not run: {}", slide, why);
                AlignmentVerificationGate.record(
                        slide,
                        new AlignmentVerification.Verdict(
                                AlignmentVerification.Status.NOT_MEASURED, Double.NaN, 0, 0.0, 0, why, null));
                return new CancellationException("Alignment could not be confirmed for " + slide);
            }

            // A rerun of the batch: an earlier alignment check on this slide measured its focus
            // after the set-up did, so start from that rather than the set-up value.
            Double checkedSeed = newerCheckedSeed(state);
            if (checkedSeed != null) {
                logger.info(
                        "Alignment check for {} starts from the focus the previous check saved: {} um (set-up: {})",
                        slide,
                        String.format(java.util.Locale.ROOT, "%.2f", checkedSeed),
                        state.seedZ == null ? "none" : String.format(java.util.Locale.ROOT, "%.2f", state.seedZ));
                state.seedZ = checkedSeed;
            }

            AlignmentVerification.Verdict verdict = AlignmentVerification.verify(
                    QuPathGUI.getInstance(),
                    state.annotations.get(0),
                    state.transform,
                    state.seedZ,
                    fov[0],
                    fov[1],
                    state.sample != null ? state.sample.modality() : null,
                    state.sample != null ? state.sample.objective() : null,
                    () -> state.cancellationToken != null && state.cancellationToken.isCancelled());

            if (verdict.status() == AlignmentVerification.Status.CANCELED) {
                logger.info("Alignment check for {} canceled; the run stops here", slide);
                return new CancellationException("Canceled during the alignment check for " + slide);
            }

            // Adopt the Z the check actually measured. The acquisition seeds its first tile
            // from state.seedZ, and after a refocus here the setup-pass value is the stale
            // one -- we have just measured a better answer at a point inside this region.
            if (verdict.focusedZUm() != null && Double.isFinite(verdict.focusedZUm())) {
                if (state.seedZ == null || Math.abs(state.seedZ - verdict.focusedZUm()) > 0.5) {
                    logger.info(
                            "Alignment check refocused: seed Z for this slide {} -> {} um",
                            state.seedZ == null ? "(none)" : String.format("%.2f", state.seedZ),
                            String.format("%.2f", verdict.focusedZUm()));
                }
                state.seedZ = verdict.focusedZUm();
                persistRefocusedSeed(state, verdict.focusedZUm());
            }
            recordConfirmedFocusPoint(state, verdict);

            if (!verdict.shouldStop()) {
                logger.info("Alignment check for {} (camera at {}): {}", slide, cameraState, verdict.message());
                return null;
            }

            if ("warn".equalsIgnoreCase(checkMode)) {
                logger.warn(
                        "Alignment check for {} (camera at {}) FAILED but the mode is 'warn', so acquiring anyway: {}",
                        slide,
                        cameraState,
                        verdict.message());
                return null;
            }

            logger.error("Alignment check for {} (camera at {}) FAILED: {}", slide, cameraState, verdict.message());
            AlignmentVerificationGate.record(slide, verdict);
            return new CancellationException("Alignment could not be confirmed for " + slide);
        }

        /**
         * Adds the point where the alignment check focused and matched to the slide's focus
         * points, so the acquisition's first hint comes from a plane through all of them
         * rather than from this one Z carried to wherever the first autofocus tile is.
         *
         * <p>The seed Z alone is right only near where it was measured: on 2026-11-10 it was
         * 70 um off at a first autofocus tile 21 mm away on a slide tilted 7.5 um/mm.
         */
        /**
         * Saves the check's refocused Z as the slide's focus seed, so the next run that reuses
         * this alignment (a rerun of the batch) starts from it instead of the set-up value. On
         * 2026-11-16 the stored set-up seed was 45 um from the slide's focus and every rerun
         * started from it again.
         */
        private void persistRefocusedSeed(WorkflowState state, double focusedZUm) {
            String lookupKey = alignmentLookupKey(state);
            if (lookupKey == null) {
                return;
            }
            try {
                @SuppressWarnings("unchecked")
                Project<BufferedImage> project = state.projectInfo != null
                        ? (Project<BufferedImage>) state.projectInfo.getCurrentProject()
                        : gui.getProject();
                AffineTransformManager.updateSlideFocusZ(project, lookupKey, focusedZUm);
                SlotJumpAutofocus.noteFocusOnThisSlide(focusedZUm);
            } catch (Exception e) {
                logger.warn("Could not save the alignment check's focus as the slide's seed: {}", e.getMessage());
            }
        }

        /** The focus an alignment check saved for this slide after its set-up pass, or null. */
        private Double newerCheckedSeed(WorkflowState state) {
            if (presetSetupAt == null) {
                return null;
            }
            String lookupKey = alignmentLookupKey(state);
            if (lookupKey == null) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = state.projectInfo != null
                    ? (Project<BufferedImage>) state.projectInfo.getCurrentProject()
                    : gui.getProject();
            try {
                return AffineTransformManager.loadSlideFocusZCheckedSince(project, lookupKey, presetSetupAt);
            } catch (Exception e) {
                logger.debug("No saved alignment-check focus for {}: {}", lookupKey, e.getMessage());
                return null;
            }
        }

        /** The slide's alignment-record key, as the save sites resolve it; null when there is no image. */
        private String alignmentLookupKey(WorkflowState state) {
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = state.projectInfo != null
                    ? (Project<BufferedImage>) state.projectInfo.getCurrentProject()
                    : gui.getProject();
            ImageData<BufferedImage> imageData =
                    state.sourceImageData != null ? state.sourceImageData : gui.getImageData();
            if (project == null || imageData == null) {
                return null;
            }
            String imageName = QPProjectFunctions.getActualImageFileName(imageData);
            return imageName != null ? AlignmentHelper.resolveMacroLookupKey(project, imageData, imageName) : null;
        }

        private void recordConfirmedFocusPoint(WorkflowState state, AlignmentVerification.Verdict verdict) {
            AlignmentVerification.FocusPoint point = verdict.confirmedFocus();
            if (point == null) {
                return;
            }
            try {
                @SuppressWarnings("unchecked")
                Project<BufferedImage> project = state.projectInfo != null
                        ? (Project<BufferedImage>) state.projectInfo.getCurrentProject()
                        : gui.getProject();
                ImageData<BufferedImage> imageData =
                        state.sourceImageData != null ? state.sourceImageData : gui.getImageData();
                if (project == null || imageData == null) {
                    return;
                }
                String imageName = QPProjectFunctions.getActualImageFileName(imageData);
                String lookupKey =
                        imageName != null ? AlignmentHelper.resolveMacroLookupKey(project, imageData, imageName) : null;
                if (lookupKey == null) {
                    return;
                }
                String objective = state.sample != null ? state.sample.objective() : state.objective;
                logger.info(
                        "Alignment check focus point for the slide's focus surface: X={} Y={} Z={} um",
                        String.format("%.0f", point.stageXUm()),
                        String.format("%.0f", point.stageYUm()),
                        String.format("%.2f", point.zUm()));
                AffineTransformManager.recordSlideFocusPoints(
                        project, lookupKey, List.of(point.toArray()), objective, false);
            } catch (Exception e) {
                logger.warn("Could not record the alignment check's focus point: {}", e.getMessage());
            }
        }

        /**
         * Runs the server-idle wait and {@link #verifyAlignmentBeforeUnattendedAcquire} on a
         * background thread, then completes on the FX thread so the rest of the chain runs where
         * it always has.
         *
         * <p>The check waits on the server, moves the stage, refocuses and waits for the Live
         * Viewer to stream. It must not run on the FX thread: that would freeze QuPath for about 30 s per
         * slide and make it impossible to start the live stream the check needs:
         * {@code LiveViewerWindow.ensureStreaming} queues its work on the very thread that was
         * blocked.
         */
        private CompletableFuture<WorkflowState> checkAlignmentOffFxThread(WorkflowState state) {
            CompletableFuture<WorkflowState> result = new CompletableFuture<>();
            Thread worker = new Thread(
                    () -> {
                        Throwable failure = null;
                        try {
                            // The check moves the stage and refocuses. If the server still owns
                            // the stage for a previous acquisition -- one the client gave up on
                            // but the server has not -- this would drive Z out from under it.
                            if (!MicroscopeController.getInstance()
                                    .awaitServerIdle(AcquisitionManager.SERVER_IDLE_WAIT_MS)) {
                                failure = new WorkflowBlockedException(
                                        "The microscope server is still running a previous acquisition; "
                                                + "cancel it or restart the command server before acquiring");
                            } else {
                                failure = verifyAlignmentBeforeUnattendedAcquire(state);
                            }
                        } catch (IOException e) {
                            failure = new WorkflowBlockedException(
                                    "Could not ask the server whether it is idle: " + e.getMessage());
                        } catch (RuntimeException e) {
                            logger.error("Alignment check failed unexpectedly", e);
                            failure = e;
                        }
                        Throwable outcome = failure;
                        Platform.runLater(() -> {
                            if (outcome == null) {
                                result.complete(state);
                            } else {
                                result.completeExceptionally(outcome);
                            }
                        });
                    },
                    "Alignment-Check");
            worker.setDaemon(true);
            worker.start();
            return result;
        }

        /** Camera field of view (um) for the modality/objective/detector in use, or null. */
        private double[] resolveFovUm(WorkflowState state) {
            try {
                var mgr = MicroscopeConfigManager.getInstanceIfAvailable();
                if (mgr == null || state.sample == null) {
                    return null;
                }
                double[] fov =
                        mgr.getModalityFOV(state.sample.modality(), state.sample.objective(), state.sample.detector());
                if (fov == null || fov.length < 2 || !(fov[0] > 0) || !(fov[1] > 0)) {
                    return null;
                }
                return fov;
            } catch (Exception e) {
                logger.debug("Could not resolve the camera FOV for the alignment check: {}", e.getMessage());
                return null;
            }
        }

        private CompletableFuture<WorkflowState> handleRefinement(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            if (!validateMMAgainstSelection(state)) {
                logger.warn("Pixel-size or camera-ROI validation failed before refinement; canceling workflow");
                // Explicit cancellation -- the validate dialog already informed
                // the user, so handleError just logs "Workflow cancelled by user" and runs
                // cleanup.
                return CompletableFuture.failedFuture(
                        new CancellationException("Pre-refinement MM/wizard validation failed"));
            }

            switch (state.refinementChoice) {
                case NONE:
                    logger.info("Proceeding without refinement");
                    // An unattended slide is about to be acquired on a stored alignment that
                    // nothing has checked since it was measured -- up to 30 hours earlier in a
                    // four-slide batch. Confirm it against the sample first; see
                    // AlignmentVerification for why no cheaper check can see this.
                    if (mode == Mode.ACQUIRE_ONLY) {
                        return checkAlignmentOffFxThread(state);
                    }
                    return CompletableFuture.completedFuture(state);

                case SINGLE_TILE:
                    logger.info("Performing single-tile refinement");
                    return performSingleTileRefinement(state);

                case MULTI_TILE:
                    // Same tile-creation + sibling re-assert + save path as single-tile; only the
                    // refiner differs (multi-point similarity vs. translation-only). Dispatched
                    // inside createRefinementTilesAndRun by state.refinementChoice.
                    logger.info("Performing multi-tile refinement");
                    return performSingleTileRefinement(state);

                case CLICK_POSITION:
                    // Same frame checks and save path; the correction comes from one click on the
                    // slide image or the Stage Map at the current stage position.
                    logger.info("Performing click-position refinement");
                    return performSingleTileRefinement(state);

                case FULL_MANUAL:
                    logger.info("Full manual alignment requested - switching to manual path");
                    return processManualAlignmentPath(state);

                default:
                    return CompletableFuture.completedFuture(state);
            }
        }

        /**
         * Verifies the wizard's objective/detector still match MicroManager. Returns false if a
         * mismatch dialog was shown and the workflow should cancel; true to proceed. Errors during
         * the check are logged as warnings and treated as pass-through -- the workflow has further
         * gates downstream.
         */
        private boolean validateMMAgainstSelection(WorkflowState state) {
            try {
                String configPath = QPPreferenceDialog.getMicroscopeConfigFileProperty();
                MicroscopeConfigManager configManager = MicroscopeConfigManager.getInstance(configPath);
                double configPixelSize = configManager.getPixelSize(state.objective, state.detector);
                if (!QPScopeChecks.validateObjectivePixelSize(
                        state.objective, state.detector, state.modality, configPixelSize)) {
                    return false;
                }
                if (!QPScopeChecks.validateCameraRoi(state.detector)) {
                    return false;
                }
                return true;
            } catch (IllegalArgumentException e) {
                // Configuration error (e.g. missing objective in YAML, bad detector
                // key) -- swallowing these would let the workflow
                // proceed against a misconfigured MM/wizard combination, surfacing the failure
                // 60+ seconds later inside TilingUtilities. Propagate as a workflow cancellation
                // so the user sees a clear dialog at the gate.
                logger.error("Configuration error during MM/wizard validation: {}", e.getMessage());
                throw new IllegalStateException(
                        "Configuration error during MM/wizard validation: " + e.getMessage(), e);
            } catch (Exception e) {
                // Transient failures (socket I/O, MM not connected). Log and pass-through;
                // downstream gates run again before stage motion.
                logger.warn("Could not validate MM state against wizard selection: {}", e.getMessage());
                return true;
            }
        }

        /**
         * Performs single-tile refinement.
         *
         * <p>The viewer's open entry can drift back to the unflipped base
         * between routing and refinement: the slow
         * white-background data-bounds classifier (~20 s) saturates the FX
         * thread, reordering the queued entry switch so the base is the open
         * entry when refinement begins and the flipped sibling only commits
         * afterwards. Tiles created while the base is open land on the base
         * entry's hierarchy and are invisible once the viewer settles on the
         * flipped sibling -- the tile-select dialog then shows zero tiles
         * (user-visible symptom: "it did not create any tiles"). So before
         * creating tiles we re-assert the flipped sibling as the open entry,
         * then re-read the annotations from it. {@code validateAndFlipIfNeeded}
         * is idempotent: a no-op when the sibling is already open.
         */
        private CompletableFuture<WorkflowState> performSingleTileRefinement(WorkflowState state) {
            if (state.annotations == null || state.annotations.isEmpty()) {
                logger.warn("No annotations available for refinement");
                return CompletableFuture.completedFuture(state);
            }

            return reassertFlippedSiblingForRefinement(state)
                    .thenCompose(this::assertSourceImageOpen)
                    .thenCompose(this::reReadAnnotationsAfterRouting)
                    .thenCompose(this::createRefinementTilesAndRun);
        }

        /**
         * Multi-slide guard: if the multi-slide driver published an intended slot entry (see
         * {@link MultiSlideExistingImageWorkflow#getIntendedSlotEntry}) and the operator has since
         * clicked a different entry in the project browser -- e.g. a stale non-rotated
         * {@code (flipped XY)} sibling left over from an earlier single-slide run -- re-select the
         * intended entry so the fresh-alignment pipeline reads the correct rotated holder image
         * rather than a landscape sibling (which maps out of stage bounds). No-op outside a
         * multi-slide batch or when the open entry already matches. Runs on the FX thread (the
         * routing method executes there).
         */
        private void reassertIntendedSlotEntry() {
            ProjectImageEntry<BufferedImage> intended = MultiSlideExistingImageWorkflow.getIntendedSlotEntry();
            if (intended == null || gui.getProject() == null || gui.getImageData() == null) {
                return;
            }
            ProjectImageEntry<BufferedImage> open = gui.getProject().getEntry(gui.getImageData());
            if (intended.equals(open)) {
                return;
            }
            logger.warn(
                    "Multi-slide setup: open entry '{}' differs from the slot's intended entry '{}' "
                            + "(operator likely switched images mid-dialog); re-selecting the intended entry",
                    open != null ? open.getImageName() : "<none>",
                    intended.getImageName());
            WorkflowHelpers.saveOpenImageDataQuietly(gui);
            try {
                gui.openImageEntry(intended);
            } catch (Exception e) {
                logger.error("Failed to re-select intended slot entry '{}'", intended.getImageName(), e);
            }
        }

        /**
         * Re-asserts that the flipped sibling (when the active preset requires
         * one) is the open viewer entry, so refinement tile creation and the
         * tile-select dialog operate on the same hierarchy. No-op for
         * cross-scope alignments (their transform runs in the open entry's
         * frame), when no project is set up, or when the preset needs no flip.
         */
        private CompletableFuture<WorkflowState> reassertFlippedSiblingForRefinement(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);
            if (state.crossScope || state.projectInfo == null) {
                return CompletableFuture.completedFuture(state);
            }
            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = (Project<BufferedImage>) state.projectInfo.getCurrentProject();
            if (project == null) {
                return CompletableFuture.completedFuture(state);
            }
            AffineTransformManager.TransformPreset presetForFlip =
                    state.alignmentChoice != null ? state.alignmentChoice.selectedTransform() : null;
            boolean requiresFlipX = FlipResolver.resolveFlipX(null, presetForFlip, null);
            boolean requiresFlipY = FlipResolver.resolveFlipY(null, presetForFlip, null);
            if (!requiresFlipX && !requiresFlipY) {
                return CompletableFuture.completedFuture(state);
            }
            String sampleNameForFlip = state.sample != null ? state.sample.sampleName() : null;
            logger.info("Re-asserting flipped sibling as open entry before refinement tile creation");
            return ImageFlipHelper.validateAndFlipIfNeeded(
                            gui, project, sampleNameForFlip, requiresFlipX, requiresFlipY)
                    .thenApply(validated -> {
                        if (!validated) {
                            logger.warn("Flip re-assert before refinement returned not-validated; "
                                    + "proceeding with the current open entry");
                        }
                        return state;
                    });
        }

        /**
         * Creates refinement tiles against the (now re-asserted) open entry and
         * runs single-tile refinement.
         */
        private CompletableFuture<WorkflowState> createRefinementTilesAndRun(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);
            return assertSourceImageOpen(state).thenCompose(this::createRefinementTilesAndRunOnSource);
        }

        private CompletableFuture<WorkflowState> createRefinementTilesAndRunOnSource(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);
            if (state.annotations == null || state.annotations.isEmpty()) {
                logger.warn("No annotations available for refinement after sibling re-assert");
                return CompletableFuture.completedFuture(state);
            }

            // Create tiles if needed
            // CRITICAL: Annotations from flipped images are already in the flipped coordinate space.
            // The tile grid generation should NOT apply additional flip transformations because
            // that would cause a double-flip (annotations already flipped, then grid flips them again).
            //
            // The flip/invert parameters are for STAGE coordinate transformation (pixel -> stage),
            // NOT for tile grid generation from annotation bounds.
            //
            // TODO: This is part of the larger "flipped vs inverted" terminology issue.
            // See CLAUDE.md section "COORDINATE SYSTEM TERMINOLOGY" and TODO_LIST.md for the
            // comprehensive review needed to properly separate optical flipping from stage inversion.
            if (state.projectInfo != null) {
                logger.info("Creating tiles for refinement - annotations are in flipped image coordinate space");

                // Pass false for both axes because annotation coordinates are already in target space
                // The grid generation should use the annotation bounds directly without additional transformation
                TileHelper.createTilesForAnnotations(
                        state.annotations,
                        state.sample,
                        state.projectInfo.getTempTileDirectory(),
                        state.projectInfo.getAcquisitionFolder(),
                        state.pixelSize,
                        false, // Don't flip X - annotations already in correct space
                        false // Don't flip Y - annotations already in correct space
                        );
            }

            // Both refiners return SingleTileRefinement.RefinementResult and share this save
            // path; multi-tile solves a rotation+scale correction (2+ points) where single-tile
            // only shifts the offset. Multi-tile is required when a slide has play in its holder
            // slot -- single-tile is zero error at the picked tile but grows with distance.
            CompletableFuture<SingleTileRefinement.RefinementResult> refineFuture =
                    switch (state.refinementChoice) {
                        case MULTI_TILE ->
                            MultiTileRefinement.performRefinement(gui, state.annotations, state.transform);
                        case CLICK_POSITION -> ClickPositionRefinement.performRefinement(gui, state.transform);
                        default -> SingleTileRefinement.performRefinement(gui, state.annotations, state.transform);
                    };
            return refineFuture
                    .thenCompose(result -> {
                        if (result != null) {
                            state.refinementTile = result.selectedTile;
                        }
                        RefinementOutcomePolicy.Decision decision = RefinementOutcomePolicy.decide(result);
                        logger.info(
                                "Refinement outcome {} -> {}",
                                result == null ? "null (hard block)" : result.outcome,
                                decision);
                        switch (decision) {
                            case BLOCK:
                                // The hard-block signal (AlignmentLivePrep ends an unattended
                                // refinement rather than aligning against an unusable live view).
                                throw new WorkflowBlockedException(
                                        "alignment refinement could not run -- the microscope could not be put "
                                                + "into a state alignment can use (see the preceding warning); "
                                                + "the prior alignment is preserved");
                            case CANCEL:
                                // X-close, Cancel, or a canceled tile pick. The prior alignment
                                // is untouched and nothing is acquired. handleError logs this as
                                // an operator cancel and cleanup() runs.
                                throw new CancellationException("Refinement canceled by the operator; no acquisition");
                            case MANUAL:
                                // "Create New Alignment": run the full manual alignment on this
                                // entry, then re-read the annotations it established.
                                state.refinementChoice = RefinementSelectionController.RefinementChoice.FULL_MANUAL;
                                return processManualAlignmentPath(state)
                                        .thenCompose(this::reReadAnnotationsAfterRouting);
                            case PROCEED:
                                // Explicit Skip: acquire with the prior alignment. Re-installing the
                                // unchanged transform is a no-op, and re-writing the per-slide JSON
                                // would destroy its original flipMacroX/Y provenance, so
                                // neither happens.
                                logger.info("Refinement skipped; acquiring with the prior alignment");
                                return CompletableFuture.completedFuture(state);
                            case ACCEPT:
                            default:
                                state.transform = result.transform;
                                MicroscopeController.getInstance().setCurrentTransform(result.transform);
                                logger.info("Updated transform with refined alignment");
                                saveRefinedAlignment(state);
                                return CompletableFuture.completedFuture(state);
                        }
                    })
                    .whenComplete((s, ex) -> {
                        // On exception from refinement (a crash, a hard block or an
                        // operator cancel), force-delete the refinement tile directory so a
                        // refinement that does not lead to an acquisition leaves no tiles
                        // polluting the project. Skip returns normally; the workflow continues
                        // to acquisition which reuses the same dir, so tiles stay in place.
                        if (ex != null && state.projectInfo != null) {
                            String tempTileDir = state.projectInfo.getTempTileDirectory();
                            if (tempTileDir != null && !tempTileDir.isBlank()) {
                                try {
                                    TileCleanupHelper.performCleanup(tempTileDir, true);
                                } catch (Exception cleanupEx) {
                                    logger.warn(
                                            "Failed to clean refinement tiles after exception: {}",
                                            cleanupEx.getMessage());
                                }
                            }
                        }
                    });
        }

        /**
         * Saves the refined alignment.
         *
         * <p>No-op when the open entry is a sub-acquisition. The offset-based transform built
         * by {@link #processSubAcquisitionPath} is deterministic from {@code xy_offset} +
         * pixel size + half-FOV correction; persisting it under the parent macro's lookup
         * key (which {@link AlignmentHelper#resolveMacroLookupKey} would resolve to) writes
         * a sub-image-pixel-frame transform tagged {@code pixelFrame="macro"} and silently
         * corrupts every future macro-entry run.
         */
        private void saveRefinedAlignment(WorkflowState state) {
            if (isSubAcquisition()) {
                logger.debug("saveRefinedAlignment: open entry is a sub-acquisition; "
                        + "offset-based transform is deterministic and not persisted.");
                return;
            }

            @SuppressWarnings("unchecked")
            Project<BufferedImage> project = state.projectInfo != null
                    ? (Project<BufferedImage>) state.projectInfo.getCurrentProject()
                    : gui.getProject();

            if (project == null || state.transform == null) {
                return;
            }

            // Get the actual image file name (not metadata name which may be project name).
            // Resolve through base_image metadata so a sub-image entry doesn't cause us to
            // save a parallel sub-image-keyed JSON; we want the refined transform to land
            // back on the macro alignment file.
            String imageName = QPProjectFunctions.getActualImageFileName(gui.getImageData());
            String lookupKey = (imageName != null)
                    ? AlignmentHelper.resolveMacroLookupKey(project, gui.getImageData(), imageName)
                    : null;

            if (lookupKey != null) {
                // Record flipMacroX/Y to match the CURRENT OPEN ENTRY's frame. AlignmentHelper's
                // bake-delta on load is "bake = alignFlip XOR currentEntryFlip" (the
                // ImageMetadataManager.isFlippedX/Y read on the open entry). For the next load
                // to be idempotent (no spurious bake), the saved alignFlip must equal the frame
                // the transform actually consumes. The transform that came out of
                // SingleTileRefinement consumes pixel coords from the currently-open entry's
                // hierarchy, so the saved alignFlip should equal the open entry's flip
                // metadata -- not a hardcoded false (which mis-labels flipped-sibling
                // alignments and produces a stage mirror).
                boolean openEntryFlipX = false;
                boolean openEntryFlipY = false;
                ProjectImageEntry<BufferedImage> openEntry = null;
                try {
                    openEntry = project.getEntry(gui.getImageData());
                    if (openEntry != null) {
                        boolean[] openParity = ImageMetadataManager.bakedParity(openEntry);
                        openEntryFlipX = openParity[0];
                        openEntryFlipY = openParity[1];
                    }
                } catch (Exception e) {
                    logger.warn(
                            "Could not read open-entry flip metadata for saveRefinedAlignment; defaulting to (false, false): {}",
                            e.getMessage());
                }
                // Capture the focused stage Z now -- refinement just left the stage at the
                // refined tile's focus (same point captureFocusZForSeed reads). Persisting it
                // lets a later reuse of this alignment seed the first-annotation AF instead of
                // re-measuring from scratch. Best-effort: a socket failure omits the seed and
                // the acquire pass falls back to the current stage Z.
                Double refinedFocusZ = null;
                try {
                    refinedFocusZ =
                            MicroscopeController.getInstance().getSocketClient().getStageXYZ()[2];
                } catch (Exception e) {
                    logger.debug("Could not read stage Z to persist a focus seed: {}", e.getMessage());
                }
                AffineTransformManager.saveSlideAlignment(
                        project,
                        lookupKey,
                        state.modality,
                        state.transform,
                        null,
                        openEntryFlipX,
                        openEntryFlipY,
                        AffineTransformManager.PIXEL_FRAME_MACRO,
                        state.objective,
                        state.detector,
                        refinedFocusZ,
                        openEntry);
                // Where this slide really is, for the Stage Map: the refined alignment's own
                // placement, not the preset's assumption plus this refinement's move.
                SlidePlacementRecorder.record(project, lookupKey, gui.getImageData(), state.transform);
                logger.info(
                        "Saved refined alignment for image: {} (lookupKey={}, flipMacroX={}, flipMacroY={}, objective={}, detector={}, focusZ={})",
                        imageName,
                        lookupKey,
                        openEntryFlipX,
                        openEntryFlipY,
                        state.objective,
                        state.detector,
                        refinedFocusZ == null ? "n/a" : String.format("%.2f", refinedFocusZ));

                // Multi-tile refinement autofocused at every point it visited -- two or
                // three places millimeters apart on this slide, each one looked at by a
                // human. Keep them on the slide's record, however few, and fit a plane once
                // there are three, so a later pass over this slide can approach each region
                // at roughly the right height instead of from wherever the stage is. The
                // alignment check before an unattended acquire adds the point it focuses
                // and confirms. A refinement is a new placement, so it starts the slide's
                // points afresh even when it measured none (single-tile refinement yields
                // only the focusZ scalar above). Consumed (not read) so these heights
                // cannot reach a different slide.
                List<double[]> focusPoints = MultiTileRefinement.consumeFocusPoints();
                AffineTransformManager.SlideFocusSurface surface = AffineTransformManager.recordSlideFocusPoints(
                        project, lookupKey, focusPoints, state.objective, true);
                if (focusPoints.size() >= 3) {
                    if (surface != null) {
                        HolderTiltRegistry.record(lookupKey, surface);
                        if (!surface.hasRedundancy()) {
                            logger.info("This slide's focus surface came from exactly 3 points, so it is "
                                    + "exactly determined and its residual says nothing about "
                                    + "whether it is right. It will be used to approach the "
                                    + "slide, never to overrule a measurement. A fourth "
                                    + "refinement point would make it checkable.");
                        }
                    }
                } else if (!focusPoints.isEmpty()) {
                    // Too few points for a plane of its own. If other slides in this holder
                    // loading have agreed on a tilt, this slide only needs its own height --
                    // which is the one thing it did measure.
                    boolean inherited = false;
                    if (QPPreferenceDialog.getInheritHolderTilt()) {
                        var tilt = HolderTiltRegistry.agreedTilt(lookupKey);
                        if (tilt.isPresent()) {
                            double[] anchor = focusPoints.get(focusPoints.size() - 1);
                            var synthesized = new AffineTransformManager.SlideFocusSurface(
                                    anchor[2],
                                    tilt.get().umPerMmX(),
                                    tilt.get().umPerMmY(),
                                    anchor[0],
                                    anchor[1],
                                    focusPoints.size(),
                                    Double.NaN,
                                    state.objective,
                                    java.time.Instant.now().toString());
                            inherited = AffineTransformManager.saveSlideFocusSurface(
                                    project, lookupKey, synthesized, focusPoints);
                            if (inherited) {
                                logger.info(
                                        "This slide measured {} focus point(s), too few for a plane, "
                                                + "so its tilt was inherited from {} slides in this "
                                                + "holder that agree to {} um/mm. Its own height "
                                                + "({} um) anchors it. Approach hint only -- an "
                                                + "inherited tilt never overrules a measurement.",
                                        focusPoints.size(),
                                        tilt.get().slideCount(),
                                        String.format("%.2f", tilt.get().spreadUmPerMm()),
                                        String.format("%.2f", anchor[2]));
                            }
                        }
                    }
                    if (!inherited) {
                        logger.info(
                                "{} refinement focus point(s) measured and kept -- a plane needs 3. The "
                                        + "alignment check before an unattended acquire adds the point it "
                                        + "focuses and confirms.",
                                focusPoints.size());
                    }
                }
            }
        }

        /**
         * Performs the acquisition phase.
         */
        private CompletableFuture<WorkflowState> performAcquisition(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);
            return assertSourceImageOpen(state).thenCompose(this::performAcquisitionOnSource);
        }

        private CompletableFuture<WorkflowState> performAcquisitionOnSource(WorkflowState state) {
            if (state == null) return CompletableFuture.completedFuture(null);

            // Defense-in-depth: the wizard and pre-refinement gates already ran the same
            // check; this catches the case where MM state changed during refinement (user
            // switched objective in MicroManager, applied a ROI crop, etc.).
            if (!validateMMAgainstSelection(state)) {
                logger.warn("Pixel-size or camera-ROI validation failed before acquisition; canceling workflow");
                // Explicit cancellation through handleError. The validate dialog
                // already informed the user.
                return CompletableFuture.failedFuture(
                        new CancellationException("Pre-acquisition MM/wizard validation failed"));
            }

            logger.info("Starting acquisition phase");

            return new AcquisitionManager(gui, state).execute().thenApply(legacyState -> {
                if (legacyState != null) {
                    // Copy stitching futures back from the working state to V2 state
                    state.stitchingFutures.addAll(legacyState.stitchingFutures);
                }
                return state;
            });
        }

        /**
         * Waits for all stitching operations to complete.
         */
        private CompletableFuture<WorkflowState> waitForCompletion(WorkflowState state) {
            if (state == null || state.stitchingFutures.isEmpty()) {
                return CompletableFuture.completedFuture(state);
            }

            logger.info("Waiting for {} stitching operations to complete", state.stitchingFutures.size());

            return CompletableFuture.allOf(state.stitchingFutures.toArray(new CompletableFuture[0]))
                    .thenApply(v -> state);
        }

        /**
         * Cleans up resources after workflow completion.
         *
         * <p>Clears {@code MicroscopeController.currentTransform} so the next workflow
         * (or any inter-workflow Live Viewer Go-To-Centroid click) cannot consume a
         * stale transform installed by this run. The Live Viewer panel has a
         * three-tier fallback (derived/, flat per-slide JSON, then in-session
         * {@code currentTransform}); clearing the singleton just pushes it to load
         * from disk on the next centroid click -- a net improvement over the
         * residue class of bug (canceling a sub-image run, then clicking on the
         * macro, would otherwise drive the stage with the sub-image transform).
         */
        private void cleanup() {
            logger.info("Workflow completed - cleaning up");
            // Report the safe-Z clearance for a SINGLE-image run. In a multi-slide batch this
            // method runs once per slot while the batch owns the monitor, so ownsClearanceMonitor
            // is false there and the batch reports once over all four slides instead.
            if (ownsClearanceMonitor) {
                ownsClearanceMonitor = false;
                String warning = qupath.ext.qpsc.focus.SafeZClearanceMonitor.report();
                if (warning != null) {
                    Platform.runLater(
                            () -> qupath.fx.dialogs.Dialogs.showWarningNotification("Stage safe-Z clearance", warning));
                }
            }
            // Clear any preserved annotations (should already be restored, but cleanup just in case)
            state.annotationPreservation.clearPreservedAnnotations();
            // The globals belong to whichever run holds the registry slot. This run's stitching
            // can outlive its acquisition, and the next run may have set its own transform by
            // the time we get here (run N's cleanup would otherwise null run N+1's transform).
            if (WorkflowRegistry.get().isActive(registryId)) {
                MicroscopeController.getInstance().setCurrentTransform(null);
                // Safety net for AcquisitionManager.processAnnotations throwing after
                // setAcquisitionActive(true) but before its whenComplete reset. Without this the
                // flag stays stuck across runs and PROBEZ / Live Viewer paths see acquisitionActive
                // forever.
                MicroscopeController.getInstance().setAcquisitionActive(false);
            } else {
                logger.info("Cleanup: another run is active; leaving the current transform and acquisition flag alone");
            }
            WorkflowRegistry.get().release(registryId);
        }

        /**
         * Applies the tile-handling preference (Delete / Zip / Keep) to the
         * temporary tile directory. Runs only on the success path so tiles
         * remain available for diagnostics if acquisition or stitching failed.
         */
        private void cleanupTilesAfterStitching() {
            if (state == null || state.projectInfo == null) {
                return;
            }
            String tempTileDir = state.projectInfo.getTempTileDirectory();
            if (tempTileDir == null || tempTileDir.isBlank()) {
                return;
            }
            if (TileCleanupHelper.keepsTilesForUnstitchedRegions(state.annotations)) {
                logger.info(
                        "Tiles kept in {}: the run includes a Points region, which is not stitched, so its tiles are"
                                + " its only images (tile handling preference not applied)",
                        tempTileDir);
                return;
            }
            TileCleanupHelper.performCleanup(tempTileDir);
        }

        /**
         * Shows success notification and plays completion beep.
         */
        private void showSuccessNotification() {
            if (state.saveWorkflowOnly) {
                // Nothing was acquired: the Workflow Steps Saved window lists what was written.
                logger.info(
                        "Workflow saved: {} region(s), nothing acquired",
                        state.annotations != null ? state.annotations.size() : 0);
                Platform.runLater(() -> Dialogs.showInfoNotification(
                        "Workflow Saved",
                        "Saved as workflow steps; nothing was acquired. See the Workflow Steps Saved window."));
                return;
            }
            WorkflowDialogs.playWorkflowCompletionBeep();

            // The stitched images were added to the project but never opened: the viewer
            // belongs to whatever the operator is doing by now. Say what landed and where.
            // The list is read on the FX thread: a non-pipelined import is posted to it when
            // the stitch finishes and the stitch future completes before the post runs, so a
            // read here, on the worker, can come up empty. The FX queue is
            // FIFO, so by the time this runnable runs the import has.
            final String projectName =
                    state.projectInfo != null && state.projectInfo.getCurrentProject() instanceof Project<?> p
                            ? p.getName()
                            : null;
            Platform.runLater(() -> {
                final List<String> added;
                synchronized (state.importedEntries) {
                    added = state.importedEntries.stream()
                            .map(ProjectImageEntry::getImageName)
                            .collect(Collectors.toList());
                }
                String message = importedSummary(added, projectName);
                logger.info("Acquisition complete: {}", message);
                Dialogs.showInfoNotification("Acquisition Complete", message);
            });

            String sampleName = state.sample != null ? state.sample.sampleName() : "Unknown";
            NotificationService.getInstance()
                    .notify(
                            "Acquisition Complete",
                            "Sample \"" + sampleName + "\" - all acquisitions finished successfully",
                            NotificationPriority.DEFAULT,
                            NotificationEvent.ACQUISITION_COMPLETE);
        }

        /**
         * Handles errors during workflow execution.
         */
        /**
         * The workflow stopping ITSELF because it cannot proceed, as opposed to the operator
         * canceling. Both unwind the same chain, so both were CancellationException and both
         * logged "Workflow cancelled by user" -- which is a false statement about a run nobody
         * touched, and the only trace a hard block left in the log.
         */
        private static class WorkflowBlockedException extends CancellationException {
            WorkflowBlockedException(String message) {
                super(message);
            }
        }

        private Void handleError(Throwable ex) {
            // Unwrap CompletionException to get the actual cause
            // This handles cases where cancel() is used instead of completeExceptionally()
            Throwable cause = ex;
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }

            if (cause instanceof WorkflowBlockedException) {
                // NOT a user cancellation, and it must not read as one. The software stopped
                // itself because it could not proceed, and the reason -- which the operator saw
                // in a dialog -- belongs in the log too. A plain
                // CancellationException would discard the message, leaving "Workflow
                // cancelled by user" as the only record of a hard block.
                logger.warn("Workflow STOPPED before it could finish: {}", cause.getMessage());
            } else if (cause instanceof CancellationException) {
                logger.info(
                        "Workflow canceled by user{}",
                        cause.getMessage() == null ? "" : " (" + cause.getMessage() + ")");
            } else if (qupath.ext.qpsc.controller.workflow.ReportedAcquisitionFailure.isIn(cause)) {
                // The region's failure dialog and notification already told the operator.
                logger.error("Workflow stopped: {}", cause.getMessage());
            } else {
                logger.error("Workflow error", cause);
                final Throwable displayCause = cause;
                Platform.runLater(() -> {
                    UserErrors.show(logger, "Workflow Error", "An error occurred: " + displayCause.getMessage());
                });

                String sampleName = state.sample != null ? state.sample.sampleName() : "Unknown";
                NotificationService.getInstance()
                        .notify(
                                "Acquisition Error",
                                "Sample \"" + sampleName + "\" failed\n" + "Error: " + displayCause.getMessage(),
                                NotificationPriority.HIGH,
                                NotificationEvent.ACQUISITION_ERROR);
            }

            // Clear preserved annotations on error to prevent stale data
            state.annotationPreservation.clearPreservedAnnotations();

            // Clean up after the failed run without destroying acquired images. Regions that
            // finished are kept (their tiles may be stitching right now); an unfinished region
            // with no images (just its tile grid) is deleted; an unfinished region that holds
            // images is HELD: kept, with a notification and a non-blocking window asking whether
            // to stitch it like a normal acquisition or delete it. Nothing here waits on that
            // answer, so a multi-slide batch moves on to its next slide.
            try {
                if (state != null && state.projectInfo != null) {
                    String tempTileDir = state.projectInfo.getTempTileDirectory();
                    if (tempTileDir != null && !tempTileDir.isBlank()) {
                        List<String> regionNames = new ArrayList<>();
                        for (PathObject annotation : state.annotations) {
                            regionNames.add(annotation.getName());
                        }
                        List<java.io.File> held = TileCleanupHelper.cleanupAfterFailedRun(
                                tempTileDir, regionNames, state.regionsAcquired);
                        String heldSample = state.sample != null ? state.sample.sampleName() : "Unknown";
                        String heldReason = cause.getMessage() != null ? cause.getMessage() : cause.toString();
                        for (java.io.File folder : held) {
                            qupath.ext.qpsc.ui.acquisition.HeldTilesWindow.hold(
                                    new qupath.ext.qpsc.ui.acquisition.HeldTilesWindow.HeldRegion(
                                            folder,
                                            heldSample,
                                            TileCleanupHelper.countTileImages(folder.toPath()),
                                            heldReason));
                        }
                    }
                }
            } catch (Exception cleanupEx) {
                logger.warn("Failed to clean up tiles on error path: {}", cleanupEx.getMessage());
            }

            cleanup();
            return null;
        }

        /**
         * Hard-cancel dialog for the cross-scope sub-image gate.
         * FX-safe, blocking, OK-only -- mirrors {@code AlignmentHelper.showPixelFrameMismatchDialog}.
         */
        private static void showSubImageCrossScopeMismatchDialog(
                String acquiredOn, String activeMicroscope, String entryName) {
            String title = "Sub-image Acquired on a Different Microscope -- Workflow Canceled";
            String header = "This sub-image was acquired on a different microscope.";
            StringBuilder body = new StringBuilder();
            body.append(String.format(
                    "The open entry%n  '%s'%nwas acquired on microscope '%s',%n"
                            + "but the active microscope is '%s'.%n%n",
                    entryName, acquiredOn, activeMicroscope));
            body.append("Sub-image acquisitions use the entry's xy_offset metadata\n");
            body.append("for stage targeting. That offset is in the ACQUIRING scope's\n");
            body.append("stage frame and is not meaningful on any other microscope --\n");
            body.append("driving the stage from it would land at the wrong physical\n");
            body.append("location.\n\n");
            body.append("To fix, choose one of:\n");
            body.append(String.format("  1. Open this sub-image on '%s' to run the acquisition there.%n", acquiredOn));
            body.append("  2. Open the parent macro entry and run the workflow against\n");
            body.append("     a fresh annotation on the macro -- the cross-scope alignment\n");
            body.append("     path will compose a transform for this microscope.\n\n");
            body.append("This workflow has been canceled.");

            Runnable show = () -> {
                javafx.scene.control.Alert alert =
                        new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
                alert.setTitle(title);
                alert.setHeaderText(header);
                alert.getButtonTypes().setAll(javafx.scene.control.ButtonType.OK);
                alert.getDialogPane().setMinWidth(620);
                alert.getDialogPane().setPrefWidth(720);
                alert.getDialogPane().setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
                qupath.ext.qpsc.ui.UIFunctions.setWrappedContent(alert, body.toString(), 680)
                        .setStyle("-fx-font-family: 'monospace';");
                javafx.scene.control.Label headerLabel =
                        (javafx.scene.control.Label) alert.getDialogPane().lookup(".header-panel .label");
                if (headerLabel != null) {
                    headerLabel.setWrapText(true);
                    headerLabel.setMaxWidth(660);
                }
                DialogOwner.own(alert);
                alert.showAndWait();
            };
            if (Platform.isFxApplicationThread()) {
                show.run();
                return;
            }
            java.util.concurrent.FutureTask<Void> task = new java.util.concurrent.FutureTask<>(() -> {
                show.run();
                return null;
            });
            Platform.runLater(task);
            try {
                task.get();
            } catch (Exception e) {
                logger.warn("Failed to display sub-image cross-scope mismatch dialog: {}", e.getMessage());
            }
        }

        /**
         * Hard-cancel dialog when a sub-image entry has no {@code objective} metadata
         * The half-FOV correction in {@link #buildOffsetBasedTransform}
         * cannot resolve safely without it -- the fallback to
         * {@code MicroscopeController.getCameraFOV()} would return whatever objective MM is on
         * right now, which may not match the saved sub-image.
         */
        private static void showMissingEntryObjectiveDialog(String entryName) {
            String title = "Sub-image Missing Objective -- Workflow Canceled";
            String header = "This sub-image has no objective metadata.";
            StringBuilder body = new StringBuilder();
            body.append(String.format("The open entry%n  '%s'%nhas no 'objective' metadata.%n%n", entryName));
            body.append("Sub-image acquisitions use the entry's recorded objective to\n");
            body.append("compute a half-FOV correction for the tile-grid origin. Without\n");
            body.append("it we cannot tell which FOV the saved offset was built against;\n");
            body.append("the previous fallback to MicroManager's live state silently used\n");
            body.append("whatever objective happened to be in place, which may not match.\n\n");
            body.append("To fix, re-acquire the sub-image with the current workflow (which\n");
            body.append("stamps the objective on import), or hand-edit the project entry's\n");
            body.append("metadata to add the correct objective.\n\n");
            body.append("This workflow has been canceled.");

            Runnable show = () -> {
                javafx.scene.control.Alert alert =
                        new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
                alert.setTitle(title);
                alert.setHeaderText(header);
                alert.getButtonTypes().setAll(javafx.scene.control.ButtonType.OK);
                alert.getDialogPane().setMinWidth(620);
                alert.getDialogPane().setPrefWidth(720);
                alert.getDialogPane().setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
                qupath.ext.qpsc.ui.UIFunctions.setWrappedContent(alert, body.toString(), 680)
                        .setStyle("-fx-font-family: 'monospace';");
                javafx.scene.control.Label headerLabel =
                        (javafx.scene.control.Label) alert.getDialogPane().lookup(".header-panel .label");
                if (headerLabel != null) {
                    headerLabel.setWrapText(true);
                    headerLabel.setMaxWidth(660);
                }
                DialogOwner.own(alert);
                alert.showAndWait();
            };
            if (Platform.isFxApplicationThread()) {
                show.run();
                return;
            }
            java.util.concurrent.FutureTask<Void> task = new java.util.concurrent.FutureTask<>(() -> {
                show.run();
                return null;
            });
            Platform.runLater(task);
            try {
                task.get();
            } catch (Exception e) {
                logger.warn("Failed to display missing-entry-objective dialog: {}", e.getMessage());
            }
        }

        /**
         * Continue / Cancel advisory when the sub-image's recorded objective differs from
         * the wizard's current objective. Delegates to the shared
         * {@link AlignmentHelper#confirmContinueDialog(String, String, String)}.
         */
        private static boolean confirmContinueWithEntryObjectiveMismatch(
                String entryName, String entryObjective, String wizardObjective) {
            String title = "Sub-image Objective Mismatch";
            String header = "The sub-image was acquired at a different objective.";
            StringBuilder body = new StringBuilder();
            body.append(String.format(
                    "The open entry%n  '%s'%nwas acquired at objective '%s'.%n"
                            + "The wizard is configured for objective '%s'.%n%n",
                    entryName, entryObjective, wizardObjective));
            body.append("The entry's objective drives the half-FOV correction applied\n");
            body.append("to the tile-grid origin; the wizard's objective drives the\n");
            body.append("tile grid itself. A mismatch shifts every tile by half the\n");
            body.append("FOV-delta between the two objectives.\n\n");
            body.append("Recommended: cancel, switch the wizard to the entry's\n");
            body.append("objective, or re-acquire the sub-image at the desired\n");
            body.append("objective.\n\n");
            body.append("Continue anyway with this objective mismatch?");
            return AlignmentHelper.confirmContinueDialog(title, header, body.toString());
        }
    }

    /**
     * Workflow state container for V2.
     */
    public static class WorkflowState {
        public SampleSetupResult sample;
        public AlignmentSelectionController.AlignmentChoice alignmentChoice;
        public AffineTransform transform;
        public ProjectHelper.ProjectInfo projectInfo;
        public List<PathObject> annotations = new ArrayList<>();
        public List<CompletableFuture<Void>> stitchingFutures = new ArrayList<>();

        /**
         * The project entry this run acquires from, pinned once routing has settled on the
         * final (flipped / rotated / Camera View) entry. Every later stage that needs "the
         * image" reads this, and {@code assertSourceImageOpen} re-opens it when the viewer has
         * drifted to something else (an operator click). Null until routing completes, and for runs that never route
         * (bounded acquisition).
         */
        public ProjectImageEntry<BufferedImage> sourceEntry;

        /** The {@link #sourceEntry}'s ImageData as installed in the viewer when it was pinned; may be null. */
        public ImageData<BufferedImage> sourceImageData;

        /**
         * Project entries the stitch imports of this run added, in import order. Appended from
         * the FX thread by the import sites; read when the run finishes to report "N images
         * added". The imports never open these entries: the viewer belongs to whatever the
         * operator is doing by the time a stitch lands.
         */
        public final List<ProjectImageEntry<BufferedImage>> importedEntries =
                java.util.Collections.synchronizedList(new ArrayList<>());

        /**
         * Regions (annotation names) the server reported COMPLETED in this run. The error path
         * keeps their tiles: they are finished data and may still be stitching.
         */
        public final Set<String> regionsAcquired = ConcurrentHashMap.newKeySet();

        /**
         * Per-workflow annotation-preservation service. One instance per
         * workflow keeps preserved annotations from leaking across concurrent or restarted runs.
         */
        public final AnnotationPreservationService annotationPreservation = new AnnotationPreservationService();

        public double pixelSize;

        /**
         * Optional starting Z hint (um) for the acquisition's FIRST annotation, so the
         * first-tile autofocus begins near focus instead of at an arbitrary stage Z.
         * Populated by the two-pass acquire path from a focus Z captured during setup
         * (see {@link ExistingImageWorkflowV2.SetupResult}). Null in the normal single
         * run -- {@code AcquisitionManager} then falls back to the current stage Z.
         */
        public Double seedZ;

        /**
         * Absolute stage (X, Y) center (um) of the holder slot this slide is mounted
         * in, or {@code null}. Set by the multi-slide batch from the insert's per-slot
         * calibration. {@code ManualAlignmentPath} uses it to build a fullRes -> stage
         * estimate so selecting a reference tile auto-moves the stage near the tissue.
         */
        public double[] slotCenterStageXY;

        /**
         * Center of the nearest OTHER slot of the same holder, or {@code null}. With
         * {@link #slotCenterStageXY} it bounds this slot: a reused per-slide alignment that puts
         * the slide nearer another slot was measured with the slide mounted elsewhere, and is
         * ignored in favor of a fresh alignment.
         */
        public double[] neighborSlotCenterStageXY;

        /**
         * Optional batch-level cancellation signal, set by the multi-slide "Abort All"
         * button so it can cancel THIS slot's in-flight acquisition (not merely halt the
         * driver between slots). {@code AcquisitionManager} registers its active
         * {@code DualProgressDialog} with the token while acquiring and clears it when the
         * slot settles. Null in the normal single-slide run (menu path), where the dialog's
         * own Cancel button is the only cancel affordance.
         */
        public CancellationToken cancellationToken;

        /**
         * Set by {@link AcquisitionManager#stopActiveAcquisition()} (QP Scope > Stop acquisition,
         * the Live Viewer's Stop button) so a cancel from outside the progress dialog reaches the
         * acquisition loop's {@link CancelGate}. Never cleared: a workflow state is one run.
         */
        public final java.util.concurrent.atomic.AtomicBoolean cancelRequested =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        /**
         * Pipelined multi-slide ACQUIRE-pass signal. Set true ONLY by
         * {@link ExistingImageWorkflowV2#startAcquireAsync(SetupResult, CancellationToken, boolean)}
         * when the multi-slide "Acquire All Set-Up" driver runs in pipelined mode, so slot N+1
         * can start acquiring while slot N is still stitching. When true:
         * <ul>
         *   <li>{@code maybeAcquire} resolves the driver-advancing future at
         *       acquisition-complete (stage done) and runs stitching-wait + tile cleanup as a
         *       DETACHED continuation (see {@code stitchingSettled});</li>
         *   <li>the stitched-image import SUPPRESSES its viewer side effects (no open-entry /
         *       active-image switch / setProject-reopen) so a background import cannot yank the
         *       active viewer out from under the next slot -- the driver owns the open entry;</li>
         *   <li>the import runs synchronously on the FX thread w.r.t. the stitch future, so the
         *       future the batch tail awaits reflects real import completion.</li>
         * </ul>
         * Default false everywhere else (single-slide menu path, FULL / Run All Remaining,
         * bounded acquisition), leaving their behavior unchanged.
         */
        public boolean pipelinedBatchAcquire = false;

        /**
         * True for every slide of a multi-slide batch acquire pass, pipelined or not.
         *
         * <p>Distinct from {@link #pipelinedBatchAcquire}, which is about whether the
         * driver may start the next slot while this one stitches. This one is about the
         * absence of an operator: it tells the server not to park the stage at the
         * "starting position" it captured, because in a batch that position is inherited
         * from whichever slide ran before and is usually on a different slide entirely.
         *
         * <p>Default false everywhere else (single-slide menu path, FULL, bounded
         * acquisition), leaving their end-of-acquisition behavior unchanged.
         */
        public boolean batchAcquire = false;

        public Map<String, Double> angleOverrides;
        public Map<String, Double> channelIntensityOverrides = Map.of();
        public String focusChannelId;
        /** Autofocus channel at its own exposure; null = the focus channel's acquisition settings. */
        public qupath.ext.qpsc.modality.ModalityHandler.BoundingBoxUI.FocusChannelOverride dedicatedFocusChannel;

        public String afStrategy;
        public String innerAxis;
        /** True when the dialog's "Save Workflow" was pressed: write each step, acquire nothing. */
        public boolean saveWorkflowOnly;

        public PathObject refinementTile;

        // V2-specific fields
        public String modality;
        public String objective;
        public String detector;
        public boolean isExistingProject;
        public boolean useExistingSlideAlignment;
        public double alignmentConfidence;
        public String alignmentSource;

        /**
         * Cross-scope acquisition: true when {@link #transform} was composed from a
         * per-slide alignment built for a *different* microscope plus a saved preset
         * pair sharing a source scanner. In this mode the open entry must be left
         * alone -- the composed transform expects pixel input in the entry's current
         * frame, and {@code verifyOpenEntryMatchesPreset} would mistakenly treat the
         * target microscope's preset flip as the alignment frame and abort.
         *
         * @see CrossScopeTransformBuilder
         */
        public boolean crossScope;

        public String crossScopeSourceMicroscope;
        public RefinementSelectionController.RefinementChoice refinementChoice =
                RefinementSelectionController.RefinementChoice.NONE;
        public GreenBoxDetector.DetectionParams greenBoxParams;
        public List<String> selectedAnnotationClasses = new ArrayList<>();

        // JAI camera white balance settings
        public boolean enableWhiteBalance = true;
        public boolean perAngleWhiteBalance = false;
        public String wbMode = "per_angle";
        /** The dialog's "Save raw tiles" choice for this run: no flat-field correction. */
        public boolean saveRawTiles;

        // Stitched-output grouping: channel ids to write as their own file, and
        // the overall organization. Default: merge all into one combined file.
        public java.util.Set<String> splitChannelIds = java.util.Set.of();
        // Channel ids to measure tile registration on; empty = the focus channel, else all merged.
        public java.util.List<String> alignmentChannelIds = java.util.List.of();
        public qupath.ext.qpsc.service.OutputFormat stitchingOrganization =
                qupath.ext.qpsc.service.OutputFormat.OME_SINGLE;
    }
}
