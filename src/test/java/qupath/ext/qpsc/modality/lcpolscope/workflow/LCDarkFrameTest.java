package qupath.ext.qpsc.modality.lcpolscope.workflow;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class LCDarkFrameTest {

    private static JsonObject result(double median) {
        return JsonParser.parseString(
                        "{\"frames\": 20, \"exposure_ms\": 118.4, \"mean\": " + median
                                + ", \"median\": " + median + ", \"spatial_std\": 1.5, \"temporal_noise\": 1.9,"
                                + " \"image_path\": \"C:\\\\d\\\\dark_covered_X.tif\", \"json_path\": \"C:\\\\d\\\\dark_covered_X.json\"}")
                .getAsJsonObject();
    }

    @Test
    void theMedianIsComparedWithTheConfiguredBlackLevel() {
        String text = LCDarkFrameWorkflow.describe(result(41.0), LCDarkFrameWorkflow.COVERED, 43.0);
        assertTrue(text.contains("Light path covered, 20 frames at 118.4 ms"), text);
        assertTrue(text.contains("Configured black level 43.0; this frame's median is 2.0 counts below it"), text);
        assertTrue(text.contains("Frame-to-frame noise 1.90 counts"), text);
        assertFalse(text.contains("room light"), text);
    }

    @Test
    void aLampOffFrameSaysRoomLightIsInIt() {
        String text = LCDarkFrameWorkflow.describe(result(60.0), LCDarkFrameWorkflow.LAMP_OFF, null);
        assertTrue(text.startsWith("Lamp off"), text);
        assertTrue(text.contains("room light reaching the camera is part of this frame"), text);
        assertFalse(text.contains("Configured black level"), text);
    }
}
