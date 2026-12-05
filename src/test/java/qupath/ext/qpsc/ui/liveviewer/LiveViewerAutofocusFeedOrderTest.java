package qupath.ext.qpsc.ui.liveviewer;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Subscribing to the autofocus feed replays the latest search into the listener at once, so the
 * Live Viewer subscribes only after the controls its listener writes to exist. Reopening the
 * viewer after an autofocus logged 32 NullPointerExceptions when it subscribed first.
 */
class LiveViewerAutofocusFeedOrderTest {

    @Test
    void theFeedIsSubscribedAfterTheControlsItsListenerWritesTo() throws Exception {
        String src = Files.readString(Path.of("src/main/java/qupath/ext/qpsc/ui/liveviewer/LiveViewerWindow.java"));
        int subscribe = src.indexOf("AutofocusFeed.getInstance().subscribe(");
        assertTrue(subscribe > 0);
        for (String built : new String[] {
            "statusLabel = new Label(", "autofocusButton = new Button(", "stageControlPanel = new StageControlPanel()"
        }) {
            int at = src.indexOf(built);
            assertTrue(at > 0 && at < subscribe, built + " must be created before the subscription");
        }
    }
}
