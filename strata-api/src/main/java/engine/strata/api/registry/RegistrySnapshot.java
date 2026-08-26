package engine.strata.api.registry;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An ordered record of which {@link Identifier} owned which numeric ids at the moment it
 * was taken.
 *
 * <p>{@link Registry} hands out numeric ids by insertion order, and those ids — with the
 * global block-state ids derived from them — are what chunk storage holds per voxel.
 * Nothing in the registry records which id meant which identifier, so <b>changing the addon
 * set or the load order silently reinterprets every stored id</b>, and a world saved with
 * one addon list reads back as a different world. A snapshot writes the mapping down, so a
 * saved id can be translated into whatever id space is live now.
 *
 * <p>One type serves both consumers: a save stores the snapshot it was written with and
 * remaps on load, and the network handshake sends the server's at login for the client to
 * remap to.
 *
 * <h2>Runs, not single ids</h2>
 *
 * <p>Each entry claims a contiguous <em>run</em> of ids, given by {@link Entry#span()}. A
 * plain registry entry spans {@code 1}; a block whose states are interned into a flat table
 * owns one run spanning every state it declares, because that is how the table lays them
 * out. Without the span, an identifier-to-id map could remap block ids but not the state
 * ids that actually reach disk — a state id depends on how many states every earlier block
 * declared, as well as on the block order.
 *
 * <h2>Version compatibility</h2>
 *
 * <p>The encoded form carries {@link #FORMAT_VERSION}, and decoding rejects a version it
 * does not understand rather than misreading it. A future migration chain hooks in at
 * {@link #decode(byte[])}, deliberately the single entry point for reading one back.
 *
 * <p>Immutable and safe to share across threads.
 */
public final class RegistrySnapshot {

    /**
     * The encoding version written into every snapshot, bumped whenever the byte layout
     * changes in a way an older reader could not interpret. {@link #decode(byte[])} refuses
     * anything newer, so a save from a future build fails loudly instead of being misread.
     */
    public static final int FORMAT_VERSION = 1;

    /** Leading magic, {@code "STRS"}, so a truncated or wrong file is rejected immediately. */
    private static final int MAGIC = 0x53545253;

    private final Identifier registryId;
    private final List<Entry> entries;
    private final Map<Identifier, Entry> byIdentifier;
    private final int idBound;

    private RegistrySnapshot(Identifier registryId, List<Entry> entries, int idBound) {
        this.registryId = registryId;
        this.entries = List.copyOf(entries);
        this.idBound = idBound;

        Map<Identifier, Entry> index = new LinkedHashMap<>(entries.size() * 2);
        for (Entry entry : this.entries) {
            index.put(entry.id(), entry);
        }
        this.byIdentifier = Collections.unmodifiableMap(index);
    }

    // ===============================================================
    // Entry
    // ===============================================================

    /**
     * One identifier and the contiguous run of numeric ids it owned, from {@code firstId}
     * for {@code span} ids — at least one.
     */
    public record Entry(Identifier id, int firstId, int span) {

        public Entry {
            if (id == null) {
                throw new IllegalArgumentException(
                        "Entry identifier must not be null");
            }
            if (firstId < 0) {
                throw new IllegalArgumentException(
                        "Entry '" + id + "' has a negative first id "
                        + firstId);
            }
            if (span < 1) {
                throw new IllegalArgumentException(
                        "Entry '" + id + "' claims a span of " + span
                        + "; every entry owns at least one id");
            }
        }

        /** The exclusive end of this run. */
        public int endId() {
            return firstId + span;
        }

        /** Whether this run covers an id. */
        public boolean covers(int numericId) {
            return numericId >= firstId && numericId < firstId + span;
        }
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Starts building a snapshot of one registry. Naming the registry is what stops a
     * snapshot being remapped against an unrelated one by mistake.
     */
    public static Builder builder(Identifier registryId) {
        return new Builder(registryId);
    }

    /**
     * Accumulates entries in id order. <b>Runs must be added ascending and contiguous from
     * zero:</b> a snapshot with a gap or an overlap does not describe a real id space, and
     * that is far cheaper to catch here than as a mis-remapped world.
     */
    public static final class Builder {

        private final Identifier registryId;
        private final List<Entry> entries = new ArrayList<>();
        private int nextId = 0;

        private Builder(Identifier registryId) {
            if (registryId == null) {
                throw new IllegalArgumentException(
                        "A snapshot must name the registry it captures");
            }
            this.registryId = registryId;
        }

        /** Appends an identifier claiming the next {@code span} ids. */
        public Builder add(Identifier id, int span) {
            Entry entry = new Entry(id, nextId, span);
            entries.add(entry);
            nextId += span;
            return this;
        }

        /**
         * Appends an identifier at an explicit position, asserting it continues the run
         * built so far — {@code firstId} must equal the current end.
         *
         * @throws IllegalArgumentException if the run is not contiguous.
         */
        public Builder add(Identifier id, int firstId, int span) {
            if (firstId != nextId) {
                throw new IllegalArgumentException(
                        "'" + id + "' claims ids from " + firstId
                        + " but the previous entry ended at " + nextId
                        + "; a snapshot must describe a contiguous id space");
            }
            return add(id, span);
        }

        /** The immutable snapshot. */
        public RegistrySnapshot build() {
            return new RegistrySnapshot(registryId, entries, nextId);
        }
    }

    // ===============================================================
    // Query
    // ===============================================================

    /** The registry this snapshot captures. */
    public Identifier registryId() {
        return registryId;
    }

    /** Every entry, in ascending id order. */
    public List<Entry> entries() {
        return entries;
    }

    /** An identifier's entry, or {@code null} if this snapshot never held it. */
    public Entry entry(Identifier id) {
        return byIdentifier.get(id);
    }

    /** The exclusive upper bound of the id space, so {@code [0, idBound)}. */
    public int idBound() {
        return idBound;
    }

    /** How many identifiers the snapshot holds. */
    public int size() {
        return entries.size();
    }

    /**
     * Whether both describe an identical id space, so no remap is needed at all — the
     * common case, and the fast path the save loader and the handshake both check first.
     */
    public boolean matches(RegistrySnapshot other) {
        return other != null
                && registryId.equals(other.registryId)
                && entries.equals(other.entries);
    }

    // ===============================================================
    // Remapping
    // ===============================================================

    /**
     * Builds the translation from this snapshot's id space into a current one.
     *
     * <p>Three cases, and the third is the reason this exists at all:
     *
     * <ul>
     *   <li><b>Present, same span.</b> The whole run maps by offset, so every state
     *       of the block keeps its property values.</li>
     *   <li><b>Present, different span.</b> The identifier survives but its run
     *       changed size, which means it gained or lost properties since the save.
     *       Offsets no longer mean the same thing, so the run collapses onto the
     *       current run's first id &mdash; the block is preserved, its property
     *       values are not.</li>
     *   <li><b>Absent.</b> The addon that declared it is gone. Destroying those ids would
     *       delete the blocks that addon placed, so the run goes to {@code unknownPolicy}
     *       instead, which allocates ids carrying the original identifier and offset and
     *       can therefore be written straight back out on the next save. Reinstalling the
     *       addon restores them exactly.</li>
     * </ul>
     *
     * @throws IllegalArgumentException if the two snapshots capture different registries.
     */
    public RegistryRemap remapTo(RegistrySnapshot current, UnknownIdPolicy unknownPolicy) {
        if (current == null) {
            throw new IllegalArgumentException(
                    "Cannot remap '" + registryId + "' onto a null snapshot");
        }
        if (!registryId.equals(current.registryId)) {
            throw new IllegalArgumentException(
                    "Cannot remap a snapshot of '" + registryId
                    + "' onto one of '" + current.registryId + "'");
        }
        if (unknownPolicy == null) {
            throw new IllegalArgumentException(
                    "Remapping '" + registryId + "' needs a policy for "
                    + "identifiers the current registry no longer holds; without one their ids "
                    + "would be silently destroyed");
        }

        if (matches(current)) {
            return RegistryRemap.identity(registryId, idBound);
        }

        int[] table = new int[idBound];
        int unknownRuns = 0;
        int collapsedRuns = 0;

        for (Entry saved : entries) {
            Entry live = current.entry(saved.id());

            if (live == null) {
                unknownRuns++;
                for (int offset = 0; offset < saved.span(); offset++) {
                    table[saved.firstId() + offset] = unknownPolicy.mapUnknown(saved.id(), offset,
                            saved.span());
                }
                continue;
            }

            if (live.span() != saved.span()) {
                collapsedRuns++;
                for (int offset = 0; offset < saved.span(); offset++) {
                    table[saved.firstId() + offset] = live.firstId();
                }
                continue;
            }

            for (int offset = 0; offset < saved.span(); offset++) {
                table[saved.firstId() + offset] = live.firstId() + offset;
            }
        }

        return RegistryRemap.of(registryId, table, unknownRuns, collapsedRuns);
    }

    /**
     * Supplies a stand-in id for an identifier that has left the registry. An
     * implementation must allocate ids that remember the original identifier, so the value
     * survives a load/save cycle unchanged rather than degrading to air; the engine's
     * reserves ids above the live state table for it.
     */
    @FunctionalInterface
    public interface UnknownIdPolicy {

        /**
         * The id to substitute for {@code id} at {@code offset} within its saved run.
         * {@code span} is that run's full length, so a whole run can be reserved
         * contiguously on the first offset.
         */
        int mapUnknown(Identifier id, int offset, int span);
    }

    // ===============================================================
    // Encoding
    // ===============================================================

    /**
     * Encodes this snapshot. Layout, all big-endian: magic, {@link #FORMAT_VERSION}, the
     * registry identifier, the entry count, the id bound, then one
     * {@code (identifier, firstId, span)} triple per entry.
     */
    public byte[] encode() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(entries.size() * 32 + 32);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeUTF(registryId.toString());
            out.writeInt(entries.size());
            out.writeInt(idBound);
            for (Entry entry : entries) {
                out.writeUTF(entry.id().toString());
                out.writeInt(entry.firstId());
                out.writeInt(entry.span());
            }
        } catch (IOException e) {
            /* A ByteArrayOutputStream cannot fail; anything here is a genuine defect. */
            throw new UncheckedIOException(
                    "Encoding the snapshot of '" + registryId
                    + "' failed", e);
        }
        return bytes.toByteArray();
    }

    /**
     * Decodes a snapshot written by {@link #encode()} — the single point at which a stored
     * one re-enters the engine, and where a save-version migration chain belongs.
     *
     * @throws IllegalArgumentException if the data is not a snapshot, or was written by a
     *                                  build this one cannot read.
     */
    public static RegistrySnapshot decode(byte[] data) {
        if (data == null || data.length < 8) {
            throw new IllegalArgumentException(
                    "Snapshot data is empty or truncated");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IllegalArgumentException(
                        "Not a registry snapshot (magic 0x"
                        + Integer.toHexString(magic) + ")");
            }

            int version = in.readInt();
            if (version > FORMAT_VERSION) {
                throw new IllegalArgumentException(
                        "Snapshot format version " + version
                        + " was written by a newer build; this one reads up to " + FORMAT_VERSION);
            }
            if (version < 1) {
                throw new IllegalArgumentException(
                        "Snapshot format version " + version
                        + " is not a valid version");
            }

            Identifier registryId = Identifier.of(in.readUTF());
            int count = in.readInt();
            int declaredBound = in.readInt();
            if (count < 0 || declaredBound < 0) {
                throw new IllegalArgumentException(
                        "Snapshot of '" + registryId
                        + "' declares a negative entry count or id bound");
            }

            Builder builder = builder(registryId);
            for (int i = 0; i < count; i++) {
                Identifier id = Identifier.of(in.readUTF());
                int firstId = in.readInt();
                int span = in.readInt();
                builder.add(id, firstId, span);
            }

            RegistrySnapshot snapshot = builder.build();
            if (snapshot.idBound != declaredBound) {
                throw new IllegalArgumentException(
                        "Snapshot of '" + registryId + "' declares an id "
                        + "bound of " + declaredBound + " but its entries cover " + snapshot.idBound);
            }
            return snapshot;
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Snapshot data is malformed or truncated", e);
        }
    }

    // ===============================================================
    // Presentation
    // ===============================================================

    @Override
    public String toString() {
        return "RegistrySnapshot[" + registryId + ", " + entries.size() + " entries, "
                + idBound + " ids]";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RegistrySnapshot other)) return false;
        return registryId.equals(other.registryId) && entries.equals(other.entries);
    }

    @Override
    public int hashCode() {
        return 31 * registryId.hashCode() + entries.hashCode();
    }
}
