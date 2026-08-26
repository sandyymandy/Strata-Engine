package engine.strata.client.render.mesh;

import engine.strata.client.render.MaterialRegistry;
import engine.strata.client.render.chunk.ChunkOcclusionState;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.WorkerCounts;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkManager;
import engine.strata.common.world.chunk.ChunkPos;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

// ===============================================================
// ChunkMeshBuilder
// ===============================================================

/**
 * Owns the work of turning chunks into geometry: what to mesh, in what order, and a pool
 * of workers doing it.
 *
 * <p>The meshing itself is {@link ChunkMesher}, one per worker. That split is what makes
 * the pool possible &mdash; all of the mutable scratch meshing needs went with it, so the
 * only state shared across workers is the queues, which were concurrent already.
 *
 * <p>Work is ordered nearest-the-player first, so the area around the camera fills in
 * before the horizon and a block edit is meshed almost immediately rather than behind the
 * bulk-load backlog. Workers pull from one shared priority queue, which keeps that order
 * global: a free worker always takes the most urgent chunk outstanding, not the most
 * urgent of some private share.
 *
 * <p>Finished geometry lands in an upload queue the render thread drains; nothing here
 * touches the GPU.
 */
public final class ChunkMeshBuilder {

    private static final Logger LOG = CoreLogger.get(ChunkMeshBuilder.class);

    /**
     * Depth of the finished-mesh buffer the render thread drains, beyond which workers
     * pause.
     *
     * <p>Kept well above the render thread's per-frame upload budget so workers are not
     * throttled during heavy streaming, but bounded: meshes waiting here hold their
     * vertex arrays on the heap, and a pool with nothing to stop it will outrun the
     * uploader indefinitely and turn a streaming burst into a memory spike.
     */
    private static final int MAX_PENDING_UPLOADS = 160;

    /** How long a worker blocks for work before looping to re-check the running flag. */
    private static final long POLL_TIMEOUT_MS = 200;

    /** How long a worker waits when the upload queue is full. */
    private static final long BACKPRESSURE_PAUSE_MS = 5;

    private final ChunkManager chunkManager;
    private final MaterialRegistry materials;

    /**
     * Chunks awaiting meshing, ordered nearest-to-the-player first. {@link #queued}
     * deduplicates: a chunk already waiting is not added twice.
     */
    private final PriorityBlockingQueue<MeshTask> taskQueue = new PriorityBlockingQueue<>();
    private final ConcurrentHashMap<ChunkPos, MeshTask> queued = new ConcurrentHashMap<>();

    /**
     * Chunks taken off the queue and not yet handed to the renderer: being meshed, or
     * finished and waiting in {@link #uploadQueue}.
     *
     * <p>Separate from {@link #queued}, which is released the moment a worker takes a
     * task so that a block edit arriving mid-mesh is not swallowed. Between that release
     * and the renderer consuming the result, a chunk belongs to no set at all — and
     * anything asking "is this chunk being dealt with?" was told no. With a hundred and
     * sixty finished meshes allowed to wait for upload, that is a hundred and sixty
     * chunks a sweep can mistake for stuck.
     */
    private final java.util.Set<ChunkPos> inFlight = ConcurrentHashMap.newKeySet();
    private final AtomicLong meshSeq = new AtomicLong();

    /** Player chunk coordinate, updated each tick; the meshing priority centre. */
    private volatile int centerX;
    private volatile int centerY;
    private volatile int centerZ;

    private final Queue<ChunkMeshData> uploadQueue = new ConcurrentLinkedQueue<>();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final List<Thread> workers = new ArrayList<>();

    /**
     * Which chunks the renderer has evicted for sustained occlusion, and so are not
     * worth meshing.
     *
     * <p>Held here rather than on the chunks themselves because visibility is a fact
     * about a camera, not about terrain. The renderer writes the verdicts; this is
     * the one place that acts on them.
     */
    private final ChunkOcclusionState occlusion = new ChunkOcclusionState();

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    public ChunkMeshBuilder(ChunkManager chunkManager, MaterialRegistry materials) {
        this.chunkManager = chunkManager;
        this.materials = materials;
        LOG.info("Chunk mesh builder ready ({} worker(s))", WorkerCounts.meshWorkers());
    }

    /** @return the occlusion table this mesher skips against, for the renderer to fill. */
    public ChunkOcclusionState occlusion() {
        return occlusion;
    }

    /**
     * Starts the worker pool. Call once after construction, and after the material table
     * is baked: workers read it without synchronizing, and starting them is what
     * publishes it to them safely.
     */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        int count = WorkerCounts.meshWorkers();
        for (int i = 0; i < count; i++) {
            Thread worker = new Thread(this::runWorker, "StrataChunkMesh-" + i);
            worker.setDaemon(true);
            workers.add(worker);
            worker.start();
        }
        LOG.info("Meshing pool started ({} threads)", count);
    }

    /** One worker: its own mesher, the shared queue. */
    private void runWorker() {
        ChunkMesher mesher = new ChunkMesher(chunkManager, materials);
        while (running.get()) {
            try {
                if (uploadQueue.size() >= MAX_PENDING_UPLOADS) {
                    Thread.sleep(BACKPRESSURE_PAUSE_MS);
                    continue;
                }
                MeshTask task = taskQueue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (task == null) {
                    continue;
                }
                /*
                 * The dedup entry goes before the mesh runs, not after, so a re-request
                 * arriving mid-mesh (a block edit) is queued again rather than dropped
                 * against an entry that is about to be removed anyway.
                 */
                queued.remove(task.pos, task);
                inFlight.add(task.pos);

                ChunkMeshData data = mesher.mesh(task.pos);
                if (data != null) {
                    uploadQueue.offer(data);
                } else {
                    inFlight.remove(task.pos);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                LOG.error("Failed meshing a chunk", e);
            }
        }
    }

    // ===============================================================
    // Queue API
    // ===============================================================

    /**
     * Requests a (re)mesh of a generated chunk.
     *
     * @param pos the chunk position.
     */
    public void requestMesh(ChunkPos pos) {
        Chunk chunk = chunkManager.getChunk(pos.x(), pos.y(), pos.z());
        if (chunk == null) {
            MeshLosses.MISSING.incrementAndGet();
            return;
        }
        if (!chunk.isGenerated()) {
            MeshLosses.NOT_GENERATED.incrementAndGet();
            return;
        }
        if (occlusion.isHidden(pos.packed())) {
            MeshLosses.HIDDEN.incrementAndGet();
            /*
             * GPU occlusion confirmed this chunk hidden behind nearer geometry for a
             * sustained streak and its arena mesh was evicted; skip the mesh-worker
             * cost until the renderer sees it as a render candidate again and clears
             * the entry, which re-requests a mesh itself. Nothing is remembered about
             * the request dropped here: the chunk is re-read when that eventual
             * re-mesh runs, so it picks up whatever the data is by then.
             */
            return;
        }
        long dx = pos.x() - centerX;
        long dy = pos.y() - centerY;
        long dz = pos.z() - centerZ;
        long priority = dx * dx + dy * dy + dz * dz;
        MeshTask task = new MeshTask(pos, priority, meshSeq.getAndIncrement());
        // Deduplicate: only enqueue if the chunk is not already awaiting meshing.
        if (queued.putIfAbsent(pos, task) == null) {
            taskQueue.offer(task);
        }
    }

    /**
     * Sets the meshing priority centre (the player's chunk). Chunks nearer this
     * point are meshed first. Called each tick by the world.
     *
     * @param chunkX player chunk X.
     * @param chunkY player chunk Y.
     * @param chunkZ player chunk Z.
     */
    public void setCenter(int chunkX, int chunkY, int chunkZ) {
        this.centerX = chunkX;
        this.centerY = chunkY;
        this.centerZ = chunkZ;
    }

    /** @return the next finished CPU mesh to upload, or {@code null} if none. */
    public ChunkMeshData pollUpload() {
        ChunkMeshData data = uploadQueue.poll();
        if (data != null) {
            inFlight.remove(data.pos());
        }
        return data;
    }

    /**
     * @return whether this chunk is already waiting to be meshed.
     *
     *         <p>For callers checking whether a chunk without a mesh is stuck or merely
     *         still in line. The two look identical from outside and want opposite
     *         responses.
     */
    public boolean isQueued(ChunkPos pos) {
        return queued.containsKey(pos) || inFlight.contains(pos);
    }

    public int queueSize() {
        return taskQueue.size();
    }

    public int uploadQueueSize() {
        return uploadQueue.size();
    }

    /** Stops every worker and clears pending work. */
    public void stop() {
        running.set(false);
        taskQueue.clear();
        queued.clear();
        inFlight.clear();
        uploadQueue.clear();
        for (Thread worker : workers) {
            worker.interrupt();
        }
        for (Thread worker : workers) {
            try {
                worker.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        workers.clear();
    }

    // ===============================================================
    // Queue Task
    // ===============================================================

    /**
     * A queued mesh request tagged with a distance-based priority (smaller =
     * nearer the player = meshed sooner). The monotonic {@code seq} breaks ties so
     * chunks at equal distance keep a stable, request-order relationship.
     */
    private static final class MeshTask implements Comparable<MeshTask> {
        final ChunkPos pos;
        final long priority;
        final long seq;

        MeshTask(ChunkPos pos, long priority, long seq) {
            this.pos = pos;
            this.priority = priority;
            this.seq = seq;
        }

        @Override
        public int compareTo(MeshTask other) {
            int c = Long.compare(priority, other.priority);
            return c != 0 ? c : Long.compare(seq, other.seq);
        }
    }
}
