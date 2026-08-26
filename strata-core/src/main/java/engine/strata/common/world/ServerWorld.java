package engine.strata.common.world;

import engine.strata.api.data.DataContainer;
import engine.strata.common.entity.Entity;
import engine.strata.server.network.ServerPlayerEntity;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.behaviour.BlockContactDispatcher;
import engine.strata.common.world.block.behaviour.BlockUpdateDispatcher;
import engine.strata.common.world.chunk.ChunkGenerator;
import engine.strata.common.world.storage.WorldStorage;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// ===============================================================
// ServerWorld
// ===============================================================

/**
 * The authoritative world: it generates its own terrain, saves it, and runs block
 * behaviour.
 *
 * <p>Everything here is something exactly one world in a session may do. Terrain
 * comes from a {@link ChunkGenerator} rather than from anywhere else; edited
 * chunks reach disk through a {@link WorldStorage}; and every gameplay block write
 * announces itself through the block dispatchers, so the blocks around a change
 * get to react to it. A mirror of this world does none of that and receives the
 * results instead.
 *
 * <p>World generation deliberately does not come through {@link #setBlock}: it
 * writes straight into the chunk, so filling a chunk with terrain fires no hooks
 * and cascades no neighbour updates. Terrain appearing is not an event anything
 * should react to.
 */
public final class ServerWorld extends World {

    private static final Logger LOG = CoreLogger.get(ServerWorld.class);

    private final ChunkGenerator chunkGenerator;

    /**
     * This world's save directory and write-behind save thread, or {@code null} when
     * the world is not persisted.
     *
     * <p>Optional rather than required so a transient world &mdash; a test fixture,
     * or a future preview render &mdash; needs no filesystem at all.
     */
    private final WorldStorage storage;

    /**
     * Fires block behaviour for the blocks entities touch. Holds a reused context
     * cursor, so it is per-world rather than created per tick.
     */
    private final BlockContactDispatcher blockContactDispatcher =
            new BlockContactDispatcher(this);

    /**
     * Fires placement, removal and neighbour hooks around every gameplay block
     * write. Holds a cursor per nesting level, so it is per-world.
     */
    private final BlockUpdateDispatcher blockUpdateDispatcher =
            new BlockUpdateDispatcher(this);

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a transient world, which generates terrain but keeps none of it.
     *
     * @param worldName a human-readable name.
     * @param seed      the generation seed.
     */
    public ServerWorld(String worldName, long seed) {
        this(worldName, seed, null);
    }

    /**
     * Creates a persisted world and its chunk system.
     *
     * <p>The seed must be the one the storage holds, not a freshly chosen one. Only
     * edited chunks are saved and the rest is regenerated, so opening a world with a
     * different seed would surround every saved chunk with terrain that no longer
     * matches it &mdash; which is why the caller reads {@code storage.level().seed()}
     * rather than passing its own.
     *
     * @param worldName a human-readable name.
     * @param seed      the generation seed, taken from the storage's level data.
     * @param storage   the save directory, or {@code null} for a transient world.
     */
    public ServerWorld(String worldName, long seed, WorldStorage storage) {
        super(worldName, seed,
                storage == null ? DataContainer.create() : storage.worldData().data());
        this.storage = storage;

        getChunkManager().setStorage(storage);
        this.chunkGenerator = new ChunkGenerator(getChunkManager(), seed);

        LOG.info("Creating world '{}' with seed {} ({})",
                worldName, seed, storage == null ? "not persisted" : "persisted");
    }

    // ===============================================================
    // Sides
    // ===============================================================

    @Override
    public boolean isClient() {
        return false;
    }

    // ===============================================================
    // Chunk Supply
    // ===============================================================

    @Override
    protected void startChunkSupply() {
        chunkGenerator.start();
    }

    @Override
    protected void stopChunkSupply() {
        chunkGenerator.stop();
    }

    @Override
    protected void requestChunk(int chunkX, int chunkY, int chunkZ) {
        chunkGenerator.requestGeneration(chunkX, chunkY, chunkZ);
    }

    /**
     * Fires block-contact behaviour after the entity has moved but before the
     * physics step, so a velocity change from something like a conveyor is consumed
     * by this tick's simulation instead of arriving one tick late.
     */
    @Override
    protected void afterEntityTick(Entity entity) {
        blockContactDispatcher.dispatch(entity);
    }

    // ===============================================================
    // Blocks
    // ===============================================================

    /**
     * Fires the outgoing block's removal hook, the incoming block's placement
     * hook, and a neighbour update around the write. This is the funnel every
     * gameplay block change passes through.
     */
    @Override
    public void setBlock(BlockPos pos, short blockId) {
        Block outgoing = getBlock(pos);
        blockUpdateDispatcher.beforeWrite(pos, outgoing);

        writeBlock(pos, blockId);
        announce(pos);

        blockUpdateDispatcher.afterWrite(pos, BlockRegistry.getByNumericId(blockId));
    }

    /**
     * Fires the same removal, placement and neighbour hooks as
     * {@link #setBlock(BlockPos, short)}, which writes a block in its default state.
     */
    @Override
    public void setState(BlockPos pos, BlockState state) {
        if (state == null) {
            return;
        }
        Block outgoing = getBlock(pos);
        blockUpdateDispatcher.beforeWrite(pos, outgoing);

        writeState(pos, state);
        announce(pos);

        blockUpdateDispatcher.afterWrite(pos, state.getBlock());
    }

    /**
     * @return the dispatcher used to validate and announce block changes.
     */
    public BlockUpdateDispatcher blockUpdates() {
        return blockUpdateDispatcher;
    }

    // ===============================================================
    // Players
    // ===============================================================

    /**
     * The players this world is simulating.
     *
     * <p>Held separately from the entity list because almost everything a server does
     * per tick is per <em>player</em> rather than per entity: what to stream, what to
     * send, whose reach to check. Walking every entity to find them again each time
     * would be a scan of thousands to find one.
     *
     * <p>Copy-on-write, because the tick reads this constantly and players join and
     * leave rarely.
     */
    private final List<ServerPlayerEntity> players = new CopyOnWriteArrayList<>();

    /**
     * Adds a player to the world.
     *
     * @param player the player to add.
     */
    public void addPlayer(ServerPlayerEntity player) {
        if (player == null) {
            LOG.warn("Attempted to add a null player");
            return;
        }
        addEntity(player);
        players.add(player);
        LOG.info("{} joined '{}' ({} online)",
                player.getUuid(), getWorldName(), players.size());
    }

    /**
     * Removes a player from the world.
     *
     * @param player the player to remove.
     */
    public void removePlayer(ServerPlayerEntity player) {
        if (player == null || !players.remove(player)) {
            return;
        }
        removeEntity(player);
        LOG.info("{} left '{}' ({} online)",
                player.getUuid(), getWorldName(), players.size());
    }

    /** @return the players in this world, in join order. */
    public List<ServerPlayerEntity> players() {
        return players;
    }

    // ===============================================================
    // Watching Changes
    // ===============================================================

    /**
     * Told about every gameplay block write, so it can be sent to whoever is
     * mirroring this world.
     *
     * <p>Hooked here rather than at the call sites because this class is already the
     * funnel every gameplay change passes through &mdash; the same property that lets
     * the block hooks fire in one place. Generation deliberately does not come
     * through it, which is correct: a chunk that has not been sent yet needs no
     * updates, and one that has is sent whole.
     */
    @FunctionalInterface
    public interface BlockChangeListener {

        /**
         * @param pos     the position written.
         * @param stateId the state now there, from the global state table.
         */
        void onBlockChanged(BlockPos pos, int stateId);
    }

    private BlockChangeListener blockChangeListener;

    /**
     * Registers the listener told about block writes, replacing any previous one.
     *
     * @param listener the listener, or {@code null} to clear.
     */
    public void setBlockChangeListener(BlockChangeListener listener) {
        this.blockChangeListener = listener;
    }

    private void announce(BlockPos pos) {
        BlockChangeListener listener = this.blockChangeListener;
        if (listener != null) {
            BlockState state = getState(pos);
            listener.onBlockChanged(pos, state == null ? 0 : state.getGlobalId());
        }
    }

    // ===============================================================
    // Persistence
    // ===============================================================

    /**
     * Hands every edited chunk to storage and waits for the queue to drain.
     *
     * <p>Blocks, so it is for an explicit save or a shutdown &mdash; never the tick.
     * Ordinary play needs no call here at all: chunks reach disk as they unload, and
     * that is the whole point of tracking them dirty.
     */
    public void save() {
        if (storage == null) {
            return;
        }
        getChunkManager().saveAllDirty();
        storage.flush();
        /*
         * World-level data last, so the metadata file is only refreshed once every
         * chunk it describes has actually landed.
         */
        storage.writeWorldData(storage.worldData().touched());
        LOG.info("World '{}' saved ({} chunks written this session)",
                getWorldName(), storage.chunksWritten());
    }

    // ===============================================================
    // Access & Teardown
    // ===============================================================

    public ChunkGenerator getChunkGenerator() {
        return chunkGenerator;
    }

    /** @return this world's save directory, or {@code null} if it is not persisted. */
    public WorldStorage getStorage() {
        return storage;
    }

    /**
     * Storage closes last. {@code clear()} hands every remaining edited chunk to
     * it, so closing before that would drop the last of the session's work.
     */
    @Override
    public void shutdown() {
        super.shutdown();

        if (storage != null) {
            storage.close();
            LOG.info("Storage for '{}' closed", getWorldName());
        }
    }
}
