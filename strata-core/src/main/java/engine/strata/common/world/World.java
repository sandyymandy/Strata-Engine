package engine.strata.common.world;

import engine.helios.physics.PhysicsManager;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.PersistentDataHolder;
import engine.strata.common.entity.Entity;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.registries.ItemRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.chunk.ChunkManager;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkPos;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The simulation container: all entities and the entire chunk system for one world.
 *
 * <p>A {@link ServerWorld} is authoritative — it generates terrain, persists it, and runs
 * block behaviour. A {@link ClientWorld} is a mirror and does none of those things, since
 * a mirror running its own behaviour would be deciding game rules the server has already
 * decided. What they share lives here: voxel access, entity storage and lifecycle, the
 * chunk manager, the fixed-tick skeleton, and the streaming pass that follows a player.
 *
 * <p>{@link #isClient()} asks about <em>this world's authority</em>, not about the process
 * it runs in — a single-player process holds an authoritative world and a mirroring one at
 * once, so the two questions have different answers and must not become one flag.
 *
 * <p>Chunks arrive by whatever means the subclass provides. This class decides
 * <em>which</em> chunks should be resident and when, and asks through
 * {@link #requestChunk}; it never assumes where they come from.
 */
public abstract class World implements PersistentDataHolder {

    private static final Logger LOG = CoreLogger.get(World.class);

    private final ConcurrentHashMap<UUID, Entity> entities = new ConcurrentHashMap<>();
    private volatile List<Entity> entityList = new ArrayList<>();

    // Chunk system
    private final ChunkManager chunkManager;
    private final PhysicsManager physicsManager;

    /**
     * World-level addon data, held live. A persisted world seeds it from storage and writes
     * it back on save; a transient one starts empty, so an addon never has to check which
     * kind it has before writing.
     */
    private final DataContainer worldData;

    private final long seed;
    private final String worldName;

    /**
     * The chunk each player was in when the last streaming pass was dispatched.
     *
     * <p>Per player, not one shared position: two players writing to one would make the
     * movement threshold compare each against the other and fire almost every tick, and
     * every pass would then unload everything outside whichever one triggered it.
     */
    private final Map<Entity, long[]> lastStreamedChunk = new HashMap<>();

    /** When true, chunk streaming and re-mesh scheduling are paused (debug cull freeze). */
    private volatile boolean streamingPaused = false;
    /** Chunks a player must cross on some axis before a streaming pass is dispatched. */
    private static final int CHUNK_UPDATE_THRESHOLD = 1;

    /**
     * Runs the load/unload computation — an O(distance³) scan of the render volume plus an
     * O(loaded) unload scan — off the tick thread, so crossing a chunk boundary never
     * stalls the simulation. One pass at a time ({@link #streamingInFlight}); if the player
     * is still moving when it finishes, the next tick dispatches another.
     */
    private final ExecutorService streamingExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "StrataStreaming");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean streamingInFlight = new AtomicBoolean(false);

    /** Told about every streaming pass, on the streaming thread; may be {@code null}. */
    private volatile StreamingListener streamingListener;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a world and its chunk system. {@code worldData} is the live world-level
     * container, seeded from storage by a persisted world and freshly created by one
     * without.
     */
    protected World(String worldName, long seed, DataContainer worldData) {
        this.worldName = worldName;
        this.seed = seed;
        this.worldData = worldData;

        this.chunkManager = new ChunkManager();
        this.physicsManager = new PhysicsManager(this);
    }

    // ===============================================================
    // Sides
    // ===============================================================

    /**
     * Whether this world mirrors an authoritative one, and so must neither generate,
     * persist, nor run behaviour of its own.
     */
    public abstract boolean isClient();

    // ===============================================================
    // Chunk Supply
    // ===============================================================

    /** Starts whatever fills chunks for this world, called from {@link #start}. */
    protected abstract void startChunkSupply();

    /**
     * Stops it again, from {@link #shutdown()} and before anything is saved or cleared, so
     * nothing is still writing into a chunk as it is captured.
     */
    protected abstract void stopChunkSupply();

    /**
     * Asks for a chunk that has come into range. Called from the streaming thread and
     * expected to return immediately: the chunk appears when it appears, and nothing
     * downstream waits on it.
     */
    protected abstract void requestChunk(int chunkX, int chunkY, int chunkZ);

    /**
     * Called after an entity has ticked and before the physics step, for whatever the world
     * does about where that entity now is.
     */
    protected abstract void afterEntityTick(Entity entity);

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Sizes the full-detail streaming volume and starts the chunk supply. Both parameters
     * are decided outside the simulation, by whatever draws the world; a headless world is
     * told a radius and knows nothing about why it was chosen.
     *
     * @param fullDetailChunks     the radius held at full detail on every axis.
     * @param lodAlignedFullDetail shapes that volume as an aligned cube rather than the
     *                             default ellipsoid, so its faces abut a coarser
     *                             representation with neither gap nor overlap.
     */
    public void start(int fullDetailChunks, boolean lodAlignedFullDetail) {
        chunkManager.setHorizontalRenderDistance(fullDetailChunks);
        chunkManager.setVerticalRenderDistance(fullDetailChunks);
        chunkManager.setLodAlignedFullDetail(lodAlignedFullDetail);
        startChunkSupply();
        ItemRegistry.bootstrapBlockItems();
        LOG.info("World '{}' started (full detail {} chunks, aligned {})",
                worldName, fullDetailChunks, lodAlignedFullDetail);
    }

    /** Advances all entities one tick and, following the player, streams chunks. */
    public void tick() {
        for (Entity entity : entityList) {
            entity.tick();
            afterEntityTick(entity);
        }

        /* Paused for the debug cull freeze: entities still move, the resident set does not. */
        if (!streamingPaused) {
            updateChunksAroundPlayers();
        }

        stepPhysics();
    }

    /**
     * Advances physics one fixed step: streams block bodies around entities, drives each
     * entity's character, and reads resolved positions back.
     *
     * <p>Overridable because it is a decision about authority: a world that simulated
     * bodies it does not own would produce positions something else has already decided.
     */
    protected void stepPhysics() {
        physicsManager.tick();
    }

    /**
     * Freezes or resumes the resident chunk set, for the debug cull freeze — so the
     * snapshot is not disturbed by geometry loading in while the camera moves around it.
     */
    public void setStreamingPaused(boolean paused) {
        this.streamingPaused = paused;
    }

    /** Whether the resident chunk set is frozen. */
    public boolean isStreamingPaused() {
        return streamingPaused;
    }

    // ===============================================================
    // Chunk Streaming
    // ===============================================================

    /**
     * Registers the listener told about each streaming pass, on the streaming thread,
     * replacing any previous one. {@code null} clears it.
     */
    public void setStreamingListener(StreamingListener listener) {
        this.streamingListener = listener;
    }

    /**
     * Dispatches a streaming pass once any player has crossed
     * {@link #CHUNK_UPDATE_THRESHOLD} chunks on any axis — all three, so vertical travel
     * streams like horizontal travel.
     */
    private void updateChunksAroundPlayers() {
        List<Vec3d> centres = new ArrayList<>();
        boolean anyoneMoved = false;

        for (Entity entity : entityList) {
            if (!(entity instanceof PlayerEntity)) {
                continue;
            }
            Vec3d pos = entity.getPosition();
            centres.add(pos);

            long[] last = lastStreamedChunk.get(entity);
            long cx = Math.floorDiv((int) Math.floor(pos.getX()), Chunk.SIZE);
            long cy = Math.floorDiv((int) Math.floor(pos.getY()), Chunk.SIZE);
            long cz = Math.floorDiv((int) Math.floor(pos.getZ()), Chunk.SIZE);
            if (last == null
                    || Math.abs(cx - last[0]) >= CHUNK_UPDATE_THRESHOLD
                    || Math.abs(cy - last[1]) >= CHUNK_UPDATE_THRESHOLD
                    || Math.abs(cz - last[2]) >= CHUNK_UPDATE_THRESHOLD) {
                anyoneMoved = true;
            }
        }

        /* Players who left stop holding terrain resident. */
        lastStreamedChunk.keySet().removeIf(player -> !entityList.contains(player));

        if (centres.isEmpty() || !anyoneMoved) {
            return;
        }

        /*
         * The crossing is only committed once a pass is dispatched. With one still running,
         * the recorded positions are left alone so the next tick retries rather than
         * dropping the update.
         */
        if (!streamingInFlight.compareAndSet(false, true)) {
            return;
        }
        for (Entity entity : entityList) {
            if (entity instanceof PlayerEntity) {
                Vec3d pos = entity.getPosition();
                lastStreamedChunk.put(entity, new long[] {
                        Math.floorDiv((int) Math.floor(pos.getX()), Chunk.SIZE),
                        Math.floorDiv((int) Math.floor(pos.getY()), Chunk.SIZE),
                        Math.floorDiv((int) Math.floor(pos.getZ()), Chunk.SIZE)});
            }
        }

        List<Vec3d> pass = List.copyOf(centres);
        streamingExecutor.submit(() -> {
            try {
                for (ChunkPos toLoad : chunkManager.getChunksToLoad(pass)) {
                    requestChunk(toLoad.x(), toLoad.y(), toLoad.z());
                }
                for (ChunkPos toUnload : chunkManager.getChunksToUnload(pass)) {
                    chunkManager.removeChunk(toUnload.x(), toUnload.y(), toUnload.z());
                }
                Vec3d first = pass.get(0);
                notifyStreamingPass(first.getX(), first.getY(), first.getZ());
            } catch (RuntimeException e) {
                LOG.error("Chunk streaming pass failed", e);
            } finally {
                streamingInFlight.set(false);
            }
        });
    }

    /**
     * Pre-loads chunks around a spawn point, nearest first, before the loop starts, so the
     * player does not fall through ungenerated terrain.
     */
    public void preloadChunks(double x, double y, double z) {
        /*
         * Off the boot thread: the render-volume scan is O(distance³) and would freeze
         * startup at a large render distance. Chunks arrive asynchronously anyway.
         */
        streamingExecutor.submit(() -> {
            for (ChunkPos toLoad : chunkManager.getChunksToLoad(x, y, z)) {
                requestChunk(toLoad.x(), toLoad.y(), toLoad.z());
            }
            notifyStreamingPass(x, y, z);
            LOG.info("Requested spawn chunks around [{}, {}, {}]", x, y, z);
        });
    }

    /**
     * Announces a completed pass. A listener failing must not take the streaming thread
     * down with it, so it is logged and the pass still counts as finished.
     */
    private void notifyStreamingPass(double x, double y, double z) {
        StreamingListener listener = this.streamingListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onStreamingPass(x, y, z);
        } catch (RuntimeException e) {
            LOG.error("Streaming listener failed", e);
        }
    }

    // ===============================================================
    // Blocks
    // ===============================================================

    public Block getBlock(BlockPos pos) {
        return BlockRegistry.getByNumericId(chunkManager.getBlock(pos.getX(), pos.getY(), pos.getZ()));
    }

    /**
     * Places a block. What happens around the write separates the two worlds: an
     * authoritative world announces the change to the blocks it affects, a mirror announces
     * nothing, and both end up with the same voxel.
     */
    public abstract void setBlock(BlockPos pos, short blockId);

    /** Writes a full block state, preserving its property values. */
    public abstract void setState(BlockPos pos, BlockState state);

    public void setBlock(BlockPos pos, Block block) {
        setBlock(pos, block.getNumericId());
    }

    /**
     * Performs the write itself, without announcing it. Physics is told either way: that is
     * a consequence of the voxel changing rather than a gameplay hook, and a mirror whose
     * collision disagreed with what it draws would be broken exactly as the split is meant
     * to prevent.
     */
    protected void writeBlock(BlockPos pos, short blockId) {
        chunkManager.setBlock(pos.getX(), pos.getY(), pos.getZ(), blockId);
        physicsManager.onBlockChanged(pos);
    }

    /** The state-aware counterpart of {@link #writeBlock}. */
    protected void writeState(BlockPos pos, BlockState state) {
        chunkManager.setState(pos.getX(), pos.getY(), pos.getZ(), state);
        physicsManager.onBlockChanged(pos);
    }

    public BlockState getState(BlockPos pos) {
        return chunkManager.getState(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean isAir(BlockPos pos) {
        return getBlockId(pos) == 0;
    }

    public short getBlockId(BlockPos pos) {
        return chunkManager.getBlock(pos.getX(), pos.getY(), pos.getZ());
    }

    /** The block at an entity's feet. */
    public short getBlockAtEntity(Entity entity) {
        return getBlockId(new BlockPos(entity.getPosition()));
    }

    /** The block at an entity's eye height. */
    public short getBlockAtEntityEye(Entity entity) {
        Vec3d eyePos = entity.getPosition().add(0, entity.getEyeHeight(), 0);
        return getBlockId(new BlockPos(eyePos));
    }

    public boolean isChunkLoaded(double worldX, double worldY, double worldZ) {
        return chunkManager.isChunkLoadedAtWorldPos(worldX, worldY, worldZ);
    }

    // ===============================================================
    // Entities
    // ===============================================================

    public Entity spawnEntity(EntityKey<?> entityKey, Vec3d pos) {
        return spawnEntity(entityKey, pos.getX(), pos.getY(), pos.getZ());
    }

    public <T extends Entity> T spawnEntity(EntityKey<T> key, double x, double y, double z) {
        T entity = key.create(this);
        entity.setPosition(x, y, z);
        addEntity(entity);
        return entity;
    }

    public void addEntity(Entity entity) {
        if (entity == null) {
            LOG.warn("Attempted to add a null entity");
            return;
        }
        UUID id = entity.getUuid();
        entities.put(id, entity);
        updateEntityList();

        physicsManager.registerRigidBody(entity);

        LOG.debug("Added {} with ID {}", entity.getClass().getSimpleName(), id);
    }

    public void removeEntity(UUID id) {
        Entity removed = entities.remove(id);
        if (removed != null) {
            physicsManager.unregisterRigidBody(removed);
            updateEntityList();
            LOG.debug("Removed {} with ID {}", removed.getClass().getSimpleName(), id);
        }
    }

    /**
     * Removes an entity by identity rather than by key; a no-op if it is not in this world.
     * Must unregister the physics body, or a hitbox is left standing where the entity used
     * to be for the life of the world.
     */
    public void removeEntity(Entity entity) {
        if (entity == null || !entities.entrySet().removeIf(entry -> entry.getValue() == entity)) {
            return;
        }
        physicsManager.unregisterRigidBody(entity);
        updateEntityList();
        LOG.debug("Removed {} with ID {}",
                entity.getClass().getSimpleName(), entity.getUuid());
    }

    public List<Entity> getEntities() {
        return entityList;
    }

    public int getEntityCount() {
        return entities.size();
    }

    private void updateEntityList() {
        entityList = new ArrayList<>(entities.values());
    }

    // ===============================================================
    // Access
    // ===============================================================

    public ChunkManager getChunkManager() {
        return chunkManager;
    }

    public long getSeed() {
        return seed;
    }

    public String getWorldName() {
        return worldName;
    }

    /**
     * This world's addon data, written wherever the world is written, if it is written at
     * all. A world with nowhere to store it still hands out a container, so an addon does
     * not need to check before using one.
     */
    @Override
    public DataContainer persistentData() {
        return worldData;
    }

    @Override
    public boolean hasPersistentData() {
        return !worldData.isEmpty();
    }

    /** The physics manager driving this world's simulation. */
    public PhysicsManager getPhysicsManager() {
        return physicsManager;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    public void clearEntities() {
        entities.clear();
        updateEntityList();
        LOG.info("Cleared all entities");
    }

    public void clearChunks() {
        chunkManager.clear();
        LOG.info("Cleared all chunks");
    }

    public void clear() {
        clearEntities();
        clearChunks();
        LOG.info("Cleared world '{}'", worldName);
    }

    /**
     * Stops the streaming and chunk-supply threads, then clears all entities and chunks.
     * Production stops first: both mutate chunks, and a chunk captured while one was still
     * filling it would be handed on half-finished.
     */
    public void shutdown() {
        LOG.info("Shutting down world '{}'", worldName);

        streamingExecutor.shutdownNow();
        stopChunkSupply();
        physicsManager.shutdown();

        clear();

        LOG.info("World '{}' shut down", worldName);
    }
}
