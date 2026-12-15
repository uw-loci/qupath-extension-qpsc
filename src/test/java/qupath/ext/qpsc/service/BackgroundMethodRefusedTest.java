package qupath.ext.qpsc.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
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
}
