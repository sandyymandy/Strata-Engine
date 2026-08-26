package engine.strata.common.world.chunk;

import engine.strata.common.util.CoreLogger;
import engine.strata.common.registries.BlockRegistry;
import org.apache.logging.log4j.Logger;

import engine.strata.common.util.WorkerCounts;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Generates chunk terrain on a pool of background threads, so world generation never
 * stalls the render loop.
 *
 * <p>Terrain comes from a 3D density field sampled at every voxel node: positive is solid,
 * zero or below is air. There is no heightmap and no floor limit, so verticality is
 * unbounded and overhangs, caves and floating formations fall out of the field rather than
 * being special-cased. A vertical bias resolves it into recognisable ground around
 * {@link #BASE_HEIGHT}, and cave passages are then carved back out.
 *
 * <p>Chunks that resolve to pure air — most of the streamed volume — are never kept as
 * heap objects. One proven air by {@link #isChunkGuaranteedAir(int)} skips sampling
 * entirely, and one that samples empty is handed to
 * {@link ChunkManager#markChunkEmpty(int, int, int)} so only a key remains.
 */
public final class ChunkGenerator implements Runnable {

    private static final Logger LOG = CoreLogger.get(ChunkGenerator.class);

    /** Altitude around which the vertical density bias crosses from solid to air. */
    private static final int BASE_HEIGHT = 64;

    /**
     * How sharply density falls off with altitude. Larger compresses the transition band
     * into flatter terrain; smaller spreads it into taller mountains and deeper overhangs.
     */
    private static final double VERTICAL_BIAS = 0.030;

    /** Density threshold above which a voxel is considered solid. */
    private static final double SOLID_THRESHOLD = 0.0;

    /** How many blocks of dirt sit beneath an exposed grass surface. */
    private static final int DIRT_DEPTH = 4;

    /**
     * Upper bound on the magnitude of the layered terrain noise — the sum of octave weights
     * times the worst-case per-octave output. <b>It must never under-estimate:</b> the
     * guaranteed-air proof rests on it, and a bound that is too low punches holes in real
     * terrain.
     */
    private static final double TERRAIN_AMPLITUDE_BOUND = 3.5;

    private final ChunkManager chunkManager;
    private final DensityNoise noise;

    private final Queue<ChunkPos> generationQueue = new ConcurrentLinkedQueue<>();

    /**
     * Positions queued or being generated right now, doing two jobs. It deduplicates the
     * repeated requests the streaming pass makes for one position, atomically — testing a
     * queue and then offering to it is not. And it claims a position for a single worker:
     * the entry is held until generation finishes, so two workers cannot generate the same
     * chunk into the same object at once.
     */
    private final Set<ChunkPos> claimed = ConcurrentHashMap.newKeySet();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final List<Thread> workers = new ArrayList<>();

    private final AtomicInteger chunksGenerated = new AtomicInteger();

    /**
     * When the first request arrived, and whether the fill it began has been reported.
     * Wall-clock from the first chunk asked for to the queue running dry is what a player
     * experiences as the world appearing. Reported once per run: later drains are a player
     * walking, not a world loading.
     */
    private volatile long firstRequestNanos;
    private final AtomicBoolean fillReported = new AtomicBoolean(false);

    /** Chunks restored from storage rather than generated, for the debug HUD. */
    private final AtomicInteger chunksLoaded = new AtomicInteger();

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    public ChunkGenerator(ChunkManager chunkManager, long seed) {
        this.chunkManager = chunkManager;
        this.noise = new DensityNoise(seed);
        LOG.info("Chunk generator ready (seed {})", seed);
    }

    /** Starts the generation pool. Call once after construction. */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        int count = WorkerCounts.generationWorkers();
        for (int i = 0; i < count; i++) {
            Thread worker = new Thread(this, "StrataChunkGen-" + i);
            worker.setDaemon(true);
            workers.add(worker);
            worker.start();
        }
        LOG.info("Generation pool started ({} threads)", count);
    }

    @Override
    public void run() {
        while (running.get()) {
            try {
                ChunkPos pos = generationQueue.poll();
                if (pos == null) {
                    reportFirstFill();
                    Thread.sleep(20);
                    continue;
                }
                try {
                    generateChunk(pos.x(), pos.y(), pos.z());
                } finally {
                    /*
                     * Only once the chunk is finished, so a request arriving mid-generation
                     * is dropped rather than handed to a second worker — and in a finally,
                     * so a failed generation does not make the position unrequestable.
                     */
                    claimed.remove(pos);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                LOG.error("Failed generating a chunk", e);
            }
        }
    }

    /**
     * Logs how long the initial fill took, the first time the queue runs dry with work
     * behind it. Claimed positions count too, so a worker finding the queue momentarily
     * empty while others are still generating does not report early.
     */
    private void reportFirstFill() {
        if (firstRequestNanos == 0L || !claimed.isEmpty() || fillReported.get()) {
            return;
        }
        if (fillReported.compareAndSet(false, true)) {
            LOG.info("Initial terrain filled in {} ms: {} chunks generated, {} loaded, "
                            + "{} worker(s)",
                    (System.nanoTime() - firstRequestNanos) / 1_000_000L,
                    chunksGenerated.get(), chunksLoaded.get(),
                    WorkerCounts.generationWorkers());
        }
    }

    // ===============================================================
    // Generation
    // ===============================================================

    private void generateChunk(int chunkX, int chunkY, int chunkZ) {
        int originY = chunkY * Chunk.SIZE;

        /*
         * Above every fast path below. The guaranteed-air shortcut proves a chunk is air
         * *as generated*, which says nothing about what a player built there afterwards, so
         * running it first would silently discard anything standing in the sky.
         */
        if (loadStored(chunkX, chunkY, chunkZ)) {
            return;
        }

        /*
         * Chunks proven to sit above the terrain never touch the heap: recorded as an empty
         * key rather than an air-filled Chunk, which is most of what vertical streaming
         * saves.
         */
        if (isChunkGuaranteedAir(originY)) {
            chunkManager.markChunkEmpty(chunkX, chunkY, chunkZ);
            return;
        }

        Chunk chunk = chunkManager.getOrCreateChunk(chunkX, chunkY, chunkZ);
        if (chunk.isGenerated()) {
            return;
        }

        generateTerrain(chunk);

        /*
         * The streaming pass can unload this chunk on its own thread while the terrain
         * above was still being written. The write is harmless — release leaves the voxel
         * storage intact — but publishing the result would re-register a dead chunk for
         * meshing and mark live neighbours dirty for nothing.
         */
        if (chunk.isReleased()) {
            LOG.debug("Dropped chunk [{}, {}, {}] was unloaded during generation",
                    chunkX, chunkY, chunkZ);
            return;
        }

        /* Dropped rather than kept hollow; the position is remembered so it is not redone. */
        if (chunk.isEmpty()) {
            chunkManager.markChunkEmpty(chunkX, chunkY, chunkZ);
            chunksGenerated.incrementAndGet();
            return;
        }

        chunk.setGenerated(true);

        chunkManager.updateChunkNeighbors(chunk);
        chunkManager.enqueueRemesh(chunkX, chunkY, chunkZ);
        chunkManager.markNeighborsForRemesh(chunkX, chunkY, chunkZ);
        chunksGenerated.incrementAndGet();
    }

    /**
     * Restores a chunk from storage instead of generating it, reporting whether generation
     * must now be skipped. Runs on the generation thread, so the disk read costs terrain
     * throughput rather than frame time, and a restored chunk is published exactly as a
     * generated one is.
     *
     * <p>A restored chunk that is pure air is <em>not</em> demoted to an empty key. The key
     * means "generated, nothing here" and the streaming loop treats it as finished, which
     * is true of terrain air but not of a chunk a player deliberately emptied — that
     * emptiness is an edit and must keep being loaded rather than regenerated.
     */
    private boolean loadStored(int chunkX, int chunkY, int chunkZ) {
        ChunkStorage storage = chunkManager.getStorage();
        if (storage == null) {
            return false;
        }

        /*
         * Before the chunk object, not after: most of a streamed volume is sky that was
         * never saved, and allocating one per position to find nothing on disk spends heap
         * on exactly the case the guaranteed-air path exists to avoid.
         */
        ChunkSnapshot stored = storage.load(chunkX, chunkY, chunkZ);
        if (stored == null) {
            return false;
        }

        Chunk chunk = chunkManager.getOrCreateChunk(chunkX, chunkY, chunkZ);
        if (chunk.isGenerated()) {
            return true;
        }
        chunk.restore(stored);

        if (chunk.isReleased()) {
            LOG.debug("Dropped chunk [{}, {}, {}] was unloaded while loading",
                    chunkX, chunkY, chunkZ);
            return true;
        }

        chunk.setGenerated(true);

        chunkManager.updateChunkNeighbors(chunk);
        chunkManager.enqueueRemesh(chunkX, chunkY, chunkZ);
        chunkManager.markNeighborsForRemesh(chunkX, chunkY, chunkZ);
        chunksLoaded.incrementAndGet();
        return true;
    }

    /**
     * Fills a chunk cube from the density field, with cave carving applied. Each column is
     * sampled once into a solidity profile, so a voxel's density is evaluated once rather
     * than re-sampled by the grass and dirt lookups above it.
     *
     * <p>Samples at unit spacing; {@link #generateLodSection} reuses the same column and
     * shading logic at {@code 2^level} spacing, so the two resolutions cannot drift apart.
     */
    private void generateTerrain(Chunk chunk) {
        int originX = chunk.getChunkX() * Chunk.SIZE;
        int originY = chunk.getChunkY() * Chunk.SIZE;
        int originZ = chunk.getChunkZ() * Chunk.SIZE;

        boolean[] column = new boolean[Chunk.SIZE + DIRT_DEPTH];
        for (int x = 0; x < Chunk.SIZE; x++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                int worldX = originX + x;
                int worldZ = originZ + z;
                sampleColumn(column, worldX, originY, worldZ, 1);
                for (int y = 0; y < Chunk.SIZE; y++) {
                    if (!column[y]) {
                        continue; // air
                    }
                    if (isCave(worldX, originY + y, worldZ)) {
                        continue; // carved out
                    }
                    chunk.setBlock(x, y, z, surfaceBlock(column, y));
                }
            }
        }
    }

    /**
     * Generates a coarse LOD section from the same field and shading rules as
     * {@link #generateTerrain}, sampled at a coarser stride — so distant terrain is a
     * low-resolution view of the real world rather than a separately authored
     * approximation, and a change to {@link #surfaceBlock} follows at every level.
     *
     * <p>A level-{@code L} section covers {@code 32·2^L} blocks per axis, each of its
     * {@code 32³} voxels standing for a {@code 2^L} cube sampled at that cube's lowest
     * corner, on the lattice a full-detail chunk would use — so LOD voxels line up with
     * real block positions and seams stay tight. Caves are left uncarved at range.
     *
     * <p>Runs on the LOD worker thread and touches no shared chunk state.
     *
     * @return a {@code 32³} block array indexed {@code (y*32 + z)*32 + x}, or {@code null}
     *         if the whole section is air.
     */
    public short[] generateLodSection(int level, int sectionX, int sectionY, int sectionZ) {
        int step = 1 << level;
        int spanBlocks = Chunk.SIZE * step;
        int originX = sectionX * spanBlocks;
        int originY = sectionY * spanBlocks;
        int originZ = sectionZ * spanBlocks;

        /* Sky sections skip the per-voxel loop, so distant empty rings cost almost nothing. */
        if (isChunkGuaranteedAir(originY)) {
            return null;
        }

        short[] blocks = new short[Chunk.VOLUME];
        boolean any = false;
        boolean[] column = new boolean[Chunk.SIZE + DIRT_DEPTH];
        for (int x = 0; x < Chunk.SIZE; x++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                sampleColumn(column, originX + x * step, originY, originZ + z * step, step);
                for (int y = 0; y < Chunk.SIZE; y++) {
                    if (!column[y]) {
                        continue; // air
                    }
                    blocks[(y * Chunk.SIZE + z) * Chunk.SIZE + x] = surfaceBlock(column, y);
                    any = true;
                }
            }
        }
        return any ? blocks : null;
    }

    /**
     * Samples a vertical column of solidity into {@code out}, one entry per layer from
     * {@code originY} upward at {@code step}-block spacing; the array's length decides how
     * many layers are read.
     *
     * <p>The extra {@link #DIRT_DEPTH} entries above the section let the surface banding
     * read the grass and dirt boundaries without re-evaluating the field. Evaluating each
     * layer exactly once is most of the terrain cost saved.
     */
    private void sampleColumn(boolean[] out, int worldX, int originY, int worldZ, int step) {
        for (int i = 0; i < out.length; i++) {
            out[i] = isSolid(worldX, originY + i * step, worldZ);
        }
    }

    /**
     * The block for a solid voxel, from its precomputed column: grass where the layer above
     * is open, dirt within {@link #DIRT_DEPTH} layers of the surface, stone below that.
     * The single place terrain shading is decided, shared by full-detail and LOD
     * generation.
     */
    private short surfaceBlock(boolean[] column, int y) {
        if (!column[y + 1]) {
            return BlockRegistry.GRASS.getNumericId();
        }
        if (!column[y + DIRT_DEPTH]) {
            return BlockRegistry.DIRT.getNumericId();
        }
        return BlockRegistry.STONE.getNumericId();
    }

    /** Whether the terrain density at this node is above the solid threshold. */
    private boolean isSolid(int worldX, int worldY, int worldZ) {
        return density(worldX, worldY, worldZ) > SOLID_THRESHOLD;
    }

    /**
     * The signed terrain density at a world-space voxel node: positive is solid. Three
     * octaves of 3D noise supply the shape, including the vertical variation that produces
     * overhangs and floating masses, and a downward bias resolves the field into ground
     * around {@link #BASE_HEIGHT}.
     */
    private double density(int worldX, int worldY, int worldZ) {
        double n = noise.noise(worldX * 0.0090, worldY * 0.0090, worldZ * 0.0090);
        n += noise.noise(worldX * 0.0180, worldY * 0.0180, worldZ * 0.0180) * 0.50;
        n += noise.noise(worldX * 0.0370, worldY * 0.0370, worldZ * 0.0370) * 0.25;
        return n - (worldY - BASE_HEIGHT) * VERTICAL_BIAS;
    }

    /**
     * Whether this node should be air despite solid density. Two decorrelated noise fields
     * near their shared zero-surface intersect along winding tubes; a separate
     * high-threshold field opens the occasional larger cavern. Caves only remove material,
     * so they cannot violate the guaranteed-air bound.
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
     * Proves, without sampling a voxel, that a chunk starting at {@code originY} holds
     * nothing solid. The maximum density anywhere in it occurs at its lowest layer with the
     * noise at its bound; if even that cannot reach the threshold, the whole cube is air.
     */
    private boolean isChunkGuaranteedAir(int originY) {
        double maxDensity = TERRAIN_AMPLITUDE_BOUND - (originY - BASE_HEIGHT) * VERTICAL_BIAS;
        return maxDensity <= SOLID_THRESHOLD;
    }

    // ===============================================================
    // Queue API
    // ===============================================================

    /** Requests generation of a chunk, unless it is already generated or queued. */
    public void requestGeneration(int chunkX, int chunkY, int chunkZ) {
        Chunk existing = chunkManager.getChunk(chunkX, chunkY, chunkZ);
        if (existing != null && existing.isGenerated()) {
            return;
        }
        ChunkPos pos = new ChunkPos(chunkX, chunkY, chunkZ);
        if (claimed.add(pos)) {
            if (firstRequestNanos == 0L) {
                firstRequestNanos = System.nanoTime();
            }
            generationQueue.offer(pos);
        }
    }

    public int queueSize() {
        return generationQueue.size();
    }

    public int chunksGenerated() {
        return chunksGenerated.get();
    }

    /** How many chunks were restored from storage instead of generated. */
    public int chunksLoaded() {
        return chunksLoaded.get();
    }

    /**
     * Stops every worker and drains the queue, waiting up to three seconds each for a clean
     * exit.
     */
    public void stop() {
        running.set(false);
        generationQueue.clear();
        claimed.clear();
        for (Thread worker : workers) {
            worker.interrupt();
        }
        for (Thread worker : workers) {
            try {
                worker.join(3000);
                if (worker.isAlive()) {
                    LOG.warn("{} did not stop within 3s", worker.getName());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        workers.clear();
        LOG.info("Generation pool stopped ({} chunks generated, {} loaded)",
                chunksGenerated.get(), chunksLoaded.get());
    }

    // ===============================================================
    // Density Noise
    // ===============================================================

    /**
     * A small seeded 3D gradient noise, self-contained so world generation has no external
     * dependency. Deterministic for a given seed.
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
         * Samples the field at a point, trilinearly interpolating the eight surrounding
         * lattice gradients. Roughly {@code [-1, 1]}.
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
