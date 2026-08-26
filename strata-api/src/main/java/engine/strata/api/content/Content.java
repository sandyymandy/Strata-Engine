package engine.strata.api.content;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataFormatException;
import engine.strata.api.data.DataJson;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// ===============================================================
// Content
// ===============================================================

/**
 * What the data actually declares.
 *
 * <p>The engine could always ask for a file by name. It could not ask what files there
 * were, which meant every piece of data-driven content had to be named somewhere in Java
 * before it could exist &mdash; a material nobody referenced was invisible, and there was
 * no way to write "load every one of these".
 *
 * <pre>{@code
 * Content.register(MATERIALS);              // Java says what kinds of thing exist
 *
 * Content.ids(MATERIALS)                    // what the data declares, without reading it
 * Content.get(MATERIALS, id)                // one, read and remembered
 * Content.entries(MATERIALS)                // all of them, read
 * }</pre>
 *
 * <h2>Listing is cheap; reading is not, so they are separate</h2>
 *
 * <p>{@link #ids} walks the packs and costs a directory listing. {@link #get} parses,
 * validates and decodes one file the first time it is asked and remembers the result.
 * Nothing is read at boot: an addon shipping four hundred models pays for the ones the
 * game reaches, exactly as before, while still being able to say it has four hundred.
 *
 * <h2>An unreadable file costs itself and nothing else</h2>
 *
 * <p>A file that will not read is reported through {@link #failures()} and skipped, which
 * is the standing rule for assets: failing the whole session over one material is worse
 * than drawing without it. The loader reports what accumulated, once, rather than each
 * reader logging in its own words.
 */
public final class Content {

    private static final Map<Identifier, ContentType<?>> types = new LinkedHashMap<>();

    /** Decoded entries, per type. Populated on first ask and kept. */
    private static final Map<Identifier, Map<Identifier, Object>> entries =
            new ConcurrentHashMap<>();

    private static final Map<Identifier, Set<Identifier>> listings = new ConcurrentHashMap<>();

    private static final List<String> failures = Collections.synchronizedList(new ArrayList<>());

    private Content() {
    }

    // ===============================================================
    // Declaration
    // ===============================================================

    /**
     * Declares a kind of data-driven content.
     *
     * @param type the declaration.
     * @throws IllegalStateException if that identifier already names a different kind.
     */
    public static synchronized void register(ContentType<?> type) {
        ContentType<?> existing = types.get(type.id());
        if (existing != null && !existing.equals(type)) {
            throw new IllegalStateException(
                    "'" + type.id() + "' already names " + existing
                    + ", so it cannot also name " + type);
        }
        types.put(type.id(), type);
    }

    /** @return every declared kind, in declaration order. */
    public static synchronized Collection<ContentType<?>> types() {
        return List.copyOf(types.values());
    }

    // ===============================================================
    // Asking
    // ===============================================================

    /**
     * What the data declares, without reading any of it.
     *
     * @param <T>  what one entry becomes.
     * @param type the kind to list.
     * @return every entry's identifier, across every mounted pack and the engine's own
     *         assets. Empty if the resource system is not up yet.
     */
    public static <T> Set<Identifier> ids(ContentType<T> type) {
        Set<Identifier> known = listings.get(type.id());
        if (known != null) {
            return known;
        }

        Set<Identifier> found = new LinkedHashSet<>();
        try {
            ResourceManager resources = ResourceProvider.resourceManager();
            for (Identifier file : resources.listAssets(type.directory(), type.extension())) {
                Identifier entry = type.entryOf(file);
                if (entry != null) {
                    found.add(entry);
                }
            }
        } catch (IOException | RuntimeException notListable) {
            failures.add(type.id() + " could not be listed: " + notListable.getMessage());
            return Set.of();
        }

        Set<Identifier> listing = Collections.unmodifiableSet(found);
        listings.put(type.id(), listing);
        return listing;
    }

    /**
     * One entry, read the first time it is asked for.
     *
     * @param <T>  what one entry becomes.
     * @param type the kind.
     * @param id   the entry's name.
     * @return the entry, or empty if there is no such file or it could not be read.
     */
    public static <T> Optional<T> get(ContentType<T> type, Identifier id) {
        Map<Identifier, Object> loaded =
                entries.computeIfAbsent(type.id(), key -> new ConcurrentHashMap<>());

        Object cached = loaded.get(id);
        if (cached != null) {
            return Optional.of(castTo(type, cached));
        }

        Optional<T> read = read(type, id);
        read.ifPresent(value -> loaded.put(id, value));
        return read;
    }

    /**
     * Every entry of a kind, read.
     *
     * @param <T>  what one entry becomes.
     * @param type the kind.
     * @return each entry that could be read, keyed by name, in listing order.
     */
    public static <T> Map<Identifier, T> entries(ContentType<T> type) {
        Map<Identifier, T> all = new LinkedHashMap<>();
        for (Identifier id : ids(type)) {
            get(type, id).ifPresent(value -> all.put(id, value));
        }
        return Collections.unmodifiableMap(all);
    }

    // ===============================================================
    // Failures
    // ===============================================================

    /** @return what could not be read since the last {@link #clear()}, in the order it happened. */
    public static List<String> failures() {
        synchronized (failures) {
            return List.copyOf(failures);
        }
    }

    /**
     * Forgets every listing, every entry read, and every failure. Called when the packs
     * change, since what exists is a property of the packs rather than of the run.
     */
    public static void clear() {
        entries.clear();
        listings.clear();
        failures.clear();
    }

    // ===============================================================
    // Reading
    // ===============================================================

    private static <T> Optional<T> read(ContentType<T> type, Identifier id) {
        Identifier file = type.fileOf(id);
        String source = file.getResourcePath("assets");

        try (InputStream stream = open(file)) {
            if (stream == null) {
                return Optional.empty();
            }
            DataContainer data = type.schema().read(DataJson.parse(stream, source), source);
            return Optional.ofNullable(type.reader().apply(id, data));
        } catch (DataFormatException notReadable) {
            failures.add(notReadable.getMessage());
            return Optional.empty();
        } catch (IOException | RuntimeException failed) {
            failures.add("\"" + source + "\" could not be read: " + failed);
            return Optional.empty();
        }
    }

    private static InputStream open(Identifier file) throws IOException {
        return ResourceProvider.resourceManager().getAsset(file).orElse(null);
    }

    @SuppressWarnings("unchecked")
    private static <T> T castTo(ContentType<T> type, Object value) {
        return (T) value;
    }
}
