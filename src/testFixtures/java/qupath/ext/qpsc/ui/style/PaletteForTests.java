package qupath.ext.qpsc.ui.style;

/**
 * Test-only bridge into QPSC's package-private palette hook, so the render tests of an extension
 * built on QPSC (PPM) use fixed, in-memory modality colors instead of the user's stored
 * preference. A test fixture (src/testFixtures).
 */
public final class PaletteForTests {

    private PaletteForTests() {}

    /**
     * Uses an in-memory palette.
     *
     * @param blob palette in the preference format, e.g. "ppm=330:0:user"
     */
    public static void use(String blob) {
        ModalityPalette.setInstanceForTests(ModalityPalette.inMemory(blob));
    }
}
