package qupath.ext.qpsc.ui.background;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.acquisition.AcquisitionConfigurationBuilder;
import qupath.ext.qpsc.config.MicroscopeConfigManager;
import qupath.ext.qpsc.ui.DialogOwner;
import qupath.ext.qpsc.ui.acquisition.AutoAdvanceController;
import qupath.fx.dialogs.Dialogs;

/**
 * The confirmation shown before an acquisition whose background correction method is "none":
 * its tiles are saved raw, with no flat-field correction.
 */
public final class RawTilesWarning {

    private static final Logger logger = LoggerFactory.getLogger(RawTilesWarning.class);

    static final String TITLE = "Raw Tiles - No Flat-Field Correction";
    static final ButtonType PROCEED = new ButtonType("Acquire Raw Tiles", ButtonBar.ButtonData.OTHER);
    static final ButtonType CANCEL = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);

    private RawTilesWarning() {}

    /**
     * Asks the operator to confirm a raw acquisition, when the run is one. Call off the FX
     * thread or on it. During an automatic batch nobody is there to answer: it logs and proceeds.
     *
     * @param cfg config manager for the active microscope
     * @param modality base modality name
     * @param detector detector id in use
     * @return true to go on (not a raw run, confirmed, or unattended); false when canceled
     */
    public static boolean confirm(MicroscopeConfigManager cfg, String modality, String detector) {
        return confirm(
                AcquisitionConfigurationBuilder.savesRawTiles(cfg, modality, detector),
                modality,
                AutoAdvanceController::isArmed,
                RawTilesWarning::ask);
    }

    /**
     * The rule behind {@link #confirm(MicroscopeConfigManager, String, String)}.
     *
     * @param rawTiles whether the run saves raw tiles
     * @param unattended whether nobody is there to answer a dialog
     * @param ask shows the confirmation for a modality and returns whether to proceed
     */
    static boolean confirm(boolean rawTiles, String modality, BooleanSupplier unattended, Predicate<String> ask) {
        if (!rawTiles) {
            return true;
        }
        logger.warn(
                "{}: background correction method is 'none'; this acquisition saves RAW tiles with no"
                        + " flat-field correction",
                modality);
        if (unattended.getAsBoolean()) {
            logger.warn("Automatic batch: acquiring raw, uncorrected tiles without asking");
            return true;
        }
        boolean proceed = ask.test(modality);
        if (proceed) {
            logger.warn("Operator confirmed the raw, uncorrected acquisition");
        } else {
            logger.warn("Acquisition canceled by the operator at the raw tiles warning; nothing was sent");
        }
        return proceed;
    }

    /** The message body for a modality. */
    static String message(String modality) {
        return "The background correction method for " + modality + " is 'none' (background_correction."
                + modality + ".method in the imageprocessing config).\n\n"
                + "Every tile of this acquisition will be saved as the camera delivers it. No background"
                + " image and no flat-field profile is applied, so uneven illumination, vignetting and"
                + " dust on the optics stay in the tiles and show as a grid in the stitched image.\n\n"
                + "This is NOT recommended. Proceed only if you know you need raw data.\n\n"
                + "To get corrected tiles, cancel and set the method to 'divide'.";
    }

    /**
     * Builds the confirmation. Cancel is the default button, so Enter starts nothing. FX thread.
     *
     * @param modality base modality name, shown in the text
     */
    public static Dialog<ButtonType> buildDialog(String modality) {
        Label body = new Label(message(modality));
        body.setWrapText(true);
        body.setMaxWidth(520);
        Dialog<ButtonType> dialog = Dialogs.builder()
                .alertType(javafx.scene.control.Alert.AlertType.WARNING)
                .title(TITLE)
                .headerText("Tiles will be saved RAW, with no flat-field correction")
                .content(body)
                .buttons(PROCEED, CANCEL)
                .build();
        dialog.getDialogPane().setPrefWidth(560);
        ((Button) dialog.getDialogPane().lookupButton(PROCEED)).setDefaultButton(false);
        ((Button) dialog.getDialogPane().lookupButton(CANCEL)).setDefaultButton(true);
        DialogOwner.own(dialog);
        return dialog;
    }

    private static boolean ask(String modality) {
        if (Platform.isFxApplicationThread()) {
            return buildDialog(modality).showAndWait().filter(PROCEED::equals).isPresent();
        }
        AtomicBoolean proceed = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                proceed.set(buildDialog(modality)
                        .showAndWait()
                        .filter(PROCEED::equals)
                        .isPresent());
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return proceed.get();
    }
}
