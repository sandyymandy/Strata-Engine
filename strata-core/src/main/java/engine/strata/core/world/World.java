package engine.strata.core.world;

import engine.helios.physics.PhysicsManager;
import engine.strata.core.entity.Entity;
import engine.strata.core.entity.util.EntityKey;
import engine.strata.core.entity.entities.PlayerEntity;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.registries.Registries;
import engine.strata.core.util.BlockPos;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.Vec3d;
import engine.strata.core.util.math.Random;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.chunk.ChunkGenerator;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.Chunk;
import engine.strata.core.world.chunk.ChunkPos;
import engine.strata.core.world.mesh.ChunkMeshBuilder;
import engine.strata.core.world.render.MaterialRegistry;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// ===============================================================
// World
// ===============================================================

/**
 * The simulation container: all entities and the entire chunk system for one
 * world, following the structure of the original engine's {@code World}.
 *
 * <p>As in the original, a single {@code World} class holds everything for now
 * &mdash; entity storage and lifecycle, the chunk manager, generator, and mesher
 * &mdash; with the later client/server world split left as a future refinement.
 * Each fixed tick it advances every entity and, driven by the player's chunk
 * position, streams chunks in and out around it. Block reads and writes are
 * delegated to the chunk manager in world coordinates.
 *
 * <p>Generation and meshing run on their own daemon threads owned by the
 * generator and mesher; the world only requests work and lets those threads fill
 * results in the background so the tick never blocks on terrain.
 */
public final class World {

    private static final Logger LOG = CoreLogger.get(World.class);

    private final ConcurrentHashMap<UUID, Entity> entities = new ConcurrentHashMap<>();
    private volatile List<Entity> entityList = new ArrayList<>();

    // Chunk system
    private final ChunkManager chunkManager;
    private final ChunkGenerator chunkGenerator;
    private final ChunkMeshBuilder chunkMeshBuilder;
    private final MaterialRegistry materials;
    private final PhysicsManager physicsManager;

    private final long seed;
    private final String worldName;
    private final Random random = new Random(System.currentTimeMillis());

    // Player position tracking for chunk loading
    private int lastPlayerChunkX = Integer.MAX_VALUE;
    private int lastPlayerChunkY = Integer.MAX_VALUE;
    private int lastPlayerChunkZ = Integer.MAX_VALUE;
    private static final int CHUNK_UPDATE_THRESHOLD = 1; // Update chunks every N chunks moved

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a world and its chunk system. The material registry must already be
     * baked so the mesher can resolve per-face material indices.
     *
     * @param worldName a human-readable name.
     * @param seed      the generation seed.
     * @param materials the baked material registry shared with the renderer.
     */
    public World(String worldName, long seed, MaterialRegistry materials) {
        this.worldName = worldName;
        this.seed = seed;
        this.materials = materials;

        // Initialize chunk system
        this.chunkManager = new ChunkManager();
        this.chunkGenerator = new ChunkGenerator(chunkManager, seed);
        this.chunkMeshBuilder = new ChunkMeshBuilder(chunkManager, materials);

        this.physicsManager = new PhysicsManager(this);

        LOG.info("Creating world '{}' with seed {}", worldName, seed);
    }

    /**
     * Sets the render distance and starts the generation and meshing threads.
     *
     * @param renderDistance the chunk render distance.
     */
    public void start(int renderDistance) {
        chunkManager.setHorizontalRenderDistance(renderDistance);
        chunkManager.setVerticalRenderDistance(Math.max(1, renderDistance / 2));
        chunkGenerator.start();
        chunkMeshBuilder.start();
        engine.strata.core.registries.ItemRegistry.bootstrapBlockItems();
        LOG.info("[World] - Start - Chunk generation and meshing threads started");
    }

    /**
     * Advances all entities one tick and, following the player, streams chunks.
     */
    public void tick() {
        for (Entity entity : entityList) {
            entity.tick();
            if (entity instanceof PlayerEntity) {
                updateChunksAroundPlayer(entity);
            }
        }
        requestDirtyMeshes();

        // Advance physics one fixed step: streams block bodies around entities,
        // drives each entity's character, and reads resolved positions back.
        physicsManager.tick();
    }

    // ===============================================================
    // Chunk Streaming
    // ===============================================================

    /**
     * Updates chunks around the player with a movement threshold, now tracking
     * all three axes so vertical travel streams chunks just like horizontal
     * travel. The streaming pipeline fires when the player crosses at least
     * {@link #CHUNK_UPDATE_THRESHOLD} chunks on any axis.
     */
    private void updateChunksAroundPlayer(Entity player) {
        Vec3d pos = player.getPosition();
        int playerChunkX = Math.floorDiv((int) Math.floor(pos.getX()), Chunk.SIZE);
        int playerChunkY = Math.floorDiv((int) Math.floor(pos.getY()), Chunk.SIZE);
        int playerChunkZ = Math.floorDiv((int) Math.floor(pos.getZ()), Chunk.SIZE);

        // Keep the mesher's priority centre on the player every tick so meshing
        // stays nearest-first even between chunk-boundary crossings.
        chunkMeshBuilder.setCenter(playerChunkX, playerChunkY, playerChunkZ);

        int dx = Math.abs(playerChunkX - lastPlayerChunkX);
        int dy = Math.abs(playerChunkY - lastPlayerChunkY);
        int dz = Math.abs(playerChunkZ - lastPlayerChunkZ);
        if (dx < CHUNK_UPDATE_THRESHOLD && dy < CHUNK_UPDATE_THRESHOLD
                && dz < CHUNK_UPDATE_THRESHOLD) {
            return;
        }
        lastPlayerChunkX = playerChunkX;
        lastPlayerChunkY = playerChunkY;
        lastPlayerChunkZ = playerChunkZ;

        for (ChunkPos toLoad : chunkManager.getChunksToLoad(pos.getX(), pos.getY(), pos.getZ())) {
            chunkGenerator.requestGeneration(toLoad.x(), toLoad.y(), toLoad.z());
        }
        for (ChunkPos toUnload : chunkManager.getChunksToUnload(pos.getX(), pos.getY(), pos.getZ())) {
            chunkManager.removeChunk(toUnload.x(), toUnload.y(), toUnload.z());
        }
    }

    /**
     * Pre-loads chunks around a spawn point, player chunk first, before the loop
     * starts so the player does not fall through ungenerated terrain.
     *
     * @param x spawn world X.
     * @param y spawn world Y.
     * @param z spawn world Z.
     */
    public void preloadChunks(double x, double y, double z) {
        for (ChunkPos toLoad : chunkManager.getChunksToLoad(x, y, z)) {
            chunkGenerator.requestGeneration(toLoad.x(), toLoad.y(), toLoad.z());
        }
        LOG.info("[World] - Preload - Requested spawn chunks around [{}, {}, {}]", x, y, z);
    }

    private void requestDirtyMeshes() {
        for (var chunk : chunkManager.getAllChunks()) {
            if (chunk.isGenerated() && chunk.needsRemesh()) {
                chunkMeshBuilder.requestMesh(
                        new ChunkPos(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ()));
            }
        }
    }

    // ===============================================================
    // Blocks
    // ===============================================================

    /**
     * Gets a block at a BlockPos.
     */
    public Block getBlock(BlockPos pos) {
        return BlockRegistry.getByNumericId(chunkManager.getBlock(pos.getX(), pos.getY(), pos.getZ()));
    }

    /**
     * Sets a block at a BlockPos.
     */
    public void setBlock(BlockPos pos, short blockId) {
        chunkManager.setBlock(pos.getX(), pos.getY(), pos.getZ(), blockId);
        physicsManager.onBlockChanged(pos);
    }

    /**
     * Sets a block at a BlockPos.
     */
    public void setBlock(BlockPos pos, Block block) {
        setBlock(pos, block.getNumericId());
    }

    /**
     * Checks if a block position is air.
     */
    public boolean isAir(BlockPos pos) {
        return getBlockId(pos) == 0;
    }

    /**
     * Gets a block id at a BlockPos.
     */
    public short getBlockId(BlockPos pos) {
        return chunkManager.getBlock(pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * Gets the block at entity's feet position.
     */
    public short getBlockAtEntity(Entity entity) {
        return getBlockId(new BlockPos(entity.getPosition()));
    }

    /**
     * Gets the block at entity's eye position.
     */
    public short getBlockAtEntityEye(Entity entity) {
        Vec3d eyePos = entity.getPosition().add(0, entity.getEyeHeight(), 0);
        return getBlockId(new BlockPos(eyePos));
    }

    /**
     * Checks if the chunk at the given world position is loaded.
     */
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
            LOG.warn("[World] - Warning - Attempted to add a null entity");
            return;
        }
        UUID id = entity.getUuid();
        entities.put(id, entity);
        updateEntityList();

        physicsManager.registerRigidBody(entity);

        LOG.debug("Added entity {} with ID {}", entity.getClass().getSimpleName(), id);
    }

    public void removeEntity(UUID id) {
        Entity removed = entities.remove(id);
        if (removed != null) {

            physicsManager.unregisterRigidBody(removed);

            updateEntityList();
            LOG.debug("Removed entity {} with ID {}", removed.getClass().getSimpleName(), id);
        }
    }

    public void removeEntity(Entity entity) {
        entities.entrySet().removeIf(entry -> entry.getValue() == entity);
        updateEntityList();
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

    public ChunkMeshBuilder getChunkMeshBuilder() {
        return chunkMeshBuilder;
    }

    public MaterialRegistry getMaterials() {
        return materials;
    }

    public long getSeed() {
        return seed;
    }

    public String getWorldName() {
        return worldName;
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
     * Stops the chunk threads and clears all entities and chunks.
     */
    public void shutdown() {
        LOG.info("[World] - Shutdown - Shutting down world '{}'", worldName);

        chunkGenerator.stop();
        chunkMeshBuilder.stop();
        physicsManager.shutdown();

        clear();
        LOG.info("[World] - Shutdown - World '{}' shut down", worldName);
    }

    /** @return the physics manager driving this world's Jolt simulation. */
    public PhysicsManager getPhysicsManager() {
        return physicsManager;
    }

}