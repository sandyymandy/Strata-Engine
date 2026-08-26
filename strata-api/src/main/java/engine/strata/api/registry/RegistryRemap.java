package engine.strata.api.registry;

// ===============================================================
// RegistryRemap
// ===============================================================

/**
 * The translation from a saved (or remote) numeric id space into the live one.
 *
 * <p>Produced by {@link RegistrySnapshot#remapTo}. A save's chunk payloads and a
 * connecting client's packets both carry ids that meant something in the id space
 * they were written against; this turns each of those into the id that means the
 * same thing here.
 *
 * <p>Backed by a dense {@code int[]} indexed by the saved id, because the lookup
 * runs once per palette entry of every chunk read &mdash; a branch and an array
 * read, with no hashing. The table spans the saved id space rather than the live
 * one, so an id the save could never have produced is out of range and rejected.
 *
 * <p>The overwhelmingly common case is that nothing changed at all, which
 * {@link #identity} represents with no table and a mapping that is the identity
 * function. Loaders should check {@link #isIdentity()} and skip the remap pass
 * entirely rather than walking every palette for no change.
 *
 * <p>Immutable and safe to share across threads.
 */
public final class RegistryRemap {

    private final Identifier registryId;

    /** Saved id &rarr; live id, or {@code null} when this is the identity remap. */
    private final int[] table;

    private final int savedIdBound;
    private final int unknownRuns;
    private final int collapsedRuns;

    private RegistryRemap(Identifier registryId, int[] table, int savedIdBound,
                          int unknownRuns, int collapsedRuns) {
        this.registryId = registryId;
        this.table = table;
        this.savedIdBound = savedIdBound;
        this.unknownRuns = unknownRuns;
        this.collapsedRuns = collapsedRuns;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates the no-op remap for an id space that has not changed.
     *
     * @param registryId   the registry being remapped.
     * @param savedIdBound the exclusive upper bound of the id space.
     * @return an identity remap.
     */
    static RegistryRemap identity(Identifier registryId, int savedIdBound) {
        return new RegistryRemap(registryId, null, savedIdBound, 0, 0);
    }

    /**
     * Creates a remap from a fully populated translation table.
     *
     * @param registryId    the registry being remapped.
     * @param table         saved id &rarr; live id, dense over the saved id space.
     * @param unknownRuns   how many identifiers went through the unknown-id policy.
     * @param collapsedRuns how many identifiers survived but changed run length.
     * @return the remap.
     */
    static RegistryRemap of(Identifier registryId, int[] table, int unknownRuns, int collapsedRuns) {
        return new RegistryRemap(registryId, table, table.length, unknownRuns, collapsedRuns);
    }

    // ===============================================================
    // Translation
    // ===============================================================

    /**
     * Translates one id.
     *
     * @param savedId an id as stored in the save or received from the wire.
     * @return the equivalent id in the live space.
     * @throws IllegalArgumentException if the id lies outside the saved id space,
     *                                  which means the data did not come from the
     *                                  snapshot it claims to have been written with.
     */
    public int map(int savedId) {
        if (savedId < 0 || savedId >= savedIdBound) {
            throw new IllegalArgumentException(
                    "Id " + savedId + " lies outside the saved id space of '"
                    + registryId + "' (0 to " + savedIdBound + "); the data does not match the "
                    + "snapshot it was stored with");
        }
        return table == null ? savedId : table[savedId];
    }

    // ===============================================================
    // Query
    // ===============================================================

    /**
     * @return {@code true} when every id maps to itself, so a loader can skip the
     *         remap pass entirely. The usual case: nothing about the addon set or
     *         load order changed since the save was written.
     */
    public boolean isIdentity() {
        return table == null;
    }

    /** @return the registry this remap applies to. */
    public Identifier registryId() {
        return registryId;
    }

    /** @return the exclusive upper bound of the saved id space this remap accepts. */
    public int savedIdBound() {
        return savedIdBound;
    }

    /**
     * @return how many saved identifiers the live registry no longer holds, and
     *         which were therefore routed through the unknown-id policy. Non-zero
     *         means an addon was removed since the save was written.
     */
    public int unknownRuns() {
        return unknownRuns;
    }

    /**
     * @return how many saved identifiers survived but changed the number of ids they
     *         own. Non-zero means a block gained or lost properties, so those
     *         positions kept their block but fell back to its first state.
     */
    public int collapsedRuns() {
        return collapsedRuns;
    }

    /** @return {@code true} if anything at all was lost or substituted. */
    public boolean isLossy() {
        return unknownRuns > 0 || collapsedRuns > 0;
    }

    @Override
    public String toString() {
        if (isIdentity()) {
            return "RegistryRemap[" + registryId + ", identity]";
        }
        return "RegistryRemap[" + registryId + ", " + savedIdBound + " ids, "
                + unknownRuns + " unknown, " + collapsedRuns + " collapsed]";
    }
}
