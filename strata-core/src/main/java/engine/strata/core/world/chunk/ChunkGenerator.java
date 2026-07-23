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
 * generation never stalls the render loop. Terrain is produced by a true 3D
 * density field sampled at every voxel node inside a chunk's local {@code 32³}
 * space: where the density is positive the voxel is solid, where it is zero or
 * negative it is air. There is no 2D heightmap and no hard floor limit &mdash;
 * because each chunk is an independent cube addressed on all three axes, the
 * world generates with unbounded verticality, and the density field naturally
 * yields overhangs, caves, and floating formations that a column heightmap could
 * never express.
 *
 * <p>A gentle vertical bias makes low altitudes tend solid and high altitudes
 * tend to air, so the field still resolves into recognisable ground around
 * {@link #BASE_HEIGHT} while remaining fully 3D. Cave passages are then carved
 * back out of the solid field to give tunnels and caverns.
 *
 * <p>Chunks that resolve to pure air &mdash; the majority of the streamed
 * volume above the surface &mdash; are never kept as heap objects. A chunk
 * proven air by {@link #isChunkGuaranteedAir(int)} skips sampling entirely, and
 * any chunk that samples empty is handed to
 * {@link ChunkManager#markChunkEmpty(int, int, int)} so only a lightweight key
 * remains.
 */
public final class ChunkGenerator implements Runnable {

    private static final Logger LOG = CoreLogger.get(ChunkGenerator.class);

    /** Altitude around which the vertical density bias crosses from solid to air. */
    private static final int BASE_HEIGHT = 64;

    /**
     * How sharply density falls off with altitude. Larger values compress the
     * transition band, giving flatter terrain; smaller values spread it, giving
     * taller mountains and deeper overhangs.
     */
    private static final double VERTICAL_BIAS = 0.030;

    /** Density threshold above which a voxel is considered solid. */
    private static final double SOLID_THRESHOLD = 0.0;

    /** How many blocks of dirt sit beneath an exposed grass surface. */
    private static final int DIRT_DEPTH = 4;

    /**
     * Safe upper bound on the magnitude of the layered terrain noise (sum of
     * octave weights times the worst-case per-octave output). Used only to prove
     * a chunk is entirely above the terrain and can be skipped without sampling;
     * it must never under-estimate, or guaranteed-air detection could punch holes
     * in real terrain.
     */
    private static final double TERRAIN_AMPLITUDE_BOUND = 3.5;

    private final ChunkManager chunkManager;
    private final DensityNoise noise;

    private final Queue<ChunkPos> generationQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private Thread thread;
    private int chunksGenerated = 0;

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    public ChunkGenerator(ChunkManager chunkManager, long seed) {
        this.chunkManager = chunkManager;
        this.noise = new DensityNoise(seed);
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
                generateChunk(pos.x(), pos.y(), pos.z());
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

    private void generateChunk(int chunkX, int chunkY, int chunkZ) {
        int originY = chunkY * Chunk.SIZE;

        // Fast path: chunks proven to sit entirely above the terrain never touch
        // the heap. They are recorded as empty keys instead of allocating a full
        // air-filled Chunk, which is where the bulk of the memory saving comes
        // from during vertical streaming.
        if (isChunkGuaranteedAir(originY)) {
            chunkManager.markChunkEmpty(chunkX, chunkY, chunkZ);
            return;
        }

        Chunk chunk = chunkManager.getOrCreateChunk(chunkX, chunkY, chunkZ);
        if (chunk.isGenerated()) {
            return;
        }

        generateTerrain(chunk);

        // A chunk that sampled to pure air is dropped rather than kept as a
        // hollow object; its position is remembered so it is not regenerated.
        if (chunk.isEmpty()) {
            chunkManager.markChunkEmpty(chunkX, chunkY, chunkZ);
            chunksGenerated++;
            return;
        }

        chunk.setGenerated(true);
        chunk.setNeedsRemesh(true);

        chunkManager.updateChunkNeighbors(chunk);
        chunkManager.markNeighborsForRemesh(chunkX, chunkY, chunkZ);
        chunksGenerated++;
    }

    /**
     * Fills a chunk cube from the 3D density field with cave carving applied.
     * Each voxel is evaluated independently: a positive density is solid unless a
     * cave passage carves it back to air. Solid voxels are shaded grass at the
     * terrain surface, dirt just beneath it, and stone deeper down, so exposed
     * ground reads naturally while overhangs, caverns, and tunnels fall out of
     * the field for free.
     */
    private void generateTerrain(Chunk chunk) {
        int originX = chunk.getChunkX() * Chunk.SIZE;
        int originY = chunk.getChunkY() * Chunk.SIZE;
        int originZ = chunk.getChunkZ() * Chunk.SIZE;

        short grass = BlockRegistry.GRASS.getNumericId();
        short dirt = BlockRegistry.DIRT.getNumericId();
        short stone = BlockRegistry.STONE.getNumericId();

        for (int x = 0; x < Chunk.SIZE; x++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int y = 0; y < Chunk.SIZE; y++) {
                    int worldX = originX + x;
                    int worldY = originY + y;
                    int worldZ = originZ + z;

                    if (!isSolid(worldX, worldY, worldZ)) {
                        continue; // air
                    }
                    if (isCave(worldX, worldY, worldZ)) {
                        continue; // carved out
                    }

                    short blockId;
                    if (!isSolid(worldX, worldY + 1, worldZ)) {
                        blockId = grass;
                    } else if (!isSolid(worldX, worldY + DIRT_DEPTH, worldZ)) {
                        blockId = dirt;
                    } else {
                        blockId = stone;
                    }
                    chunk.setBlock(x, y, z, blockId);
                }
            }
        }
    }

    /** @return {@code true} if the terrain density at this node is above the solid threshold. */
    private boolean isSolid(int worldX, int worldY, int worldZ) {
        return density(worldX, worldY, worldZ) > SOLID_THRESHOLD;
    }

    /**
     * Evaluates the terrain density at a world-space voxel node. Positive is
     * solid, non-positive is air. Three octaves of 3D noise supply the shape,
     * including the vertical variation that produces overhangs and floating
     * masses, while a downward vertical bias resolves the field into recognisable
     * ground around {@link #BASE_HEIGHT}.
     *
     * @param worldX world X.
     * @param worldY world Y.
     * @param worldZ world Z.
     * @return the signed density.
     */
    private double density(int worldX, int worldY, int worldZ) {
        double n = noise.noise(worldX * 0.0090, worldY * 0.0090, worldZ * 0.0090) * 1.00;
        n += noise.noise(worldX * 0.0180, worldY * 0.0180, worldZ * 0.0180) * 0.50;
        n += noise.noise(worldX * 0.0370, worldY * 0.0370, worldZ * 0.0370) * 0.25;
        return n - (worldY - BASE_HEIGHT) * VERTICAL_BIAS;
    }

    /**
     * Carves cave space out of otherwise-solid terrain. Two decorrelated noise
     * fields near their shared zero-surface intersect along winding tubes, giving
     * spaghetti tunnels; a separate high-threshold field opens the occasional
     * larger cheese cavern. Caves only ever remove material, so they never
     * violate the guaranteed-air bound.
     *
     * @param worldX world X.
     * @param worldY world Y.
     * @param worldZ world Z.
     * @return {@code true} if this node should be air despite solid density.
     */
    private boolean isCave(int worldX, int worldY, int worldZ) {
        double t1 = noise.noise(worldX * 0.020, worldY * 0.020, worldZ * 0.020);
        double t2 = noise.noise(worldX * 0.020 + 137.0,
                                worldY * 0.020 + 61.0,
                                worldZ * 0.020 - 91.0);
        if (t1 * t1 + t2 * t2 < 0.020) {
            return true; // winding tunnel
        }

        double cheese = noise.noise(worldX * 0.052 + 500.0,
                                    worldY * 0.090 + 500.0,
                                    worldZ * 0.052 + 500.0);
        return cheese > 0.72; // isolated cavern
    }

    /**
     * Proves, without sampling any voxel, that a chunk lies entirely above the
     * terrain and is therefore pure air. The maximum density anywhere in the
     * chunk occurs at its lowest layer with the noise at its bound; if even that
     * cannot reach the solid threshold, the whole cube is air.
     *
     * @param originY the world-space Y of the chunk's lowest layer.
     * @return {@code true} if the chunk is guaranteed to contain no solid voxel.
     */
    private boolean isChunkGuaranteedAir(int originY) {
        double maxDensity = TERRAIN_AMPLITUDE_BOUND - (originY - BASE_HEIGHT) * VERTICAL_BIAS;
        return maxDensity <= SOLID_THRESHOLD;
    }

    // ===============================================================
    // Queue API
    // ===============================================================

    /**
     * Requests generation of a chunk if it is not already generated or queued.
     *
     * @param chunkX chunk X.
     * @param chunkY chunk Y.
     * @param chunkZ chunk Z.
     */
    public void requestGeneration(int chunkX, int chunkY, int chunkZ) {
        Chunk existing = chunkManager.getChunk(chunkX, chunkY, chunkZ);
        if (existing != null && existing.isGenerated()) {
            return;
        }
        ChunkPos pos = new ChunkPos(chunkX, chunkY, chunkZ);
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
    // Density Noise
    // ===============================================================

    /**
     * A small seeded 3D value/gradient noise, self-contained so world generation
     * has no external dependency. Deterministic for a given seed.
     */
    private static final class DensityNoise {

        private final int[] perm = new int[512];

        DensityNoise(long seed) {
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

        /**
         * Samples the noise field at a 3D point, trilinearly interpolating the
         * eight surrounding lattice gradients.
         *
         * @param x sample X.
         * @param y sample Y.
         * @param z sample Z.
         * @return noise in roughly {@code [-1, 1]}.
         */
        double noise(double x, double y, double z) {
            int xi = (int) Math.floor(x) & 255;
            int yi = (int) Math.floor(y) & 255;
            int zi = (int) Math.floor(z) & 255;
            double xf = x - Math.floor(x);
            double yf = y - Math.floor(y);
            double zf = z - Math.floor(z);

            double u = fade(xf);
            double v = fade(yf);
            double w = fade(zf);

            int aaa = perm[perm[perm[xi] + yi] + zi];
            int aba = perm[perm[perm[xi] + yi + 1] + zi];
            int aab = perm[perm[perm[xi] + yi] + zi + 1];
            int abb = perm[perm[perm[xi] + yi + 1] + zi + 1];
            int baa = perm[perm[perm[xi + 1] + yi] + zi];
            int bba = perm[perm[perm[xi + 1] + yi + 1] + zi];
            int bab = perm[perm[perm[xi + 1] + yi] + zi + 1];
            int bbb = perm[perm[perm[xi + 1] + yi + 1] + zi + 1];

            double x1 = lerp(u, grad(aaa, xf, yf, zf), grad(baa, xf - 1, yf, zf));
            double x2 = lerp(u, grad(aba, xf, yf - 1, zf), grad(bba, xf - 1, yf - 1, zf));
            double y1 = lerp(v, x1, x2);

            double x3 = lerp(u, grad(aab, xf, yf, zf - 1), grad(bab, xf - 1, yf, zf - 1));
            double x4 = lerp(u, grad(abb, xf, yf - 1, zf - 1), grad(bbb, xf - 1, yf - 1, zf - 1));
            double y2 = lerp(v, x3, x4);

            return lerp(w, y1, y2);
        }

        private static double fade(double t) {
            return t * t * t * (t * (t * 6 - 15) + 10);
        }

        private static double lerp(double t, double a, double b) {
            return a + t * (b - a);
        }

        private static double grad(int hash, double x, double y, double z) {
            int h = hash & 15;
            double u = h < 8 ? x : y;
            double v = h < 4 ? y : (h == 12 || h == 14 ? x : z);
            return ((h & 1) == 0 ? u : -u) + ((h & 2) == 0 ? v : -v);
        }
    }
}
