package qupath.ext.qpsc.ui.acquisition;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.property.StringProperty;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogEvent;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.preferences.MultiSlideAcquisitionMode;
import qupath.ext.qpsc.service.notification.NotificationEvent;
import qupath.ext.qpsc.service.notification.NotificationPriority;
import qupath.ext.qpsc.service.notification.NotificationService;
import qupath.ext.qpsc.ui.ThemeColors;

/**
 * Counts a multi-slide setup dialog down and then fires its primary button, so the
 * SETUP pass of a multi-slide batch can run without an operator.
 *
 * <h2>Why a session holder rather than threaded parameters</h2>
 * The five setup dialogs are a mix of {@link Dialog} and bespoke {@link Stage},
 * reached through four different call chains from
 * {@code MultiSlideExistingImageWorkflow} down through {@code ExistingImageWorkflowV2}.
 * There is no chokepoint to thread a mode through, and threading one would touch every
 * signature on those paths. Instead the multi-slide driver arms this class for the
 * duration of a batch and each dialog site asks whether it should attach. That mirrors
 * the ambient state {@code MultiSlideExistingImageWorkflow} already keeps for the batch
 * ({@code intendedSlotEntry}, {@code batchAbortAction}).
 *
 * <p>Consequence to respect: arming is global, so {@link #disarmSession()} MUST run on
 * every batch exit -- normal finish, abort, and failure alike -- or a later single-image
 * workflow would inherit auto-advance. The driver does this in a {@code finally}-equivalent
 * position; do not add an early return that skips it.
 *
 * <h2>Behavior per mode</h2>
 * <ul>
 *   <li>{@link MultiSlideAcquisitionMode#MANUAL} -- {@code attach} is a no-op.</li>
 *   <li>{@link MultiSlideAcquisitionMode#AUTOMATIC_WITH_OVERRIDE} -- counts down from the
 *       YAML-configured seconds, showing the remaining time in the button label. A
 *       deliberate interaction (mouse press or key press anywhere in the dialog) cancels
 *       the countdown and marks the CURRENT SLIDE overridden, so the remaining dialogs for
 *       that slide also wait. {@link #beginSlide()} clears the flag at the next slide.</li>
 *   <li>{@link MultiSlideAcquisitionMode#FULLY_AUTOMATIC} -- counts down from
 *       {@value #FULLY_AUTOMATIC_FLOOR_SECONDS}s (a legibility floor, so the operator can
 *       see the run stepping through rather than dialogs flashing past) and installs no
 *       override filter.</li>
 * </ul>
 *
 * <h2>Safety</h2>
 * The countdown never fires a disabled button -- a disabled primary means the dialog is not
 * satisfiable (e.g. "Collect Regions" with no matching annotations), and firing would be a
 * no-op that leaves the batch waiting forever. In that case the countdown stops and the
 * slide is marked overridden so a human is asked. The countdown also only ever fires the
 * primary/confirm control it was given: never Cancel, Back, or a secondary action such as
 * "Save MDA...".
 *
 * <p>All methods must be called on the JavaFX Application Thread; {@code attach} logs and
 * no-ops otherwise rather than starting a timer on the wrong thread.
 */
public final class AutoAdvanceController {

    private static final Logger logger = LoggerFactory.getLogger(AutoAdvanceController.class);

    /**
     * Minimum countdown in FULLY_AUTOMATIC. Firing on the very next tick makes dialogs
     * appear and vanish faster than the eye can follow, which makes a stuck run
     * indistinguishable from a fast one. One second keeps the sequence readable at
     * negligible cost over a batch.
     */
    public static final int FULLY_AUTOMATIC_FLOOR_SECONDS = 1;

    private static volatile MultiSlideAcquisitionMode mode = MultiSlideAcquisitionMode.MANUAL;
    private static volatile int autoAdvanceSec = 0;
    private static volatile boolean overriddenThisSlide = false;

    private AutoAdvanceController() {}

    // ---- session control (called by the multi-slide driver) --------------------

    /**
     * Arm auto-advance for a batch. Call once at batch start, after reading the mode
     * preference and the YAML countdown.
     *
     * @param batchMode        resolved mode; {@code null} is treated as MANUAL
     * @param seconds          countdown from the scope YAML (ignored in FULLY_AUTOMATIC,
     *                         which uses {@value #FULLY_AUTOMATIC_FLOOR_SECONDS})
     */
    public static void armSession(MultiSlideAcquisitionMode batchMode, int seconds) {
        mode = (batchMode == null) ? MultiSlideAcquisitionMode.MANUAL : batchMode;
        autoAdvanceSec = Math.max(0, seconds);
        overriddenThisSlide = false;
        // Logged for EVERY mode, including MANUAL: "was this run armed?" is the first question
        // asked when an operator finds themselves clicking every dialog, and silence cannot answer it.
        if (mode.isAutomatic()) {
            logger.info(
                    "Auto-advance ARMED: mode={} countdown={}s",
                    mode,
                    mode == MultiSlideAcquisitionMode.FULLY_AUTOMATIC ? FULLY_AUTOMATIC_FLOOR_SECONDS : autoAdvanceSec);
        } else {
            logger.info(
                    "Auto-advance NOT armed: mode={} -- every dialog will wait for you. Set "
                            + "Preferences > QuPath SCope Multi-Slide > acquisition mode to change this, "
                            + "and note that per-row Run Single is always manual by design.",
                    mode);
        }
    }

    /** Disarm auto-advance. MUST run on every batch exit path, including abort. */
    public static void disarmSession() {
        if (mode.isAutomatic()) {
            logger.info("Auto-advance DISARMED");
        }
        mode = MultiSlideAcquisitionMode.MANUAL;
        autoAdvanceSec = 0;
        overriddenThisSlide = false;
    }

    /** Clear the per-slide override. Call as each slot's setup begins. */
    public static void beginSlide() {
        if (overriddenThisSlide) {
            logger.info("Auto-advance resuming: new slide clears the operator override");
        }
        overriddenThisSlide = false;
    }

    /** True when a batch is running in one of the automatic modes. */
    public static boolean isArmed() {
        return mode.isAutomatic();
    }

    /**
     * Why automation is not driving right now, or null when it is.
     *
     * <p>For log lines at the points where the automation quietly does nothing. Those paths are
     * correct -- a manual run and an overridden slide SHOULD wait for a human -- but they are
     * indistinguishable in the log from the automation being broken, which is exactly how a run
     * that stopped on purpose reads as "it just stopped".
     */
    public static String inactiveReason() {
        if (!mode.isAutomatic()) {
            return "the batch is not in an automatic mode (mode=" + mode + ")";
        }
        if (overriddenThisSlide) {
            return "this slide was handed back to the operator earlier in the run";
        }
        return null;
    }

    /** True when the operator has taken over the slide currently being set up. */
    public static boolean isOverriddenThisSlide() {
        return overriddenThisSlide;
    }

    /** The armed mode; MANUAL when not armed. */
    public static MultiSlideAcquisitionMode mode() {
        return mode;
    }

    // ---- attachment (called by each dialog site) -------------------------------

    /**
     * Attach a countdown to a {@link Dialog}, firing {@code primary} on expiry.
     * Call immediately before {@code show()} / {@code showAndWait()}, after the
     * button types have been added -- the primary button node does not exist before then.
     *
     * @param dialog  the dialog to auto-confirm
     * @param primary the confirm button type; never a cancel/back/secondary type
     */
    public static void attach(Dialog<?> dialog, ButtonType primary) {
        if (dialog == null || primary == null || !shouldAttach()) {
            return;
        }
        Node node = dialog.getDialogPane().lookupButton(primary);
        if (!(node instanceof Button button)) {
            logger.warn("Auto-advance: no button node for {}; dialog will wait for a human", primary.getText());
            return;
        }
        Countdown countdown = new Countdown(button, dialog.getDialogPane(), dialog.titleProperty());
        dialog.addEventHandler(DialogEvent.DIALOG_HIDDEN, e -> countdown.stop());
        countdown.start();
    }

    /**
     * Attach a countdown to a bespoke {@link Stage} dialog, firing {@code primary} on expiry.
     * Call immediately before {@code show()}.
     *
     * @param stage   the window to auto-confirm
     * @param primary the confirm button; never a cancel button
     */
    public static void attach(Stage stage, Button primary) {
        if (stage == null || primary == null || !shouldAttach()) {
            return;
        }
        Node root = (stage.getScene() != null) ? stage.getScene().getRoot() : null;
        Countdown countdown = new Countdown(primary, root, stage.titleProperty());
        stage.addEventHandler(WindowEvent.WINDOW_HIDDEN, e -> countdown.stop());
        countdown.start();
    }

    private static boolean shouldAttach() {
        if (!mode.isAutomatic() || overriddenThisSlide) {
            return false;
        }
        if (!Platform.isFxApplicationThread()) {
            logger.warn("Auto-advance: attach called off the FX thread; skipping (dialog will wait for a human)");
            return false;
        }
        return true;
    }

    /**
     * Hand the slide currently being set up back to the operator: cancels nothing by
     * itself, but every subsequent {@code attach} for this slide becomes a no-op, so the
     * remaining dialogs wait for a human. Cleared by the next {@link #beginSlide()}.
     *
     * <p>Called by the countdown on a deliberate interaction, and available to failure
     * paths that need a human decision on one slide without ending the batch.
     *
     * @param reason short phrase for the log, e.g. "SIFT confidence too low"
     */
    public static void overrideCurrentSlide(String reason) {
        if (!overriddenThisSlide) {
            overriddenThisSlide = true;
            logger.info("Auto-advance PAUSED for this slide: {}", reason);
        }
    }

    /**
     * Hand the slide back to the operator because the software could not proceed on its own,
     * and send a push notification so an absent operator learns the batch is waiting.
     *
     * <p>Distinct from {@link #overrideCurrentSlide}: that one is the operator deliberately
     * taking over, and they are by definition at the microscope, so a phone alert would be
     * noise. This one is an unattended run stopping, which is exactly what a push notification
     * is for. Both stop auto-advance for the remainder of the slide.
     *
     * <p>No-op outside an armed batch, and silent when the slide is already overridden, so a
     * chain of bail-outs sends one notification rather than several.
     *
     * @param what   short phrase naming the step that could not continue, e.g. "Multi-tile refinement"
     * @param reason why it stopped, shown in the notification body
     */
    public static void requestOperatorAttention(String what, String reason) {
        if (!mode.isAutomatic() || overriddenThisSlide) {
            overrideCurrentSlide(reason);
            return;
        }
        overrideCurrentSlide(reason);
        logger.warn("Auto-advance handing this slide back to the operator: {} -- {}", what, reason);
        NotificationService.getInstance()
                .notify(
                        "Slide needs attention",
                        what + " stopped and is waiting for you: " + reason,
                        NotificationPriority.HIGH,
                        NotificationEvent.ACQUISITION_WARNING);
    }

    /**
     * Whether a BLOCKING advisory prompt should be skipped because no operator is there to
     * answer it. Returns true when it should be skipped, having already handed the slide back
     * and notified.
     *
     * <p>Distinct from {@link #attach}, and deliberately so. A countdown is right for a dialog
     * whose default answer is the one you want -- "Collect Regions", "Set Up This Slide...".
     * These are the opposite: advisories that exist because something does not add up (the
     * saved alignment was built at another objective, its flip frame is unknown, the source
     * scanner does not match). Counting one of those down to "Continue" would accept an
     * unverified alignment with nobody looking, which is the failure mode this whole feature
     * is supposed to avoid -- a wrong result that looks like a right one.
     *
     * <p>So the caller returns its CONSERVATIVE answer instead: refuse, and let this slide
     * fail cleanly while the batch moves on to the next one. Three of four slides acquired
     * and one flagged beats a run that stopped at slide two.
     *
     * <p>Note the difference from {@link #requestOperatorAttention}, which does NOT advance
     * the batch: it stops auto-advance and leaves the current dialog up for a human. That is
     * right when the remedy is a human decision at that dialog (a low-confidence SIFT match
     * they can nudge and retry), and wrong here, where the answer is "do not use this
     * alignment" and no amount of waiting improves it.
     *
     * <p>Without this the prompt simply waits. The setup-slot watchdog would eventually notice
     * and notify, but only after 20 minutes, and the batch makes no progress in the meantime.
     *
     * @param what   the step that cannot continue, for the log and the notification
     * @param reason what does not add up
     * @return true when the prompt must not be shown
     */
    public static boolean deferBlockingPrompt(String what, String reason) {
        if (!mode.isAutomatic() || overriddenThisSlide) {
            return false;
        }
        requestOperatorAttention(what, reason);
        return true;
    }

    /**
     * The primary button's style while a countdown runs: its own style plus an outline drawn
     * outside it (negative insets equal to the width), so the outline takes no layout space and
     * cannot cut off the label.
     */
    static String countdownStyle(String originalStyle) {
        String base = originalStyle == null || originalStyle.isBlank() ? "" : originalStyle.strip() + "; ";
        return base + "-fx-border-color: " + ThemeColors.WARNING
                + "; -fx-border-width: 3; -fx-border-insets: -3; -fx-border-radius: 4;";
    }

    /**
     * One dialog's countdown: marks the primary button with a border and shows the seconds
     * left in the window title, fires the button on expiry, and (in AUTOMATIC_WITH_OVERRIDE)
     * cancels itself on the first deliberate interaction.
     *
     * <p>The button's own text is never changed. Buttons are sized for their normal label,
     * and a suffix such as " (auto 5s)" was cut off in rows of several buttons ("Solve &amp;
     * Save (au...").
     */
    private static final class Countdown {

        private final Button button;
        private final Node interactionRoot;
        private final String originalText;
        private final String originalStyle;
        private final StringProperty title;
        private final String originalTitle;
        private final int totalSec;
        private final Timeline timeline = new Timeline();
        private final EventHandler<MouseEvent> mouseFilter;
        private final EventHandler<KeyEvent> keyFilter;

        private int remaining;
        private boolean stopped = false;

        Countdown(Button button, Node interactionRoot, StringProperty title) {
            this.button = button;
            this.interactionRoot = interactionRoot;
            this.originalText = button.getText();
            this.originalStyle = button.getStyle();
            this.title = title;
            this.originalTitle = title != null ? title.get() : null;
            this.totalSec = (mode == MultiSlideAcquisitionMode.FULLY_AUTOMATIC)
                    ? FULLY_AUTOMATIC_FLOOR_SECONDS
                    : Math.max(1, autoAdvanceSec);
            this.remaining = totalSec;

            // Only AUTOMATIC_WITH_OVERRIDE yields to the operator. Use PRESSED rather than
            // hover/focus so drifting the pointer across the dialog is not an override.
            boolean allowOverride = (mode == MultiSlideAcquisitionMode.AUTOMATIC_WITH_OVERRIDE);
            this.mouseFilter = allowOverride ? e -> cancelForOverride("mouse press") : null;
            this.keyFilter = allowOverride ? e -> cancelForOverride("key press") : null;
        }

        void start() {
            button.setStyle(countdownStyle(originalStyle));
            relabel();
            if (interactionRoot != null && mouseFilter != null) {
                interactionRoot.addEventFilter(MouseEvent.MOUSE_PRESSED, mouseFilter);
                interactionRoot.addEventFilter(KeyEvent.KEY_PRESSED, keyFilter);
            }
            timeline.getKeyFrames().add(new KeyFrame(Duration.seconds(1), e -> tick()));
            timeline.setCycleCount(totalSec);
            // Pressed on the next FX event, not inside the timeline: a button whose action opens a
            // window with showAndWait throws when run during an animation pulse.
            timeline.setOnFinished(e -> Platform.runLater(this::fire));
            timeline.play();
        }

        private void tick() {
            remaining--;
            relabel();
        }

        private void relabel() {
            if (title != null) {
                String what = "auto: " + originalText + " in " + Math.max(remaining, 0) + "s";
                title.set(originalTitle == null || originalTitle.isBlank() ? what : originalTitle + " -- " + what);
            }
        }

        private void fire() {
            if (stopped) {
                return;
            }
            // A disabled primary means the dialog cannot be satisfied as configured
            // (e.g. no annotations match the selected classes). Firing would silently
            // do nothing and the batch would wait forever, so hand this slide back.
            if (button.isDisabled()) {
                stop();
                overrideCurrentSlide("primary action \"" + originalText + "\" is disabled");
                return;
            }
            stop();
            logger.info("Auto-advance firing \"{}\" after {}s", originalText, totalSec);
            button.fire();
        }

        private void cancelForOverride(String what) {
            if (stopped) {
                return;
            }
            stop();
            overrideCurrentSlide("operator " + what);
        }

        /** Idempotent: stop the timer, drop the filters, and restore the button label. */
        void stop() {
            if (stopped) {
                return;
            }
            stopped = true;
            timeline.stop();
            if (interactionRoot != null && mouseFilter != null) {
                interactionRoot.removeEventFilter(MouseEvent.MOUSE_PRESSED, mouseFilter);
                interactionRoot.removeEventFilter(KeyEvent.KEY_PRESSED, keyFilter);
            }
            button.setStyle(originalStyle);
            if (title != null) {
                title.set(originalTitle);
            }
        }
    }
}
