package engine.strata.api.data;

// ===============================================================
// PersistentDataHolder
// ===============================================================

/**
 * Something an addon can attach durable data to.
 *
 * <p>Implemented by worlds, chunks and entities. The point is that an addon needs
 * somewhere to keep state that outlives a session without the engine knowing
 * anything about that state: a quest flag on a world, a claim owner on a chunk, a
 * tame timer on an entity. Without this the only options are a parallel save file
 * of the addon's own, which cannot be kept in step with the world it describes, or
 * a change to the engine for every addon that wants to remember something.
 *
 * <h2>Namespacing is the caller's job</h2>
 *
 * <p>One container is shared by every addon attached to the same holder, so keys
 * must be namespaced &mdash; {@code "myaddon:claim_owner"}, not {@code "owner"}.
 * Nothing enforces it, because a holder cannot tell who is asking, and a scheme
 * that guessed would be wrong the first time two addons cooperated deliberately.
 *
 * <h2>Unknown data survives</h2>
 *
 * <p>{@link DataContainer} round-trips entries it does not recognise, so playing
 * once without an addon installed does not discard what that addon was keeping.
 * That guarantee is what makes a shared container safe to hand out.
 */
public interface PersistentDataHolder {

    /**
     * Returns this holder's data, creating an empty container the first time.
     *
     * <p>Never {@code null}, so a caller can always write. The returned container is
     * live rather than a copy: writes to it are writes to the holder.
     *
     * <p><strong>Implementations may treat this call as an intent to modify</strong>
     * and mark themselves as needing to be saved, because a mutable container handed
     * out cannot report back when it is changed. Use {@link #hasPersistentData()} to
     * test for data without that side effect.
     *
     * @return the live data container.
     */
    DataContainer persistentData();

    /**
     * @return {@code true} if any data is actually attached. The cheap, side-effect
     *         free test &mdash; a save path uses this to skip holders that have
     *         nothing, rather than calling {@link #persistentData()} and creating an
     *         empty container for every one of them.
     */
    boolean hasPersistentData();
}
