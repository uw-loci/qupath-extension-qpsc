package qupath.ext.qpsc.controller.chain;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.controller.workflow.StitchingHelper;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.model.AngleExposure;
import qupath.ext.qpsc.model.SampleSetupResult;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.projects.Project;

/**
 * Stitches a replayed workflow step with the acquisition's own stitching
 * ({@link StitchingHelper#performRegionStitching}), so a step's images come out as the original
 * acquisition's did: angles stitched as angles, channel folders (LC-PolScope states, fluorescence
 * channels) merged into one multichannel image, and the modality's derived outputs (retardance,
 * orientation) as images of their own.
 *
 * <p>Two things of the original run are not in a saved step, so they are not repeated: the link
 * to the parent image an Existing Image acquisition was planned on (the image is added on its
 * own), and the region's exact stage bounds (so no automatic alignment is registered for it).
 * Stitching settings are the defaults, not the original workflow's choices.
 */
final class ChainStitcher {

    private static final Logger logger = LoggerFactory.getLogger(ChainStitcher.class);
    private static final Pattern LIST_FLAG = Pattern.compile("--(angles|exposures)\\s+\"?\\(([^)]*)\\)\"?");

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WorkflowChain-StitchWorker");
        t.setDaemon(true);
        return t;
    });

    private ChainStitcher() {}

    /**
     * Stitches the step's tiles in {@code scanType} and adds the results to the open project.
     * Runs on the calling thread (not the FX thread) until the stitch and import have finished.
     *
     * @return null when it stitched, otherwise why not
     */
    static String stitch(WorkflowStep step, String scanType) {
        QuPathGUI gui = QuPathGUI.getInstance();
        @SuppressWarnings("unchecked")
        Project<BufferedImage> project = gui != null ? (Project<BufferedImage>) gui.getProject() : null;
        if (project == null) {
            return "no QuPath project is open";
        }
        ModalityHandler handler = ModalityRegistry.getHandler(step.modality());
        List<AngleExposure> angles = angleExposures(step.command());
        logger.info(
                "Workflow step {}: stitching {}/{} with the acquisition's stitcher ({} angle(s))",
                step.name(),
                scanType,
                step.region(),
                angles.size());
        return await(
                StitchingHelper.performRegionStitching(
                        step.region(),
                        new SampleSetupResult(
                                step.sample(),
                                new File(step.projectsFolder()),
                                step.modality(),
                                step.objective(),
                                step.detector()),
                        scanType,
                        angles,
                        step.pixelSizeUm(),
                        gui,
                        project,
                        EXECUTOR,
                        handler,
                        step.sample(),
                        step.projectsFolder()),
                step.name());
    }

    /**
     * Waits for a stitch and reports how it ended.
     *
     * @param stitch the stitch's future
     * @param stepName the step, for the log
     * @return null when it stitched, else why it did not
     */
    static String await(CompletableFuture<Void> stitch, String stepName) {
        try {
            stitch.join();
            return null;
        } catch (CompletionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            logger.error("Workflow step {}: stitching failed", stepName, cause);
            return failureText(cause);
        } catch (RuntimeException e) {
            logger.error("Workflow step {}: stitching failed", stepName, e);
            return failureText(e);
        }
    }

    /**
     * @param failure what stopped a stitch
     * @return its message, or its class name when it has none; never null, which means "stitched"
     */
    static String failureText(Throwable failure) {
        String message = failure.getMessage();
        return message != null && !message.isBlank() ? message : failure.toString();
    }

    /**
     * The angles and exposures a saved command acquired, for the stitcher: one entry per angle
     * when it has {@code --angles}, else empty (a single image per tile, or channels). Pure; tested.
     */
    static List<AngleExposure> angleExposures(String command) {
        List<Double> angles = new ArrayList<>();
        List<Double> exposures = new ArrayList<>();
        Matcher m = LIST_FLAG.matcher(command == null ? "" : command);
        while (m.find()) {
            List<Double> target = "angles".equals(m.group(1)) ? angles : exposures;
            for (String part : m.group(2).split(",")) {
                if (!part.isBlank()) {
                    try {
                        target.add(Double.parseDouble(part.trim()));
                    } catch (NumberFormatException e) {
                        return List.of();
                    }
                }
            }
        }
        if (angles.isEmpty() || angles.size() != exposures.size()) {
            return List.of();
        }
        List<AngleExposure> out = new ArrayList<>();
        for (int i = 0; i < angles.size(); i++) {
            out.add(new AngleExposure(angles.get(i), exposures.get(i)));
        }
        return out;
    }
}
