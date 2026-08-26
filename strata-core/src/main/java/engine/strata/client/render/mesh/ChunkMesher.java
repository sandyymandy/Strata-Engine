package engine.strata.client.render.mesh;

import engine.strata.client.render.MaterialRegistry;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockMaterial;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.FaceMaterial;
import engine.strata.common.world.block.model.BlockModel;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkManager;
import engine.strata.common.world.chunk.ChunkPos;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import org.joml.Vector3f;

import java.util.HashMap;

/**
 * Turns one chunk into geometry, and holds the scratch it needs to do so.
 *
 * <p>Every mutable thing meshing touches — the vertex and index scratch, the greedy slice
 * mask, the per-state material cache — lives here, so one instance per worker means workers
 * share nothing. {@link ChunkMeshBuilder} keeps the queues, which are concurrent.
 *
 * <p><b>Not thread-safe, deliberately.</b> An instance belongs to one worker thread for its
 * lifetime.
 *
 * <p>The chunk data it reads is shared with the generator and the streaming pass. That is
 * safe because voxel storage outlives release: a chunk unloaded mid-mesh yields stale
 * geometry rather than a torn read, and the caller checks for that before publishing.
 */
final class ChunkMesher {

    /**
     * UVs for the four corners of a horizontal face, in {@code Face}'s corner order. Top
     * and bottom faces only, whose textures are not vertically directional.
     */
    private static final float[] FACE_UVS = {0, 0, 1, 0, 1, 1, 0, 1};

    /**
     * UVs for the four corners of a vertical face. Side faces wind their corners bottom,
     * bottom, top, top, so this maps the bottom pair to {@code V=1} and the top pair to
     * {@code V=0} — textures load with {@code V=0} at the top of the image, so anything
     * else draws them upside down.
     */
    private static final float[] SIDE_UVS = {0, 1, 1, 1, 1, 0, 0, 0};

    /**
     * Merges coplanar, same-material, same-direction faces of opaque full cubes into single
     * rectangles with tiled UVs, which cuts vertex counts sharply on flat terrain. Non-cube
     * and non-opaque blocks keep the per-face model path either way.
     */
    private static final boolean GREEDY_MESHING = true;

    private static final int[] NOT_GREEDY = new int[0];

    private final ChunkManager chunkManager;
    private final MaterialRegistry materials;

    private final FloatArray scratchVerts = new FloatArray(1 << 18);
    private final IntArray scratchIndices = new IntArray(1 << 17);

    /** Reused slice mask for greedy meshing: {@code -1} is no face, else a material index. */
    private final int[] greedyMask = new int[Chunk.SIZE * Chunk.SIZE];

    /**
     * Per-face material indices for greedy-meshable blocks, keyed by block-state id, with
     * {@link #NOT_GREEDY} caching a negative result. Per worker rather than shared: it is
     * small, and sharing it would put a lock on the hottest lookup in the mesher to save
     * rebuilding a few dozen entries per thread.
     */
    private final HashMap<Integer, int[]> greedyFaceCache = new HashMap<>();

    ChunkMesher(ChunkManager chunkManager, MaterialRegistry materials) {
        this.chunkManager = chunkManager;
        this.materials = materials;
    }

    /**
     * Builds the geometry of one chunk, or {@code null} if the chunk went away before or
     * during meshing and its geometry must not be published.
     */
    ChunkMeshData mesh(ChunkPos pos) {
        Chunk chunk = chunkManager.getChunk(pos.x(), pos.y(), pos.z());
        if (chunk == null) {
            MeshLosses.MISSING.incrementAndGet();
            return null;
        }
        if (!chunk.isGenerated()) {
            MeshLosses.NOT_GENERATED.incrementAndGet();
            return null;
        }
        if (chunk.isReleased()) {
            MeshLosses.RELEASED_BEFORE.incrementAndGet();
            return null;
        }

        scratchVerts.clear();
        scratchIndices.clear();
        buildChunkMesh(chunk);

        /*
         * Re-checked after building: the streaming pass may have unloaded this chunk while
         * the mesh was assembled, on its own thread. Reading a released chunk is safe, but
         * uploading geometry for one no longer in the world leaves an orphan mesh on the
         * GPU that nothing owns or frees.
         */
        if (chunk.isReleased()) {
            MeshLosses.RELEASED_DURING.incrementAndGet();
            return null;
        }

        int vertexCount = scratchVerts.size() / VertexLayout.FLOATS_PER_VERTEX;
        int indexCount = scratchIndices.size();
        return new ChunkMeshData(pos,
                scratchVerts.toArray(), scratchIndices.toArray(), vertexCount, indexCount);
    }

    // ===============================================================
    // Meshing
    // ===============================================================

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
                    emitBlock(chunk, x, y, z, chunk.getState(x, y, z));
                }
            }
        }
    }

    // ===============================================================
    // Greedy Meshing — opaque full cubes
    // ===============================================================

    /**
     * Two passes: non-cube and non-opaque blocks keep the per-face model path, then opaque
     * full cubes have their visible faces greedy-merged per axis and per side.
     */
    private void buildChunkMeshGreedy(Chunk chunk, short air) {
        for (int y = 0; y < Chunk.SIZE; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    short blockId = chunk.getBlock(x, y, z);
                    if (blockId == air) {
                        continue;
                    }
                    if (greedyFaceMaterials(chunk.getState(x, y, z)) != null) {
                        continue; // handled by the greedy pass below
                    }
                    emitBlock(chunk, x, y, z, chunk.getState(x, y, z));
                }
            }
        }

        for (int axis = 0; axis < 3; axis++) {
            meshGreedyAxis(chunk, air, axis, +1);
            meshGreedyAxis(chunk, air, axis, -1);
        }
    }

    /**
     * The six per-face material indices for a block eligible for greedy meshing, or
     * {@code null} when it is not.
     */
    private int[] greedyFaceMaterials(BlockState state) {
        Block block = state.getBlock();
        if (!block.isFullBlock()) {
            return null;
        }
        BlockMaterial bm = state.getMaterial();
        if (bm == null) {
            return null;
        }
        /*
         * Keyed by state, not by block: two states of one block can resolve to different
         * models and therefore different face materials, and a per-block cache would serve
         * the first one's materials to all of them.
         */
        int id = state.getGlobalId();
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
     * Greedy-meshes every opaque full-cube face perpendicular to {@code axis} — 0 is x, 1
     * is y, 2 is z — on the {@code sign} side. Each slice fills {@link #greedyMask} with the
     * per-cell face material and merges same-material runs into rectangles.
     */
    private void meshGreedyAxis(Chunk chunk, short air, int axis, int sign) {
        /*
         * In-plane axes. The vertical side faces take Y as their second in-plane axis and
         * flip V so the texture's top stays up; the horizontal faces span X and Z and do
         * not flip.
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
                        int[] fm = greedyFaceMaterials(chunk.getState(vx, vy, vz));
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
                int w = 1;
                while (a0 + w < s && greedyMask[(a0 + w) + b0 * s] == mat) {
                    w++;
                }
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
                /* Consumed, so the merged region is not emitted again. */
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
        /* Tiled V, flipped for vertical faces so the texture's top edge stays up. */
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

    /** The integer {@code target}-axis coordinate from slice coordinates. */
    private static int comp(int target, int axis, int aAxis, int bAxis, int layer, int a, int b) {
        if (target == axis) return layer;
        if (target == aAxis) return a;
        return b;
    }

    /** The float {@code target}-axis coordinate from a merged quad's slice coordinates. */
    private static float coordF(int target, int axis, int aAxis, int bAxis,
                                float planePos, int a, int b) {
        if (target == axis) return planePos;
        if (target == aAxis) return a;
        return b;
    }

    /**
     * Maps an axis and sign to the {@code Face} ordinal per-face material lookup uses:
     * UP=0, DOWN=1, NORTH=2, SOUTH=3, WEST=4, EAST=5.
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
     * Emits the visible faces of a block by walking its resolved {@link BlockModel}'s
     * elements. Each face carries its own UV, cullface direction and {@link FaceMaterial},
     * and is emitted only when it declares no cullface or that direction sees a transparent
     * neighbour.
     *
     * <p>Falls back to the unit cube when the block has no resolved model, which is the
     * case before {@code resolveModels} has run.
     */
    private void emitBlock(Chunk chunk, int x, int y, int z, BlockState state) {
        /*
         * Geometry comes from the state, not the block: a stair facing east is the
         * same authored model as one facing north, already rotated by the model
         * resolver, and only the state knows which orientation this voxel holds.
         */
        BlockModel model = state.getModel();

        if (model == null || model.getElements().isEmpty()) {
            BlockMaterial blockMaterial = state.getMaterial();
            if (blockMaterial == null) return;
            for (Face face : Face.VALUES) {
                if (isFaceVisible(chunk, x + face.nx, y + face.ny, z + face.nz)) {
                    int matIdx = materials.indexOf(blockMaterial.face(face.ordinal()));
                    emitFace(x, y, z, face, matIdx);
                }
            }
            return;
        }

        for (BlockModel.Element element : model.getElements()) {
            emitElement(chunk, x, y, z, element);
        }
    }

    /**
     * Emits the faces of a single model element. Element coordinates are divided by
     * {@link BlockModel#MODEL_SPACE_UNITS} into block-local {@code 0..1} space and offset by
     * the block's chunk-local position.
     *
     * <p>Face UVs normalise against {@link BlockModel#UV_SPACE_UNITS} instead — a different
     * divisor — so widening the model grid never shifts an authored UV rectangle.
     */
    private void emitElement(Chunk chunk, int bx, int by, int bz,
                              BlockModel.Element element) {
        Vector3f from = element.getFrom();
        Vector3f to   = element.getTo();

        final float modelUnits = BlockModel.MODEL_SPACE_UNITS;
        float x0 = from.x / modelUnits, y0 = from.y / modelUnits, z0 = from.z / modelUnits;
        float x1 = to.x   / modelUnits, y1 = to.y   / modelUnits, z1 = to.z   / modelUnits;

        for (BlockModel.Face modelFace : BlockModel.Face.values()) {

            BlockModel.FaceData faceData = element.getFaces().get(modelFace);
            if (faceData == null) continue;

            /* Culled only where a cullface is declared and that direction is solid. */
            BlockModel.Face cull = faceData.getCullface();
            if (cull != null) {
                int[] dir = modelFaceDir(cull);
                if (!isFaceVisible(chunk, bx + dir[0], by + dir[1], bz + dir[2])) {
                    continue; // hidden by solid neighbour
                }
            }

            /* Unresolved material — a missing .strmat — draws nothing rather than failing. */
            FaceMaterial faceMat = faceData.getMaterial();
            if (faceMat == null) continue;
            int matIdx = materials.indexOf(faceMat);

            emitElementFace(bx, by, bz, x0, y0, z0, x1, y1, z1, modelFace, faceData, matIdx);
        }
    }

    /**
     * Emits one quad for a model element face, its corners taken from the element bounds
     * for that direction and its UVs from the face when declared.
     */
    private void emitElementFace(int bx, int by, int bz,
                                  float x0, float y0, float z0,
                                  float x1, float y1, float z1,
                                  BlockModel.Face face,
                                  BlockModel.FaceData faceData,
                                  int matIdx) {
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

        /* Authored UVs take the texture-space divisor; absent ones come from the bounds. */
        float[] uvs = autoElementUV(face, x0, y0, z0, x1, y1, z1);
        float[] rawUV = faceData.getUv();
        if (rawUV != null) {
            final float uvUnits = BlockModel.UV_SPACE_UNITS;
            uvs = new float[]{rawUV[0]/uvUnits, rawUV[1]/uvUnits, rawUV[2]/uvUnits, rawUV[3]/uvUnits};
        }

        float u0 = uvs[0], v0 = uvs[1], u1 = uvs[2], v1 = uvs[3];

        /*
         * Vertical faces wind bottom-bottom-top-top, so v0 — the smaller V, the top of the
         * texture image — belongs on corners 2 and 3 rather than 0 and 1. Horizontal faces
         * are not vertically directional and are unaffected by the winding.
         */
        boolean isVertical = face != BlockModel.Face.UP && face != BlockModel.Face.DOWN;
        float[][] quadUVs = isVertical
                ? new float[][]{{u0,v1},{u1,v1},{u1,v0},{u0,v0}}
                : new float[][]{{u0,v0},{u1,v0},{u1,v1},{u0,v1}};

        int base = scratchVerts.size() / VertexLayout.FLOATS_PER_VERTEX;
        int inx = (int) nx, iny = (int) ny, inz = (int) nz;
        for (int i = 0; i < 4; i++) {
            pushVertex(bx + corners[i*3], by + corners[i*3+1], bz + corners[i*3+2],
                       inx, iny, inz, quadUVs[i][0], quadUVs[i][1], matIdx);
        }
        scratchIndices.add(base);     scratchIndices.add(base + 1); scratchIndices.add(base + 2);
        scratchIndices.add(base);     scratchIndices.add(base + 2); scratchIndices.add(base + 3);
    }

    /** Normalised UVs derived from the element bounds, for a face that declares none. */
    private float[] autoElementUV(BlockModel.Face face,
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

    /** Maps a {@link BlockModel.Face} to a block-space direction. */
    private static int[] modelFaceDir(BlockModel.Face face) {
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
     * Whether a face toward a neighbour voxel should be emitted: visible when that
     * neighbour is air or a non-full block. Lookups across any of the six boundaries follow
     * the cached neighbour references, and a missing neighbour draws the face.
     *
     * <p>A unit-cube face offset can put only one coordinate outside the cube, so the
     * boundary is resolved on whichever axis is out of range.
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
     * Emits one unit-cube face as two triangles in chunk-local space. No directional
     * shading is baked in; the deferred lighting pass computes it from the normal.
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
     * Pushes one interleaved vertex in {@link VertexLayout} order: position, normal, uv,
     * material — nine floats. The material index travels as a float and is recovered as an
     * int in the vertex shader, which also reconstructs the tangent, so neither a tangent
     * nor a colour is emitted per vertex.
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
    // Face Geometry
    // ===============================================================

    /**
     * The six cube faces, each carrying its neighbour offset, outward normal, four
     * counter-clockwise corner offsets and their UVs.
     *
     * <p><b>Declaration order matches the {@code BlockMaterial.FACE_*} indices</b>, so a
     * face ordinal selects the right per-face material directly. The four vertical faces
     * take {@link #SIDE_UVS} rather than {@link #FACE_UVS} for the winding reason given on
     * those constants.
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

    /** Reused across meshing jobs, so a chunk costs no allocation. */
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

    /** Reused across meshing jobs, so a chunk costs no allocation. */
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
