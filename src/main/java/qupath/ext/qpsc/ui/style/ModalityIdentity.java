package qupath.ext.qpsc.ui.style;

import java.util.Locale;
import java.util.Map;
import qupath.ext.qpsc.modality.ModalityHandler;
import qupath.ext.qpsc.modality.ModalityRegistry;
import qupath.ext.qpsc.modality.laserscan.LaserScanningModalityHandler;

/**
 * What a window shows of a modality: the key its color is stored under, the name on its chip and
 * its icon. The modality is never shown by color alone, so every cue carries the label and icon.
 *
 * <p>The key is the longest registered modality prefix that the configured modality name starts
 * with (the same match {@link ModalityRegistry#getHandler} uses), so "shg_20x" and "confocal" get
 * separate colors although one handler serves both. A name no prefix matches is keyed by itself.
 *
 * @param key   color key, lower case, {@code [a-z0-9-]} only; {@code "none"} for no modality
 * @param label text on the chip
 * @param icon  Ionicons 4 literal for the chip and band icon
 */
public record ModalityIdentity(String key, String label, String icon) {

    /** Windows that belong to no modality: connection, stage map, setup wizard, bug report. */
    public static final ModalityIdentity NONE = new ModalityIdentity("none", "No modality", "ion4-md-settings");

    private static final Map<String, String> ICONS = Map.ofEntries(
            Map.entry("ppm", "ion4-md-aperture"),
            Map.entry("lcpolscope", "ion4-md-contrast"),
            Map.entry("lcps", "ion4-md-contrast"),
            Map.entry("bf", "ion4-md-bulb"),
            Map.entry("brightfield", "ion4-md-bulb"),
            Map.entry("bf-if", "ion4-md-color-filter"),
            Map.entry("fl", "ion4-md-sunny"),
            Map.entry("fluorescence", "ion4-md-sunny"),
            Map.entry("widefield", "ion4-md-sunny"),
            Map.entry("epi", "ion4-md-sunny"),
            Map.entry("shg", "ion4-md-flash"),
            Map.entry("2p", "ion4-md-flash"),
            Map.entry("lsm", "ion4-md-flash"),
            Map.entry("confocal", "ion4-md-flash"));

    /** The CSS class that selects this modality's colors in the palette stylesheet. */
    public String cssClass() {
        return "qpsc-mod-" + key;
    }

    /**
     * The identity of a configured modality name; {@link #NONE} for null or blank.
     *
     * @param modalityName the name as configured (e.g. "ppm", "shg_20x", "Brightfield")
     */
    public static ModalityIdentity of(String modalityName) {
        if (modalityName == null || modalityName.isBlank()) {
            return NONE;
        }
        String name = modalityName.trim();
        String lower = name.toLowerCase(Locale.ROOT);
        String prefix = null;
        for (String p : ModalityRegistry.getAllHandlers().keySet()) {
            if (lower.startsWith(p) && (prefix == null || p.length() > prefix.length())) {
                prefix = p;
            }
        }
        String key = sanitize(prefix != null ? prefix : lower);
        if (key.isEmpty() || key.equals(NONE.key())) {
            key = "m-" + key;
        }
        ModalityHandler handler =
                prefix != null ? ModalityRegistry.getAllHandlers().get(prefix) : null;
        return new ModalityIdentity(key, labelFor(name, prefix, handler), ICONS.getOrDefault(key, "ion4-md-eye"));
    }

    /**
     * Chip text. A name the configuration spells with capitals is shown as written; a short
     * prefix is an acronym (PPM, SHG, 2P); otherwise the handler's display name, except for the
     * laser-scanning handler, which serves several modalities (SHG, confocal) under one name.
     */
    static String labelFor(String name, String prefix, ModalityHandler handler) {
        if (!name.equals(name.toLowerCase(Locale.ROOT))) {
            return name;
        }
        String base = prefix != null ? prefix : name;
        if (base.length() <= 3) {
            return base.toUpperCase(Locale.ROOT);
        }
        if (handler != null && handler.getDisplayName() != null && !(handler instanceof LaserScanningModalityHandler)) {
            return handler.getDisplayName();
        }
        return base.substring(0, 1).toUpperCase(Locale.ROOT) + base.substring(1).replace('_', ' ');
    }

    static String sanitize(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }
}
