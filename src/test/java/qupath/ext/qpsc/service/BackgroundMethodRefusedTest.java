package qupath.ext.qpsc.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import qupath.ext.qpsc.service.microscope.MicroscopeSocketClient;

/** Only "divide" is a background correction method; anything else is refused before it is sent. */
class BackgroundMethodRefusedTest {

    private static AcquisitionCommandBuilder builder() {
        return AcquisitionCommandBuilder.builder()
                .yamlPath("config.yml")
                .projectsFolder("projects")
                .sampleLabel("sample")
                .scanType("Brightfield_10x_1")
                .regionName("bounds");
    }

    @Test
    void anAcquisitionWithDivideIsSent() {
        String message = builder().backgroundCorrection(true, "divide", "bg").buildSocketMessage();
        assertTrue(message.contains("--bg-method divide"), message);
    }

    @Test
    void anAcquisitionWithSubtractIsRefused() {
        AcquisitionCommandBuilder b = builder().backgroundCorrection(true, "subtract", "bg");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, b::buildSocketMessage);
        assertTrue(e.getMessage().contains("subtract"), e.getMessage());
    }

    @Test
    void aCorrectedSnapWithSubtractIsRefused() {
        MicroscopeSocketClient client = new MicroscopeSocketClient("127.0.0.1", 1);
        IOException e = assertThrows(IOException.class, () -> client.getCorrectedFrame("bg", "subtract", null));
        assertTrue(String.valueOf(e.getMessage()).contains("subtract"), e.getMessage());
    }

    @Test
    void aTimeLapseWithSubtractIsRefused() {
        MicroscopeSocketClient client = new MicroscopeSocketClient("127.0.0.1", 1);
        IOException e = assertThrows(
                IOException.class,
                () -> client.startTimeLapse(
                        "out", 2, 1.0, null, null, null, null, null, null, true, "bg", "subtract", null, null));
        assertTrue(String.valueOf(e.getMessage()).contains("subtract"), e.getMessage());
    }

    @Test
    void aServerRefusalOfACorrectedSnapCarriesTheServersText() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            Thread server = new Thread(() -> {
                try (Socket s = listener.accept()) {
                    java.io.DataInputStream in = new java.io.DataInputStream(s.getInputStream());
                    in.readFully(new byte[8]);
                    in.readFully(new byte[in.readInt()]);
                    java.io.DataOutputStream out = new java.io.DataOutputStream(s.getOutputStream());
                    out.write("CFG___OK".getBytes(StandardCharsets.UTF_8));
                    out.writeInt(2);
                    out.write("{}".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    in.read(new byte[512]);
                    out.write("FAILED: no background image".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    Thread.sleep(2000);
                } catch (IOException | InterruptedException e) {
                    // the client closed first
                }
            });
            server.setDaemon(true);
            server.start();
            MicroscopeSocketClient client = new MicroscopeSocketClient("127.0.0.1", listener.getLocalPort());
            MicroscopeSocketClient.CorrectFrameRefusedException e = assertThrows(
                    MicroscopeSocketClient.CorrectFrameRefusedException.class,
                    () -> client.getCorrectedFrame("bg", "divide", null));
            assertFalse(String.valueOf(e.getMessage()).isBlank(), "the server's reply is the reason");
            assertTrue(e.getMessage().startsWith("F"), e.getMessage());
        }
    }
}
