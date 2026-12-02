package qupath.ext.qpsc.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Re-stitch Tiles takes a recorded pixel size or none: no default, no value left from another run. */
class StitchingRecoveryPixelSizeTest {

    @Test
    void theAcquisitionRecordGivesThePlannedPixelSize(@TempDir Path tmp) throws Exception {
        Path region = Files.createDirectories(tmp.resolve("lcpolscope_20x_3").resolve("bounds"));
        Path state = Files.createDirectories(region.resolve("State0"));
        Files.writeString(
                region.resolve("acquisition_metadata.json"),
                "{\"acquisition\":{\"detector\":\"LCPS_DETECTOR_HAMAMATSU_FLASH_001\",\"pixel_size_um\":0.2695}}");
        assertEquals(0.2695, StitchingRecoveryWorkflow.acquisitionMetadataPixelSize(region.toFile()));
        assertEquals(
                0.2695,
                StitchingRecoveryWorkflow.acquisitionMetadataPixelSize(state.toFile()),
                "a channel folder chosen by mistake still finds its region's record");
    }

    @Test
    void noUsableRecordGivesNothing(@TempDir Path tmp) throws Exception {
        File dir = tmp.toFile();
        assertNull(StitchingRecoveryWorkflow.acquisitionMetadataPixelSize(dir));
        for (String body : new String[] {
            "{}", "{\"acquisition\":{\"pixel_size_um\":null}}", "{\"acquisition\":{\"pixel_size_um\":-1}}", "nonsense"
        }) {
            Files.writeString(tmp.resolve("acquisition_metadata.json"), body);
            assertNull(StitchingRecoveryWorkflow.acquisitionMetadataPixelSize(dir), body);
        }
    }

    @Test
    void onlyAPositiveNumberIsAPixelSize() {
        assertEquals(0.2795, StitchingRecoveryWorkflow.parsePositive(" 0.2795 "));
        assertNull(StitchingRecoveryWorkflow.parsePositive(""));
        assertNull(StitchingRecoveryWorkflow.parsePositive("0"));
        assertNull(StitchingRecoveryWorkflow.parsePositive("abc"));
        assertNull(StitchingRecoveryWorkflow.parsePositive(null));
    }
}
