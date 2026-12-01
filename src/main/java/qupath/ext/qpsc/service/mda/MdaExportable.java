package qupath.ext.qpsc.service.mda;

import java.util.function.Supplier;

/**
 * A modality panel with a "Save as MicroManager MDA..." button. The acquisition dialog gives it
 * the dialog's live state through {@link #installMdaExportContext}. A separate interface rather
 * than a method on {@code ModalityHandler.BoundingBoxUI}, so the {@code modality} package does
 * not depend on this one.
 */
public interface MdaExportable {

    /** Supplies the export context, built from the acquisition dialog's current selections. */
    void installMdaExportContext(Supplier<MdaExportContext> supplier);
}
