package engine.strata.common.world.block;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.RegistrySnapshot;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// BlockStates
// ===============================================================

/**
 * The flat, global table of every state of every registered block.
 *
 * <p>Each block enumerates its own states at construction, but chunk storage,
 * save files, and the network protocol need <em>one</em> dense id space across all
 * blocks rather than per-block local indices. This assigns that space once,
 * walking blocks in numeric-id order so the result is reproducible from the
 * registration order alone.
 *
 * <p>Ids must be assigned only after every block is registered &mdash; an addon
 * registering a block during its initialization entrypoint would otherwise be
 * appended after ids were handed out and shift nothing, or worse, be missing
 * entirely. {@code build} therefore refuses to run twice and is called once
 * during model resolution, after the loader has frozen the registries.
 */
public final class BlockStates {

    private static final Logger LOG = CoreLogger.get(BlockStates.class);

    /**
     * Names this id space in a {@link RegistrySnapshot}.
     *
     * <p>Deliberately distinct from the block registry's own identifier: a snapshot
     * of block <em>states</em> describes a different space from a snapshot of blocks,
     * and remapping one onto the other would silently produce nonsense. The snapshot
     * carries the name so that mistake fails loudly instead.
     */
    public static final Identifier SNAPSHOT_ID = Identifier.ofEngine("block_states");

    /** Global id → state, dense and contiguous from {@code 0}. */
    private static final List<BlockState> BY_GLOBAL_ID = new ArrayList<>();

    /**
     * Global state id → owning block's numeric id.
     *
     * <p>Chunk storage holds state ids, but the mesher, the physics probe and every
     * other consumer still ask for a block id per voxel, several thousand times per
     * chunk. Walking the state to its block and reading the numeric id off it would
     * put two dereferences on that path; this collapses it to one array read.
     */
    private static short[] blockIdByStateId = new short[0];

    /**
     * Numeric block id → global id of that block's default state.
     *
     * <p>The reverse direction, for the many call sites that still write plain block
     * ids and mean "this block in its default state".
     */
    private static int[] defaultStateIdByBlockId = new int[0];

    private static boolean built = false;

    private BlockStates() {}

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Assigns global ids to every state of every supplied block.
     *
     * @param blocks all registered blocks, in numeric-id order.
     * @throws IllegalStateException if called more than once.
     */
    public static synchronized void build(List<Block> blocks) {
        if (built) {
            throw new IllegalStateException(
                    "State table already built; ids cannot be reassigned "
                    + "without invalidating every saved world and connected client");
        }

        for (Block block : blocks) {
            for (BlockState state : block.getStateDefinition().states()) {
                state.assignGlobalId(BY_GLOBAL_ID.size());
                BY_GLOBAL_ID.add(state);
            }
        }

        blockIdByStateId = new short[BY_GLOBAL_ID.size()];
        for (int stateId = 0; stateId < BY_GLOBAL_ID.size(); stateId++) {
            blockIdByStateId[stateId] = BY_GLOBAL_ID.get(stateId).getBlock().getNumericId();
        }

        /*
         * Only blocks that went through the registry have a numeric id. A block
         * built directly — as tests do — keeps the sentinel -1 and simply has no
         * reverse entry, rather than indexing the table out of bounds.
         */
        int highestBlockId = 0;
        for (Block block : blocks) {
            highestBlockId = Math.max(highestBlockId, block.getNumericId());
        }
        defaultStateIdByBlockId = new int[highestBlockId + 1];
        for (Block block : blocks) {
            short numericId = block.getNumericId();
            if (numericId >= 0) {
                defaultStateIdByBlockId[numericId] = block.getDefaultState().getGlobalId();
            }
        }

        built = true;

        LOG.info("Built {} states across {} blocks",
                BY_GLOBAL_ID.size(), blocks.size());
    }

    /** @return {@code true} once {@link #build(List)} has run. */
    public static boolean isBuilt() {
        return built;
    }

    /**
     * Fails unless the state table has been built.
     *
     * <p>Chunk storage holds state ids, so a chunk created before the table exists
     * would resolve every write to id {@code 0} and silently store air &mdash; a
     * whole world of nothing, with no error anywhere. Callers that depend on the
     * table assert it up front so the mistake surfaces at its cause.
     *
     * @param caller what needed the table, named in the failure.
     * @throws IllegalStateException if the table has not been built.
     */
    public static void requireBuilt(String caller) {
        if (!built) {
            throw new IllegalStateException(
                    caller + " needs the block-state table, which "
                    + "has not been built. It is built once after the loader freezes the "
                    + "registries; a test must call BlockStates.build(BlockRegistry.getAll()) "
                    + "first, or every voxel written would silently resolve to air.");
        }
    }

    // ===============================================================
    // Lookup
    // ===============================================================

    /**
     * Resolves a state from its global id.
     *
     * @param globalId the id as stored in a chunk, save file, or packet.
     * @return the state, or {@code null} if the id is out of range. A caller
     *         reading untrusted data must handle {@code null} rather than assume a
     *         valid id.
     */
    public static BlockState byGlobalId(int globalId) {
        if (globalId < 0 || globalId >= BY_GLOBAL_ID.size()) {
            return null;
        }
        return BY_GLOBAL_ID.get(globalId);
    }

    /**
     * Resolves the block owning a state, without materialising the state object.
     *
     * <p>One array read. This is the hot path: chunk storage holds state ids, and
     * the mesher asks for a block id per voxel.
     *
     * @param globalId a global state id.
     * @return the owning block's numeric id, or {@code 0} (air) if out of range.
     */
    public static short blockIdOf(int globalId) {
        if (globalId < 0 || globalId >= blockIdByStateId.length) {
            return 0;
        }
        return blockIdByStateId[globalId];
    }

    /**
     * Resolves a block's default state id.
     *
     * @param blockId a numeric block id.
     * @return the global id of that block's default state, or {@code 0} if out of range.
     */
    public static int defaultStateIdOf(short blockId) {
        if (blockId < 0 || blockId >= defaultStateIdByBlockId.length) {
            return 0;
        }
        return defaultStateIdByBlockId[blockId];
    }

    /** @return the total number of states; the exclusive upper bound of the id space. */
    public static int count() {
        return BY_GLOBAL_ID.size();
    }

    /**
     * @return the number of bits needed to store one state id, which is what the
     *         palette in a chunk will pack to.
     */
    public static int bitsPerState() {
        int count = BY_GLOBAL_ID.size();
        return count <= 1 ? 1 : (32 - Integer.numberOfLeadingZeros(count - 1));
    }

    /** @return every state, in global-id order. */
    public static List<BlockState> all() {
        return List.copyOf(BY_GLOBAL_ID);
    }

    // ===============================================================
    // Snapshot
    // ===============================================================

    /**
     * Captures the current id space as a {@link RegistrySnapshot}, so ids written to
     * disk or sent over the wire can be translated back later.
     *
     * <p>One entry per block, spanning every state that block declares. The span is
     * what makes the snapshot usable here at all: a state id depends on how many
     * states every <em>earlier</em> block declared as well as on the block order, so
     * an identifier-to-id map without run lengths could not reconstruct it. Because
     * {@link #build(List)} lays each block's states out contiguously, the runs fall
     * straight out of a single walk of the table.
     *
     * @return the snapshot of the live block-state id space.
     * @throws IllegalStateException if the state table has not been built.
     */
    public static synchronized RegistrySnapshot snapshot() {
        requireBuilt("RegistrySnapshot capture");

        RegistrySnapshot.Builder builder = RegistrySnapshot.builder(SNAPSHOT_ID);
        int globalId = 0;
        while (globalId < BY_GLOBAL_ID.size()) {
            Block block = BY_GLOBAL_ID.get(globalId).getBlock();
            int span = block.getStateDefinition().states().size();
            builder.add(block.getId(), globalId, span);
            globalId += span;
        }
        return builder.build();
    }

    /**
     * Discards the table so a fresh one can be built.
     *
     * <p>Exists for tests, which register blocks repeatedly in one JVM. Never call
     * it from engine code: live chunks hold ids into the current table.
     */
    static synchronized void resetForTesting() {
        /*
         * Unassign before forgetting. The states in this table are the registry's own
         * and outlive any one test, so a table cleared while they still hold ids makes
         * the next build throw on the first block it reaches — a failure that lands in
         * whichever class happens to run next rather than in the one that caused it.
         */
        for (BlockState state : BY_GLOBAL_ID) {
            state.clearGlobalId();
        }
        BY_GLOBAL_ID.clear();
        blockIdByStateId = new short[0];
        defaultStateIdByBlockId = new int[0];
        built = false;
        /*
         * Placeholder ids are allocated from the top of this table, so a reservation
         * that outlived the table it was sized against would overlap real states.
         */
        PlaceholderStates.clear();
    }
}
