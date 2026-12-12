package qupath.ext.qpsc.ui.style;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import qupath.ext.qpsc.ui.style.ModalityColors.Stored;
import qupath.ext.qpsc.ui.style.ModalityColors.Theme;
import qupath.lib.gui.prefs.PathPrefs;

/**
 * The stored color of every modality, and the stylesheet that turns them into CSS tokens.
 *
 * <p>One persistent preference, {@code qpscModalityColors}, holds
 * {@code key=hue:tone:source;...} (source {@code user} or {@code suggested}). A modality with no
 * stored entry gets the next {@link ModalityColors#suggest Suggest} result the first time it is
 * asked for, and that result is stored, so a color never changes on its own afterwards.
 *
 * <p>The stylesheet is a {@code data:} URI with, per modality and theme,
 * {@code -q-mod-line}, {@code -q-mod-band} and {@code -q-on-mod}; it is rebuilt on every change
 * and {@link #stylesheetProperty()} tells attached scenes to swap it.
 */
public final class ModalityPalette {

    private static final Logger logger = LoggerFactory.getLogger(ModalityPalette.class);

    /** Preference name. Never rename: saved colors live under it. */
    static final String PREF_NAME = "qpscModalityColors";

    /** A stored color and whether the user chose it (otherwise Suggest did). */
    public record Entry(Stored stored, boolean userChosen) {}

    private static ModalityPalette instance;

    private final StringProperty store;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final ReadOnlyStringWrapper stylesheet = new ReadOnlyStringWrapper();

    ModalityPalette(StringProperty store) {
        this.store = store;
        parse(store.get());
        rebuild();
    }

    /** The process-wide palette, backed by the persistent preference. */
    public static synchronized ModalityPalette get() {
        if (instance == null) {
            StringProperty pref;
            try {
                pref = PathPrefs.createPersistentPreference(PREF_NAME, "");
            } catch (RuntimeException | LinkageError e) {
                logger.warn("Modality colors cannot be saved this session: {}", e.toString());
                pref = new SimpleStringProperty("");
            }
            instance = new ModalityPalette(pref);
        }
        return instance;
    }

    /** Replaces the process-wide palette (tests and renders, so they never write QuPath's preferences). */
    static synchronized void setInstanceForTests(ModalityPalette palette) {
        instance = palette;
    }

    /** A palette kept in memory only, starting from {@code blob} (the preference format). */
    static ModalityPalette inMemory(String blob) {
        return new ModalityPalette(new SimpleStringProperty(blob));
    }

    /** The {@code data:} URI of the current palette stylesheet; changes when a color changes. */
    public ReadOnlyStringProperty stylesheetProperty() {
        return stylesheet.getReadOnlyProperty();
    }

    /** Stored entries in the order they were first assigned. */
    public synchronized Map<String, Entry> entries() {
        return new LinkedHashMap<>(entries);
    }

    /**
     * The entry for a key, assigning and storing the next suggestion if there is none.
     *
     * @param key a {@link ModalityIdentity#key()}; {@code "none"} has no entry and returns null
     */
    public synchronized Entry entryFor(String key) {
        if (key == null || key.equals(ModalityIdentity.NONE.key())) {
            return null;
        }
        Entry e = entries.get(key);
        if (e == null) {
            e = new Entry(ModalityColors.suggest(storedList()).stored(), false);
            entries.put(key, e);
            logger.info(
                    "Modality color for '{}' assigned by Suggest: hue {}, tone {}",
                    key,
                    e.stored().hue(),
                    e.stored().tone());
            save();
        }
        return e;
    }

    /** Makes sure every key has an entry, assigning suggestions in the given order. */
    public synchronized void ensure(Collection<String> keys) {
        int before = entries.size();
        for (String k : keys) {
            if (k != null && !k.equals(ModalityIdentity.NONE.key()) && !entries.containsKey(k)) {
                entries.put(k, new Entry(ModalityColors.suggest(storedList()).stored(), false));
            }
        }
        if (entries.size() != before) {
            save();
        }
    }

    /** Stores a color for a key. */
    public synchronized void set(String key, Stored stored, boolean userChosen) {
        entries.put(key, new Entry(stored, userChosen));
        save();
    }

    /**
     * Replaces every entry with the suggestion sequence for {@code keysInOrder}, as if no color had
     * been stored. Keys not listed are dropped.
     */
    public synchronized void resetToSuggested(List<String> keysInOrder) {
        entries.clear();
        ensure(keysInOrder);
        save();
    }

    /** Replaces all entries at once (the colors window's Apply). */
    public synchronized void replaceAll(Map<String, Entry> newEntries) {
        entries.clear();
        entries.putAll(newEntries);
        save();
    }

    private List<Stored> storedList() {
        List<Stored> list = new ArrayList<>();
        entries.values().forEach(e -> list.add(e.stored()));
        return list;
    }

    private void parse(String blob) {
        if (blob == null || blob.isBlank()) {
            return;
        }
        for (String part : blob.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String[] v = part.substring(eq + 1).split(":");
            try {
                double hue = Double.parseDouble(v[0]);
                int tone = Integer.parseInt(v[1]);
                boolean user = v.length > 2 && "user".equals(v[2]);
                entries.put(part.substring(0, eq), new Entry(new Stored(hue, tone == 1 ? 1 : 0), user));
            } catch (RuntimeException e) {
                logger.warn("Ignoring unreadable modality color '{}': {}", part, e.toString());
            }
        }
    }

    private void save() {
        List<String> parts = new ArrayList<>();
        entries.forEach((k, e) -> parts.add(String.format(
                Locale.ROOT,
                "%s=%s:%d:%s",
                k,
                trim(e.stored().hue()),
                e.stored().tone(),
                e.userChosen() ? "user" : "suggested")));
        store.set(String.join(";", parts));
        rebuild();
    }

    private static String trim(double d) {
        return d == Math.rint(d) ? Long.toString((long) d) : String.format(Locale.ROOT, "%.2f", d);
    }

    private void rebuild() {
        String css = css(entries);
        stylesheet.set(
                "data:text/css;base64," + Base64.getEncoder().encodeToString(css.getBytes(StandardCharsets.UTF_8)));
    }

    /** The palette stylesheet text: per theme, one block per modality plus the neutral one. */
    static String css(Map<String, Entry> entries) {
        StringBuilder sb = new StringBuilder("/* QPSC modality palette, generated by ModalityPalette */\n");
        for (Theme t : Theme.values()) {
            String th = "qpsc-theme-" + t.name().toLowerCase(Locale.ROOT);
            String neutral = ModalityColors.NEUTRAL.get(t);
            block(sb, th, ModalityIdentity.NONE.cssClass(), neutral, neutral);
            entries.forEach((k, e) -> {
                double h = e.stored().hue();
                int tone = e.stored().tone();
                block(sb, th, "qpsc-mod-" + k, ModalityColors.line(h, tone, t), ModalityColors.band(h, tone, t));
            });
        }
        return sb.toString();
    }

    private static void block(StringBuilder sb, String themeClass, String modClass, String line, String band) {
        sb.append(".qpsc-root.")
                .append(themeClass)
                .append('.')
                .append(modClass)
                .append(", .")
                .append(themeClass)
                .append(" .")
                .append(modClass)
                .append(" { -q-mod-line: ")
                .append(line)
                .append("; -q-mod-band: ")
                .append(band)
                .append("; -q-on-mod: ")
                .append(ModalityColors.textOn(band))
                .append("; }\n");
    }
}
