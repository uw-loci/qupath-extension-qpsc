package qupath.ext.qpsc.service.microscope;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ServerErrorTextTest {

    @Test
    void aMicroManagerErrorBecomesItsFirstLine() {
        // LC-PolScope, 2026-12-05 00:00:16
        String raw = "FAILED: java.lang.Exception: Error in device \"Flash4\": Unknown error in the device (1)\n"
                + "mmcorej.MMCoreJJNI.CMMCore_snapImage(Native Method)\n"
                + "mmcorej.CMMCore.snapImage(CMMCore.java:951)\n"
                + "org.micromanager.pyjavaz.ZMQServer.runMethod(ZMQServer.java:431)";
        assertEquals("Error in device \"Flash4\": Unknown error in the device (1)", ServerErrorText.summary(raw));
    }

    @Test
    void anInlinedStackIsCutAtTheFirstFrame() {
        assertEquals(
                "Error in device \"Flash4\": Unknown error in the device (1)",
                ServerErrorText.summary("java.lang.Exception: Error in device \"Flash4\": Unknown error in the device"
                        + " (1) mmcorej.MMCoreJJNI.CMMCore_snapImage(Native Method) java.base/jdk.internal.x"));
    }

    @Test
    void plainTextIsKept() {
        assertEquals("Stage not responding", ServerErrorText.summary("Stage not responding"));
        assertEquals("Unknown server error", ServerErrorText.summary("  "));
        assertEquals("Unknown server error", ServerErrorText.summary(null));
    }

    @Test
    void aMicroManagerDeviceErrorSaysToRestartMicroManager() {
        String advice = ServerErrorText.advice(
                "Acquisition failed on server: Error in device \"Flash4\": Unknown error in the device (1)");
        org.junit.jupiter.api.Assertions.assertTrue(
                advice != null && advice.contains("\"Flash4\"") && advice.contains("restarted"), advice);
        org.junit.jupiter.api.Assertions.assertNull(ServerErrorText.advice("Stage not responding"));
    }

    @Test
    void aMoveOutsideTheStageLimitsNamesTheAxisAndTheLikelyCause() {
        String advice = ServerErrorText.advice("Position out of range: Position(x=None, y=None, z=-113.4)");
        org.junit.jupiter.api.Assertions.assertNotNull(advice);
        org.junit.jupiter.api.Assertions.assertTrue(advice.contains("Z = -113.4"), advice);
        org.junit.jupiter.api.Assertions.assertTrue(advice.contains("stage limits"), advice);
        org.junit.jupiter.api.Assertions.assertFalse(advice.contains("X ="), advice);

        String xy = ServerErrorText.advice("Position out of range: Position(x=60000.0, y=12.5, z=None)");
        org.junit.jupiter.api.Assertions.assertTrue(xy.contains("X = 60000.0") && xy.contains("Y = 12.5"), xy);
    }

    @Test
    void aFailedAcquisitionIsShownAsOneLineWithItsAdvice() {
        String shown = ServerErrorText.readable("Acquisition failed: java.lang.Exception: Error in device \"Flash4\":"
                + " Unknown error in the device (1)\nmmcorej.MMCoreJJNI.CMMCore_snapImage(Native Method)\n"
                + "mmcorej.CMMCore.snapImage(CMMCore.java:951)");
        org.junit.jupiter.api.Assertions.assertTrue(
                shown.startsWith("Acquisition failed: Error in device \"Flash4\": Unknown error in the device (1)"),
                shown);
        org.junit.jupiter.api.Assertions.assertFalse(shown.contains("mmcorej"), shown);
        org.junit.jupiter.api.Assertions.assertTrue(shown.contains("restarted"), shown);

        org.junit.jupiter.api.Assertions.assertEquals(
                "Stage not responding", ServerErrorText.readable("Stage not responding"));
    }
}
