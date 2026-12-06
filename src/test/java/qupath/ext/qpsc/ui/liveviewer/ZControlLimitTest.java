package qupath.ext.qpsc.ui.liveviewer;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The Z wheel and the Z bar stop at the selected insert's Z limit and say so. PPM 2026-12-04:
 * with the limit at -200 the wheel's target ran to -320 while every move was refused in the log
 * only; the Z field showed the refused value and the status read "Moving...".
 */
class ZControlLimitTest {

    private static String body(String src, String signature) {
        String from = src.substring(src.indexOf(signature));
        return from.substring(0, from.indexOf("\n    }\n"));
    }

    @Test
    void theWheelAndTheZBarCheckTheInsertLimitBeforeMovingTheirTarget() throws Exception {
        // Line endings normalized: a Windows checkout has CRLF.
        String src = Files.readString(Path.of("src/main/java/qupath/ext/qpsc/ui/liveviewer/StageControlPanel.java"))
                .replace("\r\n", "\n");
        assertTrue(body(src, "private String zRefusal(double z)").contains("mgr.insertZLimitProblem(z, insert)"));
        for (String handler : new String[] {"private void handleZScroll(", "void streamZTo(double target)"}) {
            String b = body(src, handler);
            int check = b.indexOf("zRefusal(");
            int advance = b.indexOf("zGestureTarget = ");
            assertTrue(check > 0 && check < advance, handler + " must check before advancing its target");
        }
    }
}
