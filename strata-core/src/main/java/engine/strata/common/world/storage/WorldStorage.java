package engine.strata.common.world.storage;

import engine.strata.api.registry.RegistryRemap;
import engine.strata.api.registry.RegistrySnapshot;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.BlockStates;
import engine.strata.common.world.block.PlaceholderStates;
import engine.strata.common.world.chunk.ChunkSnapshot;
import engine.strata.common.world.chunk.ChunkStorage;
import org.apache.logging.log4j.Logger;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One world's save directory, and the write-behind thread that keeps the tick out
 * of the filesystem.
 *
 * <pre>
 * saves/&lt;world&gt;/
 *   world.strdat       seed, spawn, versions
 *   registry.strdat    the RegistrySnapshot every stored id is written against
 *   region/r.0.0.0.strregion
 * </pre>
 *
 * <h2>Why the snapshot sits beside the regions</h2>
 *
 * <p>Chunk payloads hold raw global state ids, which mean nothing on their own:
 * they are positions in an id space that the addon set and load order determine.
 * {@code registry.strdat} records what that space was, so a world opened with a
 * different set of addons is <em>translated</em> rather than misread. It is written
 * before the first chunk is stored, and rewritten with any placeholder runs
 * reserved during the open, so it always describes every id that could appear in a
 * region file next to it.
 *
 * <h2>Write-behind</h2>
 *
 * <p>Nothing on the tick thread or the streaming thread touches a file. Unloading a chunk
 * captures it — an array copy — and drops that on a queue drained by a single daemon thread
 * doing the compression and the I/O. <b>One writer is what makes save ordering correct</b>,
 * not merely simpler than a pool: {@code getOrCreateChunk} can recreate a coordinate the
 * streaming pass has just unloaded, so two captures of one position can exist at once, and
 * FIFO through a single writer guarantees the later one lands last.
 *
 * <h2>Failure policy</h2>
 *
 * <p>Opening a world fails loudly: if the directory cannot be created or the
 * metadata cannot be read, there is no sensible way to continue and pretending
 * otherwise would silently discard the player's world. A failure on an
 * <em>individual</em> chunk does not: a corrupt region entry is logged and the chunk
 * regenerates, which loses one chunk instead of the world.
 */
public final class WorldStorage implements ChunkStorage, Closeable {

    private static final Logger LOG = CoreLogger.get(WorldStorage.class);

    private static final String WORLD_FILE = "world.strdat";
    private static final String REGISTRY_FILE = "registry.strdat";
    private static final String REGION_DIRECTORY = "region";

    /**
     * How many region files stay open at once. A player moving through the world touches a
     * handful, and holding their channels open avoids re-reading a 32 KiB entry table for
     * every chunk; beyond the cap the least recently used is closed, so exploring a long
     * way does not accumulate descriptors without bound.
     */
    private static final int OPEN_REGION_LIMIT = 16;

    /** How long the save thread waits for work before re-checking whether to stop. */
    private static final long POLL_MILLIS = 100L;

    private final Path root;
    private final Path regionDirectory;
    private final RegistryRemap remap;

    private volatile WorldData worldData;

    /** Open region files, least-recently-used first. Guarded by its own monitor. */
    private final Map<RegionPos, RegionFile> openRegions =
            new LinkedHashMap<>(OPEN_REGION_LIMIT * 2, 0.75f, true);

    /**
     * Regions confirmed to have no file yet, so a load miss in unexplored space costs no
     * filesystem probe. Cleared for a region the moment one is created. Guarded by
     * {@link #openRegions}' monitor, alongside the cache it complements.
     */
    private final Set<RegionPos> absentRegions = new HashSet<>();

    private final BlockingQueue<ChunkSnapshot> pending = new LinkedBlockingQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Thread saveThread;

    /**
     * Captures accepted but not yet written. Guarded by {@link #drainLock}, which
     * {@link #flush()} waits on, so a shutdown can be sure nothing is still in flight
     * rather than merely that the queue looks empty.
     */
    private final Object drainLock = new Object();
    private int outstanding = 0;

    private long chunksWritten = 0;
    /** Atomic because chunks are loaded by the whole generation pool, not one thread. */
    private final AtomicLong chunksLoaded = new AtomicLong();

    private WorldStorage(Path root, Path regionDirectory, WorldData worldData, RegistryRemap remap) {
        this.root = root;
        this.regionDirectory = regionDirectory;
        this.worldData = worldData;
        this.remap = remap;

        this.saveThread = new Thread(this::drainLoop, "StrataChunkSave");
        this.saveThread.setDaemon(true);
    }

    // ===============================================================
    // Opening
    // ===============================================================

    /**
     * Opens or creates a world's save directory and starts the save thread. {@code defaults}
     * is used only if the world is new, and ignored entirely otherwise.
     *
     * <p><b>Requires the block-state table to be built first</b>, because the snapshot it
     * writes describes that table: a world opened before the id space exists records an
     * empty one, and every id it then stores is unreadable.
     *
     * @throws RuntimeException if the world cannot be opened. There is no partial success
     *                          here worth continuing from.
     */
    public static WorldStorage open(Path worldDirectory, WorldData defaults) {
        BlockStates.requireBuilt("WorldStorage");

        /*
         * On the caller's thread rather than at the first save: a broken compressor means
         * nothing can be written or read, and discovering that on the background thread
         * looks to a player like a world that quietly stopped persisting.
         */
        PayloadCodec.requireAvailable();

        try {
            Files.createDirectories(worldDirectory);
            Path regionDirectory = worldDirectory.resolve(REGION_DIRECTORY);
            Files.createDirectories(regionDirectory);

            WorldData worldData = readOrCreateWorldData(worldDirectory, defaults);
            RegistryRemap remap = resolveRemap(worldDirectory, worldData);

            WorldStorage storage = new WorldStorage(worldDirectory, regionDirectory, worldData, remap);
            storage.running.set(true);
            storage.saveThread.start();

            LOG.info("World '{}' at {} (seed {})",
                    worldData.worldName(), worldDirectory, worldData.seed());
            return storage;
        } catch (IOException e) {
            throw new RuntimeException(
                    "Could not open the world at " + worldDirectory
                    + ". Check that the path is writable; continuing would discard every edit "
                    + "made this session.", e);
        }
    }

    private static WorldData readOrCreateWorldData(Path worldDirectory, WorldData defaults)
            throws IOException {
        Path worldFile = worldDirectory.resolve(WORLD_FILE);

        if (!Files.exists(worldFile)) {
            WorldData created = defaults;
            writeAtomically(worldFile, created.encode());
            LOG.info("Created world '{}' with seed {}",
                    created.worldName(), created.seed());
            return created;
        }

        WorldData stored = WorldData.decode(Files.readAllBytes(worldFile));
        if (stored.seed() != defaults.seed()) {
            /*
             * The stored seed wins and the caller must adopt it. Only edited chunks are
             * saved and everything else regenerates, so another seed leaves every saved
             * chunk embedded in terrain that no longer matches its surroundings.
             */
            LOG.info("Using the stored seed {} rather than the requested "
                    + "{}; regenerated terrain must match what was saved", stored.seed(),
                    defaults.seed());
        }
        return stored;
    }

    /**
     * Reads the snapshot this world was written against, works out how its ids map onto the
     * live ones, and writes the snapshot describing the ids this session will store.
     *
     * <p>The rewrite happens here, before a single chunk can be saved, and includes any
     * placeholder runs the remap reserved. <b>That ordering is what makes the placeholder
     * scheme sound:</b> an id can only reach a region file after the file beside it already
     * explains what that id means.
     */
    private static RegistryRemap resolveRemap(Path worldDirectory, WorldData worldData)
            throws IOException {
        Path snapshotPath = worldDirectory.resolve(REGISTRY_FILE);
        RegistrySnapshot live = BlockStates.snapshot();

        RegistrySnapshot saved = live;
        if (Files.exists(snapshotPath)) {
            saved = RegistrySnapshot.decode(Files.readAllBytes(snapshotPath));
        }

        RegistryRemap remap = saved.remapTo(live, PlaceholderStates::idFor);

        if (remap.isIdentity()) {
            LOG.info("World '{}' matches the current block-state id "
                    + "space ({} states); no remap needed", worldData.worldName(), live.idBound());
        } else {
            LOG.warn("World '{}' was saved against a different id "
                            + "space; remapping {} ids ({} identifiers missing, {} changed state "
                            + "count)",
                    worldData.worldName(), remap.savedIdBound(), remap.unknownRuns(),
                    remap.collapsedRuns());
        }

        writeAtomically(snapshotPath, PlaceholderStates.extend(live).encode());
        return remap;
    }

    // ===============================================================
    // Loading
    // ===============================================================

    /**
     * A failure here is contained: the entry is logged and reported as absent, so
     * the generator produces fresh terrain for that one chunk. Propagating it would
     * take down a world because one region entry was damaged.
     */
    @Override
    public ChunkSnapshot load(int chunkX, int chunkY, int chunkZ) {
        RegionPos regionPos = RegionPos.containing(chunkX, chunkY, chunkZ);
        int index = RegionPos.chunkIndex(chunkX, chunkY, chunkZ);

        try {
            RegionFile region = openRegion(regionPos, false);
            if (region == null || !region.contains(index)) {
                return null;
            }

            ChunkSnapshot snapshot;
            if (region.isUniform(index)) {
                snapshot = ChunkSnapshot.ofUniform(chunkX, chunkY, chunkZ,
                        remap.map(region.uniformStateId(index)));
            } else {
                byte[] payload = region.readPayload(index);
                snapshot = ChunkCodec.decode(chunkX, chunkY, chunkZ, payload, remap);
            }

            chunksLoaded.incrementAndGet();
            return snapshot;
        } catch (IOException | RuntimeException failure) {
            LOG.error("Chunk [{}, {}, {}] could not be read from {}; "
                            + "regenerating it",
                    chunkX, chunkY, chunkZ, regionPos.fileName(), failure);
            return null;
        }
    }

    // ===============================================================
    // Saving
    // ===============================================================

    /**
     * Returns as soon as the capture is queued. Everything expensive &mdash;
     * compression, sector allocation, the write itself &mdash; happens on the save
     * thread, so a streaming pass that unloads a hundred chunks pays a hundred queue
     * offers and no disk time at all.
     */
    @Override
    public void save(ChunkSnapshot snapshot) {
        if (!running.get()) {
            LOG.warn("{} arrived after the save thread stopped; "
                    + "it will not be written", snapshot);
            return;
        }
        synchronized (drainLock) {
            outstanding++;
        }
        pending.add(snapshot);
    }

    private void drainLoop() {
        LOG.info("Save thread started for '{}'", worldData.worldName());

        while (running.get() || !pending.isEmpty()) {
            ChunkSnapshot snapshot;
            try {
                snapshot = pending.poll(POLL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (snapshot == null) {
                continue;
            }

            try {
                write(snapshot);
                chunksWritten++;
            } catch (IOException | RuntimeException failure) {
                LOG.error("Failed writing {}", snapshot, failure);
            } finally {
                synchronized (drainLock) {
                    outstanding--;
                    drainLock.notifyAll();
                }
            }
        }

        LOG.info("Save thread stopped for '{}' ({} chunks written, "
                + "{} loaded)", worldData.worldName(), chunksWritten, chunksLoaded.get());
    }

    private void write(ChunkSnapshot snapshot) throws IOException {
        RegionPos regionPos = RegionPos.containing(
                snapshot.chunkX(), snapshot.chunkY(), snapshot.chunkZ());
        int index = RegionPos.chunkIndex(
                snapshot.chunkX(), snapshot.chunkY(), snapshot.chunkZ());

        RegionFile region = openRegion(regionPos, true);

        if (snapshot.isUniform() && !snapshot.hasExtras()) {
            /*
             * No payload at all: the state id lives in the eight-byte entry. Only when
             * there is nothing else to store — a uniform chunk carrying addon data still
             * needs a payload to put it in.
             */
            region.writeUniform(index, snapshot.uniformStateId());
        } else {
            region.writePayload(index, ChunkCodec.encode(snapshot));
        }
    }

    /**
     * Blocks until every queued capture has been written. The reason the outstanding count
     * exists rather than a queue-empty check: a capture removed from the queue but still
     * mid-write makes an empty queue look like a finished save.
     */
    public void flush() {
        synchronized (drainLock) {
            while (outstanding > 0) {
                try {
                    drainLock.wait(POLL_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    // ===============================================================
    // Region Files
    // ===============================================================

    /**
     * The open region file for a coordinate, opened on demand, or {@code null} when it does
     * not exist and {@code create} is {@code false}.
     *
     * <p>Loading passes {@code false}: a read miss must not litter the save with empty
     * region files for every unexplored corner of the world.
     */
    private RegionFile openRegion(RegionPos pos, boolean create) throws IOException {
        synchronized (openRegions) {
            RegionFile cached = openRegions.get(pos);
            if (cached != null) {
                return cached;
            }

            if (!create) {
                /*
                 * A region covers 4096 chunks, and in a barely-edited world almost every
                 * one is a miss. Without remembering them, each costs its own filesystem
                 * probe on the generation thread.
                 */
                if (absentRegions.contains(pos)) {
                    return null;
                }
                if (!Files.exists(regionDirectory.resolve(pos.fileName()))) {
                    absentRegions.add(pos);
                    return null;
                }
            }

            RegionFile opened = RegionFile.open(regionDirectory, pos);
            absentRegions.remove(pos);
            openRegions.put(pos, opened);
            evictExcessRegions();
            return opened;
        }
    }

    /** Closes least-recently-used files past the cap. Callers hold the map's monitor. */
    private void evictExcessRegions() {
        Iterator<Map.Entry<RegionPos, RegionFile>> stale = openRegions.entrySet().iterator();
        while (openRegions.size() > OPEN_REGION_LIMIT && stale.hasNext()) {
            Map.Entry<RegionPos, RegionFile> entry = stale.next();
            stale.remove();
            closeQuietly(entry.getValue());
        }
    }

    private static void closeQuietly(RegionFile region) {
        try {
            region.close();
        } catch (IOException e) {
            LOG.warn("Failed closing {}", region, e);
        }
    }

    // ===============================================================
    // World metadata
    // ===============================================================

    /** The world's metadata, including the seed generation must use. */
    public WorldData worldData() {
        return worldData;
    }

    /** Replaces the world's metadata and writes it out atomically. */
    public void writeWorldData(WorldData updated) {
        this.worldData = updated;
        try {
            writeAtomically(root.resolve(WORLD_FILE), updated.encode());
        } catch (IOException e) {
            LOG.error("Failed writing {} for '{}'",
                    WORLD_FILE, updated.worldName(), e);
        }
    }

    /**
     * Writes a whole small file by creating a sibling temporary and renaming it over the
     * target, so a crash leaves either the old file or the new one and never a half-written
     * one. Right for {@code world.strdat} and {@code registry.strdat}, which are rewritten
     * whole; {@link RegionFile} uses a different mechanism, since renaming a multi-megabyte
     * region per chunk saved would be absurd.
     */
    private static void writeAtomically(Path target, byte[] contents) throws IOException {
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(temporary, contents);
        try {
            Files.move(temporary, target,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException notAtomic) {
            /*
             * Some filesystems cannot rename atomically. A plain replace is still better
             * than writing the target in place, so fall back rather than fail the save.
             */
            LOG.warn("{} does not support atomic rename; "
                    + "falling back to a plain replace", target.getParent());
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ===============================================================
    // Statistics
    // ===============================================================

    /** How many chunks have been written this session. */
    public long chunksWritten() {
        return chunksWritten;
    }

    /** How many chunks have been restored from disk this session. */
    public long chunksLoaded() {
        return chunksLoaded.get();
    }

    /** The translation applied to every id read from this world. */
    public RegistryRemap remap() {
        return remap;
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Flushes every pending write, stops the save thread, and closes all region files.
     * Captures are drained <em>before</em> the thread is told to stop, so a shutdown never
     * discards a chunk the streaming pass had already handed over.
     */
    @Override
    public void close() {
        flush();
        running.set(false);

        try {
            saveThread.join(TimeUnit.SECONDS.toMillis(10));
            if (saveThread.isAlive()) {
                LOG.warn("Save thread did not stop within 10s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        writeWorldData(worldData.touched());

        List<RegionFile> toClose;
        synchronized (openRegions) {
            toClose = new ArrayList<>(openRegions.values());
            openRegions.clear();
        }
        for (RegionFile region : toClose) {
            closeQuietly(region);
        }

        LOG.info("World '{}' ({} chunks written, {} loaded)",
                worldData.worldName(), chunksWritten, chunksLoaded.get());
    }
}
