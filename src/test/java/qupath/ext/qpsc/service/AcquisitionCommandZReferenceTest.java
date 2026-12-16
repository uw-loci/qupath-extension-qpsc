package qupath.ext.qpsc.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * The slide's setup focus points and the insert's Z limit go to the server with every acquisition,
 * so it can keep each tile's autofocus near the known focus. On 2026-12-16 only a single hint Z was
 * sent: a first autofocus on a sparse tile took a false peak 60 um below the tissue and the region
 * was imaged out of focus.
 */
class AcquisitionCommandZReferenceTest {

    private static AcquisitionCommandBuilder builder() {
        return AcquisitionCommandBuilder.builder()
                .yamlPath("config.yml")
                .projectsFolder("projects")
                .sampleLabel("sample")
                .scanType("ppm_20x_9")
                .regionName("13537_39447");
    }

    @Test
    void theReferencePointsAndTheZLimitAreSent() {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            String message = builder()
                    .zReference(List.of(new double[] {9568.5, -6512.1, 150.6}, new double[] {8614.4, -9779.4, 150.4}))
                    .zLimit(-200.0)
                    .buildSocketMessage();
            assertTrue(message.contains("--z-reference \"9568.5,-6512.1,150.60;8614.4,-9779.4,150.40\""), message);
            assertTrue(message.contains("--z-limit -200.00"), message);
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    void nothingIsSentWithoutPoints() {
        String message = builder().zReference(List.of()).zLimit(null).buildSocketMessage();
        assertFalse(message.contains("--z-reference"), message);
        assertFalse(message.contains("--z-limit"), message);
    }
}
