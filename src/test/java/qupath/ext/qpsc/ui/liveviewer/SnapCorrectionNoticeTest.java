package qupath.ext.qpsc.ui.liveviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static qupath.ext.qpsc.ui.style.FxSupport.fx;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.service.microscope.FrameData;
import qupath.ext.qpsc.ui.liveviewer.SnapAction.BgCorrectionGate;
import qupath.ext.qpsc.ui.liveviewer.SnapAction.SnapFrame;
import qupath.ext.qpsc.ui.style.FxSupport;

/** A snap that asked for background correction and did not get it says so, with the reason. */
class SnapCorrectionNoticeTest {

    private static final FrameData LIVE = new FrameData(1, 1, 1, 1, new byte[] {1}, 0L);
    private static final FrameData CORRECTED = new FrameData(1, 1, 1, 1, new byte[] {2}, 0L);
    private static final BgCorrectionGate USABLE = new BgCorrectionGate(true, "", "bg", "divide", "ppm");

    /** Every value the notice was given, in order; null means "cleared". */
    private final List<String> notices = new ArrayList<>();

    private boolean serverFails;

    @BeforeAll
    static void toolkit() {
        FxSupport.startToolkit();
    }

    private SnapFrame snap(BgCorrectionGate gate, boolean applyCorrection) throws Exception {
        return fx(() -> SnapAction.withSources(
                        () -> LIVE,
                        () -> gate,
                        g -> {
                            if (serverFails) {
                                throw new IOException("FAILED: no background image for angle 7.0");
                            }
                            return CORRECTED;
                        },
                        applyCorrection,
                        status -> {},
                        notices::add)
                .frameForSnap());
    }

    @Test
    void aFailedCorrectionSavesTheLiveFrameAndSaysWhy() throws Exception {
        serverFails = true;

        SnapFrame snap = snap(USABLE, true);

        assertSame(LIVE, snap.frame());
        assertFalse(snap.corrected());
        assertEquals(List.of("FAILED: no background image for angle 7.0"), notices);
    }

    @Test
    void aBackgroundThatDoesNotMatchSavesTheLiveFrameAndSaysWhy() throws Exception {
        SnapFrame snap = snap(new BgCorrectionGate(false, "No background profile is active."), true);

        assertSame(LIVE, snap.frame());
        assertFalse(snap.corrected());
        assertEquals(List.of("No background profile is active."), notices);
    }

    @Test
    void aCorrectedSnapClearsTheNotice() throws Exception {
        SnapFrame snap = snap(USABLE, true);

        assertSame(CORRECTED, snap.frame());
        assertTrue(snap.corrected());
        assertEquals(1, notices.size());
        assertNull(notices.get(0));
    }

    @Test
    void aSnapThatDidNotAskForCorrectionClearsTheNotice() throws Exception {
        SnapFrame snap = snap(USABLE, false);

        assertSame(LIVE, snap.frame());
        assertEquals(1, notices.size());
        assertNull(notices.get(0));
    }

    @Test
    void theNoticeNamesTheSnapAndTheReason() {
        assertEquals(
                "Last snap saved WITHOUT background correction: no background image for angle 7.0",
                LiveViewerWindow.snapCorrectionNoticeText("no background image for angle 7.0"));
    }
}
