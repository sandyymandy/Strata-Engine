package engine.strata.core.world.chunk;

import engine.strata.core.util.CoreLogger;
import engine.strata.core.registries.BlockRegistry;
import org.apache.logging.log4j.Logger;

import java.util.Queue;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

// ===============================================================
// ChunkGenerator
// ===============================================================

/**
 * Generates chunk terrain on a dedicated background thread.
 *
 * <p>Requests are queued from the main thread and drained here so world
 * generation never stalls the render loop. Terrain height comes from layered
 * value-noise; below the surface the column is grass, then a dirt band, then
 * stone, down to a hard {@link #FLOOR_Y floor limit}. The floor is a generation
 * policy, not a storage limit &mdash; the underlying {@link Chunk} supports
 * unbounded negative Y, so the floor can be lowered or removed without touching
 * storage.
 */
public final class ChunkGenerator implements Runnable {

    private static final Logger LOG = CoreLogger.get(ChunkGenerator.class);

    /**
     * The lowest generated block layer. Terrain is filled from here up to the
     * surface; nothing is generated below it, giving a flat world floor while
     * leaving true infinite-depth storage available for later features.
     */
    public static final int FLOOR_Y = 0;

    /** Base sea-level height the noise perturbs around. */
    private static final int BASE_HEIGHT = 64;

    private final ChunkManager chunkManager;
    private final ValueNoise noise;

    private final Queue<ChunkPos> generationQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private Thread thread;
    private int chunksGenerated = 0;

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    public ChunkGenerator(ChunkManager chunkManager, long seed) {
        this.chunkManager = chunkManager;
        this.noise = new ValueNoise(seed);
        LOG.info("[ChunkGen] - Init - Chunk generator ready (seed {})", seed);
    }

    /** Starts the generation thread. Call once after construction. */
    public void start() {
        if (running.compareAndSet(false, true)) {
            thread = new Thread(this, "StrataChunkGen");
            thread.setDaemon(true);
            thread.start();
        }
    }

    @Override
    public void run() {
        LOG.info("[ChunkGen] - Status - Generation thread started");
        while (running.get()) {
            try {
                ChunkPos pos = generationQueue.poll();
                if (pos == null) {
                    Thread.sleep(20);
                    continue;
                }
                generateChunk(pos.x(), pos.z());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                LOG.error("[ChunkGen] - Error - Failed generating a chunk", e);
            }
        }
        LOG.info("[ChunkGen] - Status - Generation thread stopped ({} chunks)", chunksGenerated);
    }

    // ===============================================================
    // Generation
    // ===============================================================

    private void generateChunk(int chunkX, int chunkZ) {
        Chunk chunk = chunkManager.getOrCreateChunk(chunkX, chunkZ);
        if (chunk.isGenerated()) {
            return;
        }

        generateTerrain(chunk);
        chunk.setGenerated(true);
        chunk.setNeedsRemesh(true);

        chunkManager.updateChunkNeighbors(chunk);
        chunkManager.markNeighborsForRemesh(chunkX, chunkZ);
        chunksGenerated++;
    }

    private void generateTerrain(Chunk chunk) {
        int originX = chunk.getChunkX() * SubChunk.SIZE;
        int originZ = chunk.getChunkZ() * SubChunk.SIZE;

        short grass = BlockRegistry.GRASS.getNumericId();
        short dirt = BlockRegistry.DIRT.getNumericId();
        short stone = BlockRegistry.STONE.getNumericId();

        for (int x = 0; x < SubChunk.SIZE; x++) {
            for (int z = 0; z < SubChunk.SIZE; z++) {
                int worldX = originX + x;
                int worldZ = originZ + z;
                int surface = surfaceHeight(worldX, worldZ);

                for (int y = FLOOR_Y; y <= surface; y++) {
                    short blockId;
                    if (y == surface) {
                        blockId = grass;
                    } else if (y >= surface - 3) {
                        blockId = dirt;
                    } else {
                        blockId = stone;
                    }
                    chunk.setBlock(x, y, z, blockId);
                }
            }
        }
    }

    private int surfaceHeight(int worldX, int worldZ) {
        double h = noise.noise(worldX * 0.010, worldZ * 0.010) * 24.0;
        h += noise.noise(worldX * 0.004, worldZ * 0.004) * 40.0;
        return Math.max(FLOOR_Y, BASE_HEIGHT + (int) Math.round(h));
    }

    // ===============================================================
    // Queue API
    // ===============================================================

    /**
     * Requests generation of a chunk if it is not already generated or queued.
     *
     * @param chunkX chunk X.
     * @param chunkZ chunk Z.
     */
    public void requestGeneration(int chunkX, int chunkZ) {
        Chunk existing = chunkManager.getChunk(chunkX, chunkZ);
        if (existing != null && existing.isGenerated()) {
            return;
        }
        ChunkPos pos = new ChunkPos(chunkX, chunkZ);
        if (!generationQueue.contains(pos)) {
            generationQueue.offer(pos);
        }
    }

    public int queueSize() {
        return generationQueue.size();
    }

    public int chunksGenerated() {
        return chunksGenerated;
    }

    /**
     * Stops the generation thread and drains the queue, waiting up to three
     * seconds for a clean exit.
     */
    public void stop() {
        running.set(false);
        generationQueue.clear();
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(3000);
                if (thread.isAlive()) {
                    LOG.warn("[ChunkGen] - Warning - Generation thread did not stop within 3s");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ===============================================================
    // Value Noise
    // ===============================================================

    /**
     * A small seeded gradient-value noise, self-contained so world generation
     * has no external dependency. Deterministic for a given seed.
     */
    private static final class ValueNoise {

        private final int[] perm = new int[512];

        ValueNoise(long seed) {
            int[] p = new int[256];
            for (int i = 0; i < 256; i++) {
                p[i] = i;
            }
            Random random = new Random(seed);
            for (int i = 255; i > 0; i--) {
                int j = random.nextInt(i + 1);
                int tmp = p[i];
                p[i] = p[j];
                p[j] = tmp;
            }
            for (int i = 0; i < 512; i++) {
                perm[i] = p[i & 255];
            }
        }

        double noise(double x, double y) {
            int xi = (int) Math.floor(x) & 255;
            int yi = (int) Math.floor(y) & 255;
            double xf = x - Math.floor(x);
            double yf = y - Math.floor(y);
            double u = fade(xf);
            double v = fade(yf);
            int a = perm[xi] + yi;
            int b = perm[xi + 1] + yi;
            return lerp(v,
                    lerp(u, grad(perm[a], xf, yf), grad(perm[b], xf - 1, yf)),
                    lerp(u, grad(perm[a + 1], xf, yf - 1), grad(perm[b + 1], xf - 1, yf - 1)));
        }

        private static double fade(double t) {
            return t * t * t * (t * (t * 6 - 15) + 10);
        }

        private static double lerp(double t, double a, double b) {
            return a + t * (b - a);
        }

        private static double grad(int hash, double x, double y) {
            int h = hash & 3;
            double u = h < 2 ? x : y;
            double v = h < 2 ? y : x;
            return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
        }
    }
}
