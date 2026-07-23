package engine.strata.core.world.mesh;

import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.block.BlockMaterial;
import engine.strata.core.world.block.FaceMaterial;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.world.chunk.Chunk;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.ChunkPos;
import engine.strata.core.world.render.MaterialRegistry;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import org.apache.logging.log4j.Logger;

import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

// ===============================================================
// ChunkMeshBuilder
// ===============================================================

/**
 * Builds chunk meshes on a dedicated background thread with neighbour-aware face
 * culling, producing indexed geometry in the Helios {@link VertexLayout}.
 *
 * <p>Optimizations preserved and adapted from the original StrataEngine mesher:
 * <ul>
 *   <li>Empty and uniform-air chunks are skipped wholesale before any per-voxel
 *       work.</li>
 *   <li>A face is emitted only when the neighbouring voxel does not fully occlude
 *       it, including correct look-ups across all six chunk boundaries (now
 *       spanning {@code TOP} and {@code BOTTOM} as well) via the chunk's cached
 *       neighbour references &mdash; so shared faces between solid blocks cost
 *       nothing.</li>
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

    // Depth of the finished-mesh buffer the render thread drains. Kept well above
    // the render thread's per-frame upload budget so the mesh worker is not
    // constantly stalled waiting for the buffer to clear during heavy streaming.
    private static final int MAX_PENDING_UPLOADS = 160;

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

    /**
     * Chunks awaiting meshing, ordered nearest-to-the-player first so the area
     * around the camera fills in before distant chunks, and so a block edit (which
     * happens at the player) is meshed almost immediately rather than behind the
     * bulk-load backlog. {@link #queued} deduplicates: a chunk already queued is
     * not re-added.
     */
    private final PriorityBlockingQueue<MeshTask> taskQueue = new PriorityBlockingQueue<>();
    private final ConcurrentHashMap<ChunkPos, MeshTask> queued = new ConcurrentHashMap<>();
    private final AtomicLong meshSeq = new AtomicLong();

    /** Player chunk coordinate, updated each tick; the meshing priority centre. */
    private volatile int centerX;
    private volatile int centerY;
    private volatile int centerZ;

    private final Queue<ChunkMeshData> uploadQueue = new ConcurrentLinkedQueue<>();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread thread;

    private final FloatArray scratchVerts = new FloatArray(1 << 18);
    private final IntArray scratchIndices = new IntArray(1 << 17);

    /**
     * When {@code true}, opaque full-cube blocks are greedy-meshed: coplanar,
     * same-material, same-direction faces are merged into single large rectangles
     * (with tiled UVs, which the block sampler repeats), cutting vertex counts
     * dramatically on flat terrain. Non-cube and non-opaque blocks keep the
     * per-face model path. Set {@code false} to fall back to per-face meshing.
     */
    private static final boolean GREEDY_MESHING = true;

    /** Reused {@code 32x32} slice mask for greedy meshing: {@code -1} = no face, else material index. */
    private final int[] greedyMask = new int[Chunk.SIZE * Chunk.SIZE];

    /**
     * Cache of per-face material indices for greedy-meshable blocks, keyed by
     * numeric block id. A value of {@link #NOT_GREEDY} caches a negative result.
     * Accessed only on the single mesher thread, so no synchronization is needed.
     */
    private final java.util.HashMap<Short, int[]> greedyFaceCache = new java.util.HashMap<>();
    private static final int[] NOT_GREEDY = new int[0];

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
        MeshTask task = taskQueue.poll();
        if (task == null) {
            return null;
        }
        // Remove the dedup entry before meshing so a re-request during the mesh
        // (e.g. a block edit) is not skipped and re-meshes with the new data.
        queued.remove(task.pos, task);
        return task.pos;
    }

    // ===============================================================
    // Meshing
    // ===============================================================

    private void meshChunk(ChunkPos pos) {
        Chunk chunk = chunkManager.getChunk(pos.x(), pos.y(), pos.z());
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
        if (chunk.isEmpty()) {
            return;
        }
        if (chunk.isUniform() && chunk.getUniformBlockId() == air) {
            return;
        }
        if (GREEDY_MESHING) {
            buildChunkMeshGreedy(chunk, air);
        } else {
            buildChunkMeshSimple(chunk, air);
        }
    }

    /** Per-face meshing: every visible face of every block emitted individually. */
    private void buildChunkMeshSimple(Chunk chunk, short air) {
        for (int y = 0; y < Chunk.SIZE; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    short blockId = chunk.getBlock(x, y, z);
                    if (blockId == air) {
                        continue;
                    }
                    emitBlock(chunk, x, y, z, BlockRegistry.getByNumericId(blockId));
                }
            }
        }
    }

    // ===============================================================
    // Greedy Meshing — opaque full cubes
    // ===============================================================

    /**
     * Meshes the chunk in two passes: non-cube / non-opaque blocks keep the
     * per-face model path, while opaque full cubes have their visible faces
     * greedy-merged per axis and per side into large rectangles.
     */
    private void buildChunkMeshGreedy(Chunk chunk, short air) {
        for (int y = 0; y < Chunk.SIZE; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    short blockId = chunk.getBlock(x, y, z);
                    if (blockId == air) {
                        continue;
                    }
                    Block block = BlockRegistry.getByNumericId(blockId);
                    if (greedyFaceMaterials(block) != null) {
                        continue; // handled by the greedy pass below
                    }
                    emitBlock(chunk, x, y, z, block);
                }
            }
        }

        for (int axis = 0; axis < 3; axis++) {
            meshGreedyAxis(chunk, air, axis, +1);
            meshGreedyAxis(chunk, air, axis, -1);
        }
    }

    /**
     * Returns the six per-face material indices for a block if it is an opaque
     * full cube eligible for greedy meshing, or {@code null} otherwise. Results
     * are cached per numeric block id.
     */
    private int[] greedyFaceMaterials(Block block) {
        if (!block.isFullBlock()) {
            return null;
        }
        BlockMaterial bm = block.getMaterial();
        if (bm == null) {
            return null;
        }
        short id = block.getNumericId();
        int[] cached = greedyFaceCache.get(id);
        if (cached != null) {
            return cached == NOT_GREEDY ? null : cached;
        }
        int[] mats = new int[6];
        for (int f = 0; f < 6; f++) {
            FaceMaterial fm = bm.face(f);
            if (fm == null) {
                greedyFaceCache.put(id, NOT_GREEDY);
                return null;
            }
            mats[f] = materials.indexOf(fm);
        }
        greedyFaceCache.put(id, mats);
        return mats;
    }

    /**
     * Greedy-meshes every opaque full-cube face perpendicular to {@code axis}
     * (0=x, 1=y, 2=z) on the given {@code sign} side (+1 = positive face, -1 =
     * negative). For each slice it fills {@link #greedyMask} with the per-cell face
     * material (or {@code -1}) and merges same-material runs into rectangles.
     */
    private void meshGreedyAxis(Chunk chunk, short air, int axis, int sign) {
        /*
         * In-plane axes. For the vertical side faces (x or z normal) the second
         * in-plane axis is Y, and the texture V is flipped so its top stays up;
         * the horizontal up/down faces span X and Z with no vertical flip.
         */
        int aAxis;
        int bAxis;
        boolean flipV;
        if (axis == 1) {          // Y normal (UP / DOWN)
            aAxis = 0; bAxis = 2; flipV = false;
        } else if (axis == 0) {   // X normal (WEST / EAST)
            aAxis = 2; bAxis = 1; flipV = true;
        } else {                  // Z normal (NORTH / SOUTH)
            aAxis = 0; bAxis = 1; flipV = true;
        }
        int faceOrdinal = faceOrdinal(axis, sign);
        int nx = axis == 0 ? sign : 0;
        int ny = axis == 1 ? sign : 0;
        int nz = axis == 2 ? sign : 0;
        int s = Chunk.SIZE;

        for (int layer = 0; layer < s; layer++) {
            for (int b = 0; b < s; b++) {
                for (int a = 0; a < s; a++) {
                    int vx = comp(0, axis, aAxis, bAxis, layer, a, b);
                    int vy = comp(1, axis, aAxis, bAxis, layer, a, b);
                    int vz = comp(2, axis, aAxis, bAxis, layer, a, b);
                    int mat = -1;
                    short id = chunk.getBlock(vx, vy, vz);
                    if (id != air) {
                        int[] fm = greedyFaceMaterials(BlockRegistry.getByNumericId(id));
                        if (fm != null && isFaceVisible(chunk, vx + nx, vy + ny, vz + nz)) {
                            mat = fm[faceOrdinal];
                        }
                    }
                    greedyMask[a + b * s] = mat;
                }
            }
            emitGreedySlice(layer, axis, aAxis, bAxis, sign, nx, ny, nz, flipV);
        }
    }

    /** Merges same-material runs in {@link #greedyMask} into rectangles and emits each. */
    private void emitGreedySlice(int layer, int axis, int aAxis, int bAxis,
                                 int sign, int nx, int ny, int nz, boolean flipV) {
        int s = Chunk.SIZE;
        float planePos = sign > 0 ? layer + 1 : layer;

        for (int b0 = 0; b0 < s; b0++) {
            for (int a0 = 0; a0 < s; a0++) {
                int mat = greedyMask[a0 + b0 * s];
                if (mat < 0) {
                    continue;
                }
                // Extend width along a while the material matches.
                int w = 1;
                while (a0 + w < s && greedyMask[(a0 + w) + b0 * s] == mat) {
                    w++;
                }
                // Extend height along b while every cell of the row-range matches.
                int h = 1;
                boolean grow = true;
                while (b0 + h < s && grow) {
                    for (int aa = 0; aa < w; aa++) {
                        if (greedyMask[(a0 + aa) + (b0 + h) * s] != mat) {
                            grow = false;
                            break;
                        }
                    }
                    if (grow) {
                        h++;
                    }
                }
                // Consume the merged region so it is not emitted again.
                for (int bb = 0; bb < h; bb++) {
                    for (int aa = 0; aa < w; aa++) {
                        greedyMask[(a0 + aa) + (b0 + bb) * s] = -1;
                    }
                }
                emitGreedyQuad(a0, b0, w, h, planePos, axis, aAxis, bAxis, nx, ny, nz, mat, flipV);
            }
        }
    }

    /** Emits one merged {@code w x h} rectangle as two triangles with tiled UVs. */
    private void emitGreedyQuad(int a0, int b0, int w, int h, float planePos,
                                int axis, int aAxis, int bAxis,
                                int nx, int ny, int nz, int matIdx, boolean flipV) {
        int base = scratchVerts.size() / VertexLayout.FLOATS_PER_VERTEX;
        int[] ca = {a0, a0 + w, a0 + w, a0};
        int[] cb = {b0, b0, b0 + h, b0 + h};
        float[] cu = {0, w, w, 0};
        // Tiled V; flipped for vertical faces so the texture's top edge stays up.
        float[] cv = flipV ? new float[]{h, h, 0, 0} : new float[]{0, 0, h, h};

        for (int i = 0; i < 4; i++) {
            float px = coordF(0, axis, aAxis, bAxis, planePos, ca[i], cb[i]);
            float py = coordF(1, axis, aAxis, bAxis, planePos, ca[i], cb[i]);
            float pz = coordF(2, axis, aAxis, bAxis, planePos, ca[i], cb[i]);
            pushVertex(px, py, pz, nx, ny, nz, cu[i], cv[i], matIdx);
        }
        scratchIndices.add(base);
        scratchIndices.add(base + 1);
        scratchIndices.add(base + 2);
        scratchIndices.add(base);
        scratchIndices.add(base + 2);
        scratchIndices.add(base + 3);
    }

    /** Integer world-axis {@code target} coordinate from slice coords (layer,a,b). */
    private static int comp(int target, int axis, int aAxis, int bAxis, int layer, int a, int b) {
        if (target == axis) return layer;
        if (target == aAxis) return a;
        return b;
    }

    /** Float world-axis {@code target} coordinate from a merged quad's (planePos,a,b). */
    private static float coordF(int target, int axis, int aAxis, int bAxis,
                                float planePos, int a, int b) {
        if (target == axis) return planePos;
        if (target == aAxis) return a;
        return b;
    }

    /**
     * Maps an (axis, sign) direction to the {@code Face} enum ordinal used for
     * per-face material lookup: UP=0, DOWN=1, NORTH=2, SOUTH=3, WEST=4, EAST=5.
     */
    private static int faceOrdinal(int axis, int sign) {
        if (axis == 1) return sign > 0 ? 0 : 1; // UP / DOWN
        if (axis == 2) return sign > 0 ? 3 : 2; // SOUTH(+z) / NORTH(-z)
        return sign > 0 ? 5 : 4;                // EAST(+x) / WEST(-x)
    }

    // ===============================================================
    // Per-Block Faces — Model-driven geometry
    // ===============================================================

    /**
     * Emits the visible faces of a block by walking its resolved
     * {@link engine.strata.core.world.block.model.BlockModel}'s element list.
     *
     * <p>Each element defines a cuboid in 0–16 model space. The element is
     * scaled to 0–1 block-local space (divided by 16) and offset by the block's
     * chunk-local position. Each face inside the element carries its own UV,
     * cullface direction, and resolved {@link FaceMaterial}. Only faces whose
     * cullface direction sees a transparent neighbour (or faces with no cullface)
     * are emitted.
     *
     * <p>Falls back to the hardcoded unit-cube when the block has no resolved
     * model (e.g. before {@code resolveModels} has run).
     */
    private void emitBlock(Chunk chunk, int x, int y, int z, Block block) {
        engine.strata.core.world.block.model.BlockModel model = block.getResolvedModel();

        if (model == null || model.getElements().isEmpty()) {
            // Fallback: full unit cube with per-face material from BlockMaterial
            BlockMaterial blockMaterial = block.getMaterial();
            if (blockMaterial == null) return;
            for (Face face : Face.VALUES) {
                if (isFaceVisible(chunk, x + face.nx, y + face.ny, z + face.nz)) {
                    int matIdx = materials.indexOf(blockMaterial.face(face.ordinal()));
                    emitFace(x, y, z, face, matIdx);
                }
            }
            return;
        }

        // Walk every element in the resolved model
        for (engine.strata.core.world.block.model.BlockModel.Element element
                : model.getElements()) {
            emitElement(chunk, x, y, z, element);
        }
    }

    /**
     * Emits the faces of a single model element. Coordinates are in 0–16 model
     * space and are divided by 16 to get block-local 0–1 space, then offset by
     * the block's chunk-local position. Face UVs (also 0–16) are normalized the
     * same way, falling back to auto-UV from the element bounds when absent.
     */
    private void emitElement(Chunk chunk, int bx, int by, int bz,
                              engine.strata.core.world.block.model.BlockModel.Element element) {
        org.joml.Vector3f from = element.getFrom();
        org.joml.Vector3f to   = element.getTo();

        // Convert 0-16 model space to 0-1 block-local space
        float x0 = from.x / 16f, y0 = from.y / 16f, z0 = from.z / 16f;
        float x1 = to.x   / 16f, y1 = to.y   / 16f, z1 = to.z   / 16f;

        for (engine.strata.core.world.block.model.BlockModel.Face modelFace
                : engine.strata.core.world.block.model.BlockModel.Face.values()) {

            engine.strata.core.world.block.model.BlockModel.FaceData faceData =
                    element.getFaces().get(modelFace);
            if (faceData == null) continue;

            // Cullface check: only cull when the face explicitly declares a cullface
            // direction and that direction sees a solid neighbour.
            engine.strata.core.world.block.model.BlockModel.Face cull = faceData.getCullface();
            if (cull != null) {
                int[] dir = modelFaceDir(cull);
                if (!isFaceVisible(chunk, bx + dir[0], by + dir[1], bz + dir[2])) {
                    continue; // hidden by solid neighbour
                }
            }

            // Resolve material — skip if unresolved (e.g. missing strmat)
            engine.strata.core.world.block.FaceMaterial faceMat = faceData.getMaterial();
            if (faceMat == null) continue;
            int matIdx = materials.indexOf(faceMat);

            // Build quad in chunk-local space
            emitElementFace(bx, by, bz, x0, y0, z0, x1, y1, z1, modelFace, faceData, matIdx);
        }
    }

    /**
     * Emits one quad (four vertices, six indices) for a model element face.
     * Corner positions are computed from the element AABB for the given face
     * direction. UVs come from {@link engine.strata.core.world.block.model.BlockModel.FaceData}
     * when declared, otherwise from the element bounds.
     */
    private void emitElementFace(int bx, int by, int bz,
                                  float x0, float y0, float z0,
                                  float x1, float y1, float z1,
                                  engine.strata.core.world.block.model.BlockModel.Face face,
                                  engine.strata.core.world.block.model.BlockModel.FaceData faceData,
                                  int matIdx) {
        // 4 corners [x,y,z] and outward normal per face
        float[] corners;
        float nx, ny, nz;
        switch (face) {
            case UP    -> { corners = new float[]{x0,y1,z0, x1,y1,z0, x1,y1,z1, x0,y1,z1}; nx=0; ny=1; nz=0; }
            case DOWN  -> { corners = new float[]{x0,y0,z1, x1,y0,z1, x1,y0,z0, x0,y0,z0}; nx=0; ny=-1; nz=0; }
            case NORTH -> { corners = new float[]{x1,y0,z0, x0,y0,z0, x0,y1,z0, x1,y1,z0}; nx=0; ny=0; nz=-1; }
            case SOUTH -> { corners = new float[]{x0,y0,z1, x1,y0,z1, x1,y1,z1, x0,y1,z1}; nx=0; ny=0; nz=1; }
            case WEST  -> { corners = new float[]{x0,y0,z0, x0,y0,z1, x0,y1,z1, x0,y1,z0}; nx=-1; ny=0; nz=0; }
            case EAST  -> { corners = new float[]{x1,y0,z1, x1,y0,z0, x1,y1,z0, x1,y1,z1}; nx=1; ny=0; nz=0; }
            default    -> { return; }
        }

        // UVs: explicit from JSON (0–16 → 0–1) or auto-generated
        float[] uvs = autoElementUV(face, x0, y0, z0, x1, y1, z1);
        float[] rawUV = faceData.getUv();
        if (rawUV != null) {
            uvs = new float[]{rawUV[0]/16f, rawUV[1]/16f, rawUV[2]/16f, rawUV[3]/16f};
        }

        // Build the 4 UVs for the quad corners (u0,v0  u1,v0  u1,v1  u0,v1)
        float u0 = uvs[0], v0 = uvs[1], u1 = uvs[2], v1 = uvs[3];

        /*
         * Corners for vertical faces are wound bottom-bottom-top-top, so v0
         * (the smaller V = top of the texture image) must go on corners 2 and 3
         * (the top corners), not corners 0 and 1. Swapping here keeps the grass
         * band at the top of the face instead of the bottom.
         * Horizontal faces (UP/DOWN) use the same element bounds and are not
         * vertically directional, so they are unaffected by the corner winding.
         */
        boolean isVertical = face != engine.strata.core.world.block.model.BlockModel.Face.UP
                          && face != engine.strata.core.world.block.model.BlockModel.Face.DOWN;
        float[][] quadUVs = isVertical
                ? new float[][]{{u0,v1},{u1,v1},{u1,v0},{u0,v0}}   // V flipped for side faces
                : new float[][]{{u0,v0},{u1,v0},{u1,v1},{u0,v1}};  // normal for top/bottom

        int base = scratchVerts.size() / VertexLayout.FLOATS_PER_VERTEX;
        int inx = (int) nx, iny = (int) ny, inz = (int) nz;
        for (int i = 0; i < 4; i++) {
            pushVertex(bx + corners[i*3], by + corners[i*3+1], bz + corners[i*3+2],
                       inx, iny, inz, quadUVs[i][0], quadUVs[i][1], matIdx);
        }
        scratchIndices.add(base);     scratchIndices.add(base + 1); scratchIndices.add(base + 2);
        scratchIndices.add(base);     scratchIndices.add(base + 2); scratchIndices.add(base + 3);
    }

    /** Auto-generates normalized UVs from element bounds for a given face direction. */
    private float[] autoElementUV(engine.strata.core.world.block.model.BlockModel.Face face,
                                   float x0, float y0, float z0,
                                   float x1, float y1, float z1) {
        return switch (face) {
            case UP, DOWN  -> new float[]{x0, z0, x1, z1};
            case NORTH     -> new float[]{1f-x1, 1f-y1, 1f-x0, 1f-y0};
            case SOUTH     -> new float[]{x0,    1f-y1, x1,    1f-y0};
            case WEST      -> new float[]{z0,    1f-y1, z1,    1f-y0};
            case EAST      -> new float[]{1f-z1, 1f-y1, 1f-z0, 1f-y0};
        };
    }

    /** Maps a {@link engine.strata.core.world.block.model.BlockModel.Face} to a block-space direction. */
    private static int[] modelFaceDir(engine.strata.core.world.block.model.BlockModel.Face face) {
        return switch (face) {
            case UP    -> new int[]{  0,  1,  0};
            case DOWN  -> new int[]{  0, -1,  0};
            case NORTH -> new int[]{  0,  0, -1};
            case SOUTH -> new int[]{  0,  0,  1};
            case WEST  -> new int[]{ -1,  0,  0};
            case EAST  -> new int[]{  1,  0,  0};
        };
    }

    /**
     * Determines whether a face toward the given neighbour voxel should be
     * emitted: visible if the neighbour is air or a non-full block. Neighbour
     * look-ups across any of the chunk's six boundaries follow the cached
     * neighbour references; a missing neighbour renders the face (chunk edge).
     *
     * <p>Only a single coordinate can fall outside the cube for a unit-cube face
     * offset, so the boundary is resolved on whichever axis is out of range,
     * including the vertical {@code TOP}/{@code BOTTOM} directions introduced by
     * the true-3D chunk layout.
     */
    private boolean isFaceVisible(Chunk chunk, int x, int y, int z) {
        if (x >= 0 && x < Chunk.SIZE && y >= 0 && y < Chunk.SIZE
                && z >= 0 && z < Chunk.SIZE) {
            return isTransparent(chunk.getBlock(x, y, z));
        }

        Chunk neighbor;
        int lx = x;
        int ly = y;
        int lz = z;
        if (x < 0) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.WEST);
            lx = Chunk.SIZE - 1;
        } else if (x >= Chunk.SIZE) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.EAST);
            lx = 0;
        } else if (z < 0) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.NORTH);
            lz = Chunk.SIZE - 1;
        } else if (z >= Chunk.SIZE) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.SOUTH);
            lz = 0;
        } else if (y < 0) {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.BOTTOM);
            ly = Chunk.SIZE - 1;
        } else {
            neighbor = chunk.neighbor(Chunk.ChunkDirection.TOP);
            ly = 0;
        }

        if (neighbor == null) {
            return true;
        }
        return isTransparent(neighbor.getBlock(lx, ly, lz));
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
     * Pushes one interleaved vertex in the compact {@link VertexLayout} order:
     * position(3), normal(3), uv(2), material(1) &mdash; nine floats. The material
     * index is stored as a float and recovered as an int in the vertex shader,
     * which also reconstructs the tangent, so no per-vertex tangent or colour is
     * emitted.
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
        scratchVerts.add(u);
        scratchVerts.add(v);
        scratchVerts.add((float) materialIndex);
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
        if (chunk == null || !chunk.isGenerated()) {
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
        return uploadQueue.poll();
    }

    public int queueSize() {
        return taskQueue.size();
    }

    public int uploadQueueSize() {
        return uploadQueue.size();
    }

    /** Stops the meshing thread and clears pending work. */
    public void stop() {
        running.set(false);
        taskQueue.clear();
        queued.clear();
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
