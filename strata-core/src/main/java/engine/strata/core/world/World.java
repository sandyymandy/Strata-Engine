package engine.strata.core.world;

import engine.strata.core.entity.Entity;
import engine.strata.core.entity.EntityKey;
import engine.strata.core.entity.entities.PlayerEntity;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.chunk.ChunkGenerator;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.ChunkPos;
import engine.strata.core.world.chunk.SubChunk;
import engine.strata.core.world.mesh.ChunkMeshBuilder;
import engine.strata.core.world.render.MaterialRegistry;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3d;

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

    private static final int CHUNK_UPDATE_THRESHOLD = 1;

    private final ConcurrentHashMap<UUID, Entity> entities = new ConcurrentHashMap<>();
    private volatile List<Entity> entityList = new ArrayList<>();

    private final ChunkManager chunkManager;
    private final ChunkGenerator chunkGenerator;
    private final ChunkMeshBuilder chunkMeshBuilder;
    private final MaterialRegistry materials;

    private final long seed;
    private final String worldName;

    private int lastPlayerChunkX = Integer.MAX_VALUE;
    private int lastPlayerChunkZ = Integer.MAX_VALUE;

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

        this.chunkManager = new ChunkManager();
        this.chunkGenerator = new ChunkGenerator(chunkManager, seed);
        this.chunkMeshBuilder = new ChunkMeshBuilder(chunkManager, materials);

        LOG.info("[World] - Create - World '{}' created with seed {}", worldName, seed);
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Sets the render distance and starts the generation and meshing threads.
     *
     * @param renderDistance the chunk render distance.
     */
    public void start(int renderDistance) {
        chunkManager.setRenderDistance(renderDistance);
        chunkGenerator.start();
        chunkMeshBuilder.start();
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
    }

    // ===============================================================
    // Chunk Streaming
    // ===============================================================

    private void updateChunksAroundPlayer(Entity player) {
        Vector3d pos = player.position();
        int playerChunkX = Math.floorDiv((int) Math.floor(pos.x), SubChunk.SIZE);
        int playerChunkZ = Math.floorDiv((int) Math.floor(pos.z), SubChunk.SIZE);

        int dx = Math.abs(playerChunkX - lastPlayerChunkX);
        int dz = Math.abs(playerChunkZ - lastPlayerChunkZ);
        if (dx < CHUNK_UPDATE_THRESHOLD && dz < CHUNK_UPDATE_THRESHOLD) {
            return;
        }
        lastPlayerChunkX = playerChunkX;
        lastPlayerChunkZ = playerChunkZ;

        for (ChunkPos toLoad : chunkManager.chunksToLoad(pos.x, pos.z)) {
            chunkGenerator.requestGeneration(toLoad.x(), toLoad.z());
        }
        for (ChunkPos toUnload : chunkManager.chunksToUnload(pos.x, pos.z)) {
            chunkManager.removeChunk(toUnload.x(), toUnload.z());
        }
    }

    /**
     * Pre-loads chunks around a spawn point, player chunk first, before the loop
     * starts so the player does not fall through ungenerated terrain.
     *
     * @param x spawn world X.
     * @param z spawn world Z.
     */
    public void preloadChunks(double x, double z) {
        for (ChunkPos toLoad : chunkManager.chunksToLoad(x, z)) {
            chunkGenerator.requestGeneration(toLoad.x(), toLoad.z());
        }
        LOG.info("[World] - Preload - Requested spawn chunks around [{}, {}]", x, z);
    }

    private void requestDirtyMeshes() {
        for (var chunk : chunkManager.allChunks()) {
            if (chunk.isGenerated() && chunk.needsRemesh()) {
                chunkMeshBuilder.requestMesh(new ChunkPos(chunk.chunkX(), chunk.chunkZ()));
            }
        }
    }

    // ===============================================================
    // Blocks
    // ===============================================================

    public short getBlock(int worldX, int worldY, int worldZ) {
        return chunkManager.getBlock(worldX, worldY, worldZ);
    }

    public void setBlock(int worldX, int worldY, int worldZ, short blockId) {
        chunkManager.setBlock(worldX, worldY, worldZ, blockId);
    }

    public boolean isAir(int worldX, int worldY, int worldZ) {
        return getBlock(worldX, worldY, worldZ) == 0;
    }

    // ===============================================================
    // Entities
    // ===============================================================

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
        entities.put(entity.uuid(), entity);
        updateEntityList();
    }

    public void removeEntity(UUID id) {
        if (entities.remove(id) != null) {
            updateEntityList();
        }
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

    /**
     * Stops the chunk threads and clears all entities and chunks.
     */
    public void shutdown() {
        LOG.info("[World] - Shutdown - Shutting down world '{}'", worldName);
        chunkGenerator.stop();
        chunkMeshBuilder.stop();
        entities.clear();
        updateEntityList();
        chunkManager.clear();
        LOG.info("[World] - Shutdown - World '{}' shut down", worldName);
    }
}
