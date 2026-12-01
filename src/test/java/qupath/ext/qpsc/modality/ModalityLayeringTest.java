package qupath.ext.qpsc.modality;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The core modality package (the handler and UI contracts, not the per-modality subpackages)
 * must not name the MDA export package: service.mda depends on modality, so the reverse edge
 * puts both in one package cycle. It did on 2026-11-22, through a default method on
 * BoundingBoxUI; the MDA hook is MdaExportable in service.mda instead.
 */
class ModalityLayeringTest {

    @Test
    void theCoreModalityPackageDoesNotNameServiceMda() throws IOException {
        Path dir = Path.of("src/main/java/qupath/ext/qpsc/modality");
        List<String> offenders;
        try (Stream<Path> files = Files.list(dir)) {
            offenders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        try {
                            return Files.readString(p).contains("qupath.ext.qpsc.service.mda");
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        }
        assertEquals(List.of(), offenders);
    }
}
