package engine.strata.common.world.block;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.RegistrySnapshot;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// PlaceholderStates
// ===============================================================

/**
 * Stand-in state ids for blocks a save refers to but this build no longer has.
 *
 * <p>When an addon is removed, every block it placed becomes an identifier the
 * live registry cannot resolve. The destructive answer is to overwrite those
 * voxels with air, which quietly deletes a player's builds the first time they
 * launch without a mod. The answer here is to keep the data: each missing
 * identifier reserves a contiguous run of ids <em>above</em> the live state table,
 * remembering the identifier and how many states it claimed, so the voxels survive
 * the load and are written straight back out on the next save.
 *
 * <p>Reinstalling the addon restores those blocks exactly, properties included,
 * because the next load finds the identifier again and the offset within its run
 * still selects the same state.
 *
 * <p><strong>How a placeholder behaves while resident.</strong> Its id is outside
 * the live table, so {@link BlockStates#byGlobalId} returns {@code null} and
 * {@link BlockStates#blockIdOf} returns air. {@code Chunk.getState} already falls
 * back to air's default state for a null lookup, so a placeholder renders as
 * nothing and collides as nothing &mdash; it is invisible and intangible, but it is
 * still <em>there</em>, and that is the whole point. A read-modify-write over one
 * would replace it, which is the honest cost of not having the addon installed.
 *
 * <p>Ids begin at {@link BlockStates#count()} and are handed out in reservation
 * order. Reservation happens on whichever thread is loading a chunk, so every entry
 * point is synchronised.
 */
public final class PlaceholderStates {

    private static final Logger LOG = CoreLogger.get(PlaceholderStates.class);

    /**
     * One missing identifier and the id run standing in for it.
     *
     * @param id      the identifier the live registry does not hold.
     * @param firstId the first placeholder id reserved for it.
     * @param span    how many states it claimed in the save.
     */
    public record Missing(Identifier id, int firstId, int span) {

        /** @return the exclusive end of the reserved run. */
        public int endId() {
            return firstId + span;
        }
    }

    private static final Map<Identifier, Missing> BY_IDENTIFIER = new LinkedHashMap<>();
    private static final List<Missing> RUNS = new ArrayList<>();

    /** Next free placeholder id, or {@code -1} until the first reservation fixes the base. */
    private static int nextId = -1;

    private PlaceholderStates() {
    }

    // ===============================================================
    // Reservation
    // ===============================================================

    /**
     * Resolves the placeholder id standing in for one state of a missing block,
     * reserving the whole run on first sight.
     *
     * <p>Written to be used directly as a {@link RegistrySnapshot.UnknownIdPolicy}.
     * The run is reserved contiguously rather than per offset so the reserved ids
     * mirror the layout the block had in the save, which is what lets the whole run
     * be described by a single snapshot entry when it is written back out.
     *
     * @param id     the missing identifier.
     * @param offset the position within its saved run.
     * @param span   the full length of its saved run.
     * @return the placeholder id for that offset.
     */
    public static synchronized int idFor(Identifier id, int offset, int span) {
        Missing run = BY_IDENTIFIER.get(id);

        if (run == null) {
            run = reserve(id, span);
        } else if (run.span() != span) {
            /*
             * The same identifier turning up twice with different run lengths means
             * two saves, written against different versions of the same addon, are
             * being read into one session. Reuse the first reservation and clamp,
             * rather than reserving a second run for one identifier — a second run
             * could not be described unambiguously when written back out.
             */
            LOG.warn("'{}' was seen with {} states and now {}; "
                            + "reusing the first reservation and clamping",
                    id, run.span(), span);
        }

        int clamped = Math.min(offset, run.span() - 1);
        return run.firstId() + clamped;
    }

    private static Missing reserve(Identifier id, int span) {
        if (nextId < 0) {
            BlockStates.requireBuilt("PlaceholderStates reservation");
            nextId = BlockStates.count();
        }

        Missing run = new Missing(id, nextId, span);
        nextId += span;

        BY_IDENTIFIER.put(id, run);
        RUNS.add(run);

        LOG.info("Reserved '{}' is not registered; its {} states are held "
                        + "at ids {} to {} so the blocks it placed survive",
                id, span, run.firstId(), run.endId() - 1);
        return run;
    }

    // ===============================================================
    // Lookup
    // ===============================================================

    /**
     * @param globalId a state id.
     * @return {@code true} if it stands in for a block this build does not have.
     */
    public static synchronized boolean isPlaceholder(int globalId) {
        return globalId >= BlockStates.count() && globalId < nextId;
    }

    /**
     * @param globalId a state id.
     * @return the missing identifier it stands for, or {@code null} if the id is a
     *         real state.
     */
    public static synchronized Missing describe(int globalId) {
        for (Missing run : RUNS) {
            if (globalId >= run.firstId() && globalId < run.endId()) {
                return run;
            }
        }
        return null;
    }

    /** @return every reserved run, in reservation order. */
    public static synchronized List<Missing> runs() {
        return List.copyOf(RUNS);
    }

    /** @return how many identifiers are currently held as placeholders. */
    public static synchronized int count() {
        return RUNS.size();
    }

    // ===============================================================
    // Snapshot
    // ===============================================================

    /**
     * Extends a live block-state snapshot with the placeholder runs, producing the
     * snapshot a save should be written with.
     *
     * <p>Without this the placeholder ids in a chunk payload would be meaningless on
     * the next load: they sit above the live table, so nothing would describe them
     * and they would fail the id-bound check. Appending them makes each one a
     * first-class entry naming its original identifier, so the round trip closes and
     * reinstalling the addon resolves them back to real states.
     *
     * @param live the live id space, from {@link BlockStates#snapshot()}.
     * @return {@code live} unchanged when nothing is missing, else an extended snapshot.
     */
    public static synchronized RegistrySnapshot extend(RegistrySnapshot live) {
        if (RUNS.isEmpty()) {
            return live;
        }

        RegistrySnapshot.Builder builder = RegistrySnapshot.builder(live.registryId());
        for (RegistrySnapshot.Entry entry : live.entries()) {
            builder.add(entry.id(), entry.firstId(), entry.span());
        }
        for (Missing run : RUNS) {
            builder.add(run.id(), run.firstId(), run.span());
        }
        return builder.build();
    }

    /**
     * Discards every reservation.
     *
     * <p>For tests, which build the state table repeatedly in one JVM, and for the
     * moment a world is closed. Never call it while chunks holding placeholder ids
     * are still resident: those ids would stop resolving and the data they preserve
     * would be lost on the next save.
     */
    public static synchronized void clear() {
        BY_IDENTIFIER.clear();
        RUNS.clear();
        nextId = -1;
    }
}
