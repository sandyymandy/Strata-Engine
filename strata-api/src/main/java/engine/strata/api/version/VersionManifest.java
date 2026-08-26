package engine.strata.api.version;

import engine.strata.api.data.DataContainer;
import engine.strata.api.registry.Identifier;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// VersionManifest
// ===============================================================

/**
 * Every format revision a save was written with, recorded in one place.
 *
 * <p>Each stored structure already carries its own revision, which is enough to
 * read it but not enough to <em>reason</em> about a save. Discovering that a chunk
 * payload is from a newer build halfway through streaming terrain is far too late:
 * by then the world is open, the player is in it, and the only options are to crash
 * or to carry on misreading. A manifest in the world's metadata answers the question
 * up front, before a single region file is touched, and answers it for every format
 * at once rather than for whichever one happened to fail first.
 *
 * <p>That is also what makes a world-select screen possible: it can mark a world as
 * needing an upgrade, or as being from a newer build, without opening it.
 *
 * <p>Immutable. Build one with {@link #current()} when writing, decode one when
 * reading, and compare with {@link #inspect()}.
 */
public final class VersionManifest {

    /** Reserved key under which a manifest is stored inside a container. */
    private static final String MANIFEST_KEY = "#formats";

    private final Map<Identifier, Integer> versions;

    private VersionManifest(Map<Identifier, Integer> versions) {
        this.versions = Collections.unmodifiableMap(versions);
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @return a manifest of every <em>save</em> format this build currently writes.
     *         What a save records at the moment it is written.
     *
     * <p>Asset formats are deliberately absent. A model, a skin or a clip lives in
     * the game archive and is never written into a save, so recording its revision
     * here would describe something the save does not contain &mdash; and because a
     * revision outside range refuses to open a world, it would make a world
     * unopenable because of a file that is not in it.
     */
    public static VersionManifest current() {
        Map<Identifier, Integer> versions = new LinkedHashMap<>();
        for (FormatVersion format : FormatVersion.allOf(FormatVersion.Scope.SAVE)) {
            versions.put(format.id(), format.current());
        }
        return new VersionManifest(versions);
    }

    /**
     * @param versions an explicit format-to-revision map.
     * @return the manifest.
     */
    public static VersionManifest of(Map<Identifier, Integer> versions) {
        return new VersionManifest(new LinkedHashMap<>(versions));
    }

    /** @return an empty manifest, as a save written before manifests existed has. */
    public static VersionManifest empty() {
        return new VersionManifest(new LinkedHashMap<>());
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the recorded revisions, keyed by format. */
    public Map<Identifier, Integer> versions() {
        return versions;
    }

    /**
     * @param format a format identifier.
     * @return the recorded revision, or {@code -1} if this manifest does not mention it.
     */
    public int versionOf(Identifier format) {
        Integer found = versions.get(format);
        return found == null ? -1 : found;
    }

    /** @return {@code true} if nothing was recorded. */
    public boolean isEmpty() {
        return versions.isEmpty();
    }

    // ===============================================================
    // Inspection
    // ===============================================================

    /**
     * Judges every recorded revision against what this build can read.
     *
     * <p>A format recorded here that this build has never registered comes back as
     * {@link Compatibility#UNKNOWN} rather than being ignored. It usually means an
     * addon is not installed, and its data is still sitting in the save; silently
     * dropping it from the report is how that data gets quietly overwritten.
     *
     * @return the report.
     */
    public VersionReport inspect() {
        List<VersionReport.Entry> entries = new ArrayList<>(versions.size());
        for (Map.Entry<Identifier, Integer> recorded : versions.entrySet()) {
            FormatVersion known = FormatVersion.find(recorded.getKey());
            Compatibility verdict = known == null
                    ? Compatibility.UNKNOWN
                    : known.check(recorded.getValue());
            entries.add(new VersionReport.Entry(
                    recorded.getKey(), recorded.getValue(), verdict, known));
        }

        /*
         * Formats this build has that the save does not mention are not reported as
         * problems. A save simply predates them, and they will be written on the next
         * save; treating that as an incompatibility would flag every world once per
         * new format.
         */
        return new VersionReport(entries);
    }

    // ===============================================================
    // Encoding
    // ===============================================================

    /**
     * Writes this manifest into a container under a reserved key.
     *
     * @param target the container to write into.
     * @return {@code target}, for chaining.
     */
    public DataContainer writeTo(DataContainer target) {
        DataContainer encoded = DataContainer.create();
        for (Map.Entry<Identifier, Integer> entry : versions.entrySet()) {
            encoded.putInt(entry.getKey().toString(), entry.getValue());
        }
        return target.putCompound(MANIFEST_KEY, encoded);
    }

    /**
     * Removes a manifest from a container, returning it for chaining.
     *
     * <p>Called after {@link #readFrom} so the container handed to addons holds only their
     * own data. The manifest is engine bookkeeping stored in the same place for
     * convenience, and leaving it visible would invite something to write to it.
     */
    public static DataContainer stripFrom(DataContainer source) {
        source.remove(MANIFEST_KEY);
        return source;
    }

    /** Reads a manifest back out, or an empty one if the container predates manifests. */
    public static VersionManifest readFrom(DataContainer source) {
        if (!source.contains(MANIFEST_KEY)) {
            return empty();
        }
        DataContainer encoded = source.getCompound(MANIFEST_KEY);
        Map<Identifier, Integer> versions = new LinkedHashMap<>();
        for (String key : encoded.keys()) {
            versions.put(Identifier.of(key), encoded.getInt(key));
        }
        return new VersionManifest(versions);
    }

    @Override
    public String toString() {
        return "VersionManifest" + versions;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VersionManifest other && versions.equals(other.versions);
    }

    @Override
    public int hashCode() {
        return versions.hashCode();
    }
}
