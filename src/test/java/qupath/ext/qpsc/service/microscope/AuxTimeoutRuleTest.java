package qupath.ext.qpsc.service.microscope;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * No auxiliary command may shorten the auxiliary socket's read timeout.
 *
 * <p>The server answers one connection's commands in order, and MOVE sends no reply, so a request
 * sent during a stage move is answered only when the move ends. A short timeout either reset the
 * connection or left the late reply in the stream for the next command; either way the reconnect
 * made the server stop the Live stream. Hit three times: HWSTAT (2026-12-03), AFTRACE and ABORTAF
 * (2026-12-04). Only the connection setup and its CONFIG handshake may set the timeout.
 */
class AuxTimeoutRuleTest {

    @Test
    void onlyTheConnectionSetupSetsTheAuxiliaryTimeout() throws Exception {
        Path src = Path.of("src/main/java/qupath/ext/qpsc/service/microscope/MicroscopeSocketClient.java");
        List<String> lines = Files.readAllLines(src);
        int handshake = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains("sendConfigOnAuxiliary();")) {
                handshake = i;
                break;
            }
        }
        assertTrue(handshake >= 0, "sendConfigOnAuxiliary() call not found");
        List<String> offenders = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains("auxSocket.setSoTimeout(") && Math.abs(i - handshake) > 30) {
                offenders.add("MicroscopeSocketClient.java:" + (i + 1) + ": "
                        + lines.get(i).trim());
            }
        }
        assertTrue(
                offenders.isEmpty(),
                "Do not shorten the auxiliary socket's read timeout in a command; use the normal timeout"
                        + " and cleanupAuxiliary() on any IOException (see this test's javadoc):\n"
                        + String.join("\n", offenders));
    }
}
