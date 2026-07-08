package engine.strata.core.world.mesh;

import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.block.BlockMaterial;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.world.chunk.Chunk;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.ChunkPos;
import engine.strata.core.world.chunk.SubChunk;
import engine.strata.core.world.render.MaterialRegistry;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import org.apache.logging.log4j.Logger;

import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

// ===============================================================
// ChunkMeshBuilder
// ===============================================================

/**
 * Builds chunk meshes on a dedicated background thread with neighbour-aware face
 * culling, producing indexed geometry in the Helios {@link VertexLayout}.
 *
 * <p>Optimizations preserved and adapted from the original StrataEngine mesher:
 * <ul>
 *   <li>Only allocated, non-empty subchunks are visited, and uniform-air
 *       subchunks are skipped wholesale.</li>
 *   <li>A face is emitted only when the neighbouring voxel does not fully occlude
 *       it, including correct look-ups across chunk boundaries via the chunk's
 *       cached neighbour references &mdash; so shared faces between solid blocks
 *       cost nothing.</li>
 *   <li>Reusable growable scratch arrays are owned by the worker thread rather
 *       than allocated per chunk, and each quad emits four vertices plus six
 *       indices instead of six vertices, cutting vertex count by a third.</li>
 * </ul>
 *
 * <p>Vertices are emitted in chunk-<em>local</em> space; the renderer positions
 * each chunk with a per-chunk model matrix, which keeps coordinates small and
 * lets many chunks share identical mesh math. The worker produces
 * {@link ChunkMeshData} only; all GPU upload happens on the render thread.
 */
public final class ChunkMeshBuilder implements Runnable {

    private static final Logger LOG = CoreLogger.get(ChunkMeshBuilder.class);

    private static final int MAX_PENDING_UPLOADS = 48;

    /**
     * UVs for the four corners of a horizontal face, in the corner order used by
     * {@code Face}: {@code (0,0) (1,0) (1,1) (0,1)}. Used by the top and bottom
     * faces, whose textures are not vertically directional.
     */
    private static final float[] FACE_UVS = {0, 0, 1, 0, 1, 1, 0, 1};

    /**
     * UVs for the four corners of a vertical (side) face. The side faces order
     * their corners bottom, bottom, top, top, so this maps the bottom corners to
     * {@code V=1} and the top corners to {@code V=0}. Because textures load with
     * {@code V=0} at the top of the image, this keeps the top of the texture at
     * the top of the face instead of rendering it upside down.
     */
    private static final float[] SIDE_UVS = {0, 1, 1, 1, 1, 0, 0, 0};

    private final ChunkManager chunkManager;
    private final MaterialRegistry materials;

    private final Set<ChunkPos> meshingQueue = ConcurrentHashMap.newKeySet();
    private final Queue<ChunkMeshData> uploadQueue = new ConcurrentLinkedQueue<>();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread thread;

    private final FloatArray scratchVerts = new FloatArray(1 << 18);
    private final IntArray scratchIndices = new IntArray(1 << 17);

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    public ChunkMeshBuilder(ChunkManager chunkManager, MaterialRegistry materials) {
        this.chunkManager = chunkManager;
        this.materials = materials;
        LOG.info("[ChunkMesh] - Init - Chunk mesh builder ready");
    }

    /** Starts the meshing thread. Call once after construction. */
    public void start() {
        if (running.compareAndSet(false, true)) {
            thread = new Thread(this, "StrataChunkMesh");
            thread.setDaemon(true);
            thread.start();
        }
    }

    @Override
    public void run() {
        LOG.info("[ChunkMesh] - Status - Meshing thread started");
        while (running.get()) {
            try {
                if (uploadQueue.size() >= MAX_PENDING_UPLOADS) {
                    Thread.sleep(5);
                    continue;
                }
                ChunkPos pos = pollQueue();
                if (pos == null) {
                    Thread.sleep(15);
                    continue;
                }
                meshChunk(pos);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                LOG.error("[ChunkMesh] - Error - Failed meshing a chunk", e);
            }
        }
        LOG.info("[ChunkMesh] - Status - Meshing thread stopped");
    }

    private ChunkPos pollQueue() {
        var it = meshingQueue.iterator();
        if (!it.hasNext()) {
            return null;
        }
        ChunkPos pos = it.next();
        meshingQueue.remove(pos);
        return pos;
    }

    // ===============================================================
    // Meshing
    // ===============================================================

    private void meshChunk(ChunkPos pos) {
        Chunk chunk = chunkManager.getChunk(pos.x(), pos.z());
        if (chunk == null || !chunk.isGenerated()) {
            return;
        }

        scratchVerts.clear();
        scratchIndices.clear();
        buildChunkMesh(chunk);

        int vertexCount = scratchVerts.size() / VertexLayout.FLOATS_PER_VERTEX;
        int indexCount = scratchIndices.size();

        ChunkMeshData data = new ChunkMeshData(pos,
                scratchVerts.toArray(), scratchIndices.toArray(), vertexCount, indexCount);
        uploadQueue.offer(data);
        chunk.setNeedsRemesh(false);
    }

    private void buildChunkMesh(Chunk chunk) {
        short air = BlockRegistry.AIR.getNumericId();
        for (Integer subChunkY : chunk.getSubChunkLevels()) {
            SubChunk subChunk = chunk.getSubChunk(subChunkY);
            if (subChunk == null || subChunk.isEmpty()) {
                continue;
            }
            if (subChunk.isUniform() && subChunk.getUniformBlockId() == air) {
                continue;
            }

            int baseY = subChunkY * SubChunk.SIZE;
            for (int localY = 0; localY < SubChunk.SIZE; localY++) {
                int y = baseY + localY;
                for (int z = 0; z < SubChunk.SIZE; z++) {
                    for (int x = 0; x < SubChunk.SIZE; x++) {
                        short blockId = subChunk.getBlock(x, localY, z);
                        if (blockId == air) {
                            continue;
                        }
                        emitBlock(chunk, x, y, z, BlockRegistry.getByNumericId(blockId));
                    }
                }
            }
        }
    }

    // ===============================================================
    // Per-Block Faces
    // ===============================================================

    /**
     * Emits the visible faces of a single full-cube block at chunk-local
     * {@code (x, y, z)}. Each of the six faces is tested against its neighbour;
     * hidden faces are skipped. The face's material index (resolved from the
     * block's per-face material assignment) is written into each vertex so the
     * geometry shader can look up the bindless material.
     */
    private void emitBlock(Chunk chunk, int x, int y, int z, Block block) {
        BlockMaterial blockMaterial = block.getMaterial();
        for (Face face : Face.VALUES) {
            if (isFaceVisible(chunk, x + face.nx, y + face.ny, z + face.nz)) {
                int materialIndex = materials.indexOf(blockMaterial.face(face.ordinal()));
                emitFace(x, y, z, face, materialIndex);
            }
        }
    }

    /**
     * Determines whether a face toward the given neighbour voxel should be
     * emitted: visible if the neighbour is air or a non-full block. Neighbour
     * look-ups across the chunk's horizontal boundary follow the cached
     * neighbour references; a missing neighbour renders the face (chunk edge).
     */
    private boolean isFaceVisible(Chunk chunk, int x, int y, int z) {
        if (x >= 0 && x < SubChunk.SIZE && z >= 0 && z < SubChunk.SIZE) {
            return isTransparent(chunk.getBlock(x, y, z));
        }

        Chunk neighbor;
        int lx = x;
        int lz = z;
        if (x < 0) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.WEST);
            lx = SubChunk.SIZE - 1;
        } else if (x >= SubChunk.SIZE) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.EAST);
            lx = 0;
        } else if (z < 0) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.NORTH);
            lz = SubChunk.SIZE - 1;
        } else {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.SOUTH);
            lz = 0;
        }

        if (neighbor == null) {
            return true;
        }
        return isTransparent(neighbor.getBlock(lx, y, lz));
    }

    private boolean isTransparent(short blockId) {
        if (blockId == BlockRegistry.AIR.getNumericId()) {
            return true;
        }
        return !BlockRegistry.getByNumericId(blockId).isFullBlock();
    }

    // ===============================================================
    // Quad Emission
    // ===============================================================

    /**
     * Emits one unit-cube face as two triangles (four vertices, six indices) in
     * chunk-local space with the face normal, per-face UVs, and the material
     * index carried in the vertex colour's x component. Directional shading is
     * no longer baked in; the deferred lighting pass computes it from the normal.
     */
    private void emitFace(int x, int y, int z, Face face, int materialIndex) {
        int baseVertex = scratchVerts.size() / VertexLayout.FLOATS_PER_VERTEX;

        for (int i = 0; i < 4; i++) {
            float vx = x + face.corners[i * 3];
            float vy = y + face.corners[i * 3 + 1];
            float vz = z + face.corners[i * 3 + 2];
            float u = face.uvs[i * 2];
            float v = face.uvs[i * 2 + 1];
            pushVertex(vx, vy, vz, face.nx, face.ny, face.nz, u, v, materialIndex);
        }

        scratchIndices.add(baseVertex);
        scratchIndices.add(baseVertex + 1);
        scratchIndices.add(baseVertex + 2);
        scratchIndices.add(baseVertex);
        scratchIndices.add(baseVertex + 2);
        scratchIndices.add(baseVertex + 3);
    }

    /**
     * Pushes one interleaved vertex in {@link VertexLayout} order: position(3),
     * normal(3), tangent(4), uv(2), colour(4). The material index is encoded as a
     * float in colour.x (recovered as an int in the vertex shader); the remaining
     * colour components are unused and left at a neutral tint.
     */
    private void pushVertex(float x, float y, float z,
                            int nx, int ny, int nz,
                            float u, float v,
                            int materialIndex) {
        scratchVerts.add(x);
        scratchVerts.add(y);
        scratchVerts.add(z);
        scratchVerts.add(nx);
        scratchVerts.add(ny);
        scratchVerts.add(nz);
        // Tangent: an arbitrary orthogonal direction plus handedness; adequate
        // until normal-mapped textures need a precise per-face basis.
        scratchVerts.add(1.0f);
        scratchVerts.add(0.0f);
        scratchVerts.add(0.0f);
        scratchVerts.add(1.0f);
        scratchVerts.add(u);
        scratchVerts.add(v);
        scratchVerts.add((float) materialIndex);
        scratchVerts.add(0.0f);
        scratchVerts.add(0.0f);
        scratchVerts.add(1.0f);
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
        Chunk chunk = chunkManager.getChunk(pos.x(), pos.z());
        if (chunk == null || !chunk.isGenerated()) {
            return;
        }
        meshingQueue.add(pos);
    }

    /** @return the next finished CPU mesh to upload, or {@code null} if none. */
    public ChunkMeshData pollUpload() {
        return uploadQueue.poll();
    }

    public int queueSize() {
        return meshingQueue.size();
    }

    public int uploadQueueSize() {
        return uploadQueue.size();
    }

    /** Stops the meshing thread and clears pending work. */
    public void stop() {
        running.set(false);
        meshingQueue.clear();
        uploadQueue.clear();
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ===============================================================
    // Face Geometry
    // ===============================================================

    /**
     * The six cube faces, each carrying its neighbour offset (for culling), its
     * outward normal, its four corner offsets wound counter-clockwise, and the
     * UVs for those corners. Face order (UP, DOWN, NORTH, SOUTH, WEST, EAST)
     * matches the {@code BlockMaterial.FACE_*} indices so a face ordinal selects
     * the right per-face material directly.
     *
     * <p>The four vertical faces order their corners bottom, bottom, top, top, so
     * they use {@link #SIDE_UVS}, which maps the top corners to {@code V=0} and
     * the bottom corners to {@code V=1}. Textures are loaded with {@code V=0} at
     * the top of the image, so this puts the top of the texture (for example the
     * grass band of a grass side texture) at the top of the face rather than
     * upside down. The horizontal top and bottom faces use {@link #FACE_UVS}
     * unchanged.
     */
    private enum Face {
        UP(0, 1, 0,
                new float[]{0, 1, 1, 0, 1, 0, 1, 1, 0, 1, 1, 1}, FACE_UVS),
        DOWN(0, -1, 0,
                new float[]{0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1}, FACE_UVS),
        NORTH(0, 0, -1,
                new float[]{1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0}, SIDE_UVS),
        SOUTH(0, 0, 1,
                new float[]{0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1}, SIDE_UVS),
        WEST(-1, 0, 0,
                new float[]{0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0}, SIDE_UVS),
        EAST(1, 0, 0,
                new float[]{1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1}, SIDE_UVS);

        static final Face[] VALUES = values();

        final int nx;
        final int ny;
        final int nz;
        final float[] corners;
        final float[] uvs;

        Face(int nx, int ny, int nz, float[] corners, float[] uvs) {
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
            this.corners = corners;
            this.uvs = uvs;
        }
    }

    // ===============================================================
    // Growable Primitive Arrays
    // ===============================================================

    /** A growable float array reused across meshing jobs to avoid per-chunk allocation. */
    private static final class FloatArray {
        private float[] arr;
        private int size;

        FloatArray(int initialCapacity) {
            arr = new float[initialCapacity];
        }

        void clear() {
            size = 0;
        }

        void add(float value) {
            if (size == arr.length) {
                float[] bigger = new float[arr.length * 2];
                System.arraycopy(arr, 0, bigger, 0, size);
                arr = bigger;
            }
            arr[size++] = value;
        }

        int size() {
            return size;
        }

        float[] toArray() {
            float[] out = new float[size];
            System.arraycopy(arr, 0, out, 0, size);
            return out;
        }
    }

    /** A growable int array reused across meshing jobs to avoid per-chunk allocation. */
    private static final class IntArray {
        private int[] arr;
        private int size;

        IntArray(int initialCapacity) {
            arr = new int[initialCapacity];
        }

        void clear() {
            size = 0;
        }

        void add(int value) {
            if (size == arr.length) {
                int[] bigger = new int[arr.length * 2];
                System.arraycopy(arr, 0, bigger, 0, size);
                arr = bigger;
            }
            arr[size++] = value;
        }

        int size() {
            return size;
        }

        int[] toArray() {
            int[] out = new int[size];
            System.arraycopy(arr, 0, out, 0, size);
            return out;
        }
    }
}
