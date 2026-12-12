package qupath.ext.qpsc.utilities;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** A Camera View companion's name says which microscope's camera it is turned to match. */
class CameraViewNameTest {

    @Test
    void theCompanionNameCarriesTheMicroscope() {
        assertEquals("S.svs (PPM Camera View)", ImageMetadataManager.cameraViewName("S.svs", "PPM"));
        assertEquals(
                "S.svs (rotated 90) (LCPolScope Camera View)",
                ImageMetadataManager.cameraViewName("S.svs (rotated 90)", "LCPolScope"));
        assertEquals("S.svs (Camera View)", ImageMetadataManager.cameraViewName("S.svs", null));
    }

    @Test
    void aReusedCompanionIsRenamedForTheMicroscopeNowUsingIt() {
        assertEquals(
                "S.svs (rotated 270) (OWS3 Camera View)",
                ImageMetadataManager.cameraViewName("S.svs (rotated 270) (PPM Camera View)", "OWS3"));
        // A companion named before the microscope was part of the name.
        assertEquals("S.svs (PPM Camera View)", ImageMetadataManager.cameraViewName("S.svs (Camera View)", "PPM"));
    }

    @Test
    void bothEndingsAreRecognizedAndStripped() {
        assertTrue(ImageMetadataManager.hasCameraViewSuffix("S.svs (Camera View)"));
        assertTrue(ImageMetadataManager.hasCameraViewSuffix("S.svs (LCPolScope Camera View)"));
        assertFalse(ImageMetadataManager.hasCameraViewSuffix("S.svs (rotated 90)"));
        assertFalse(ImageMetadataManager.hasCameraViewSuffix("Camera View notes.svs"));
        assertEquals(
                "S.svs (rotated 90)",
                ImageMetadataManager.stripCameraViewSuffix("S.svs (rotated 90) (PPM Camera View)"));
        assertEquals("S.svs", ImageMetadataManager.stripCameraViewSuffix("S.svs"));
    }
}
