package engine.strata.client.render.mesh;

import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockMaterial;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.client.render.MaterialRegistry;
import engine.helios.rendering.rendering.mesh.VertexLayout;

import java.util.HashMap;

// ===============================================================
// LodSectionMesher
// ===============================================================

/**
 * Greedy-meshes a coarse LOD section (a {@code 32³} volume of full-cube blocks
 * produced by {@link engine.strata.common.world.chunk.ChunkGenerator#generateLodSection})
 * into world-space geometry, ready to upload into the shared geometry arena and be
 * drawn by the ordinary occlusion path.
 *
 * <p>A level-{@code L} section's voxels each represent a {@code 2^L}-block cube, so
 * the emitted vertices are scaled by that step and offset to the section's world
 * origin &mdash; the whole point of LOD: far terrain rendered with a fraction of
 * the vertices. Coarse sections contain only opaque full cubes, so this uses the
 * same per-axis greedy run-merging the chunk mesher uses, without any of its
 * neighbour-culling machinery: faces on the section border are simply emitted
 * (a negligible overdraw at LOD range). Self-contained and used by a single LOD
 * worker thread, so it holds its own scratch and material cache with no locking.
 */
public final class LodSectionMesher {

    private static final int S = Chunk.SIZE;

    /**
     * How far, in this section's own voxels, the perimeter skirt hangs below the
     * surface. Adjacent LOD levels sample the terrain at different resolutions, so
     * their surface heights disagree at a shared border and the mismatched
     * tessellations leave see-through cracks; a downward curtain of this depth backs
     * those cracks with terrain-coloured geometry. Four voxels covers the height a
     * neighbour one level coarser (twice the voxel size) can realistically differ by;
     * it is buried inside the terrain everywhere the surfaces do line up.
     */
    private static final int SKIRT_DEPTH_VOXELS = 4;

    private final MaterialRegistry materials;
    private final short air = BlockRegistry.AIR.getNumericId();

    /** Per-cell face-material mask for one slice ({@code -1} = no face). */
    private final int[] mask = new int[S * S];

    /** Cache of the six per-face material indices per block id (worker-thread only). */
    private final HashMap<Short, int[]> faceMaterials = new HashMap<>();

    private final FloatArray verts = new FloatArray(1 << 14);
    private final IntArray indices = new IntArray(1 << 13);

    public LodSectionMesher(MaterialRegistry materials) {
        this.materials = materials;
    }

    // ===============================================================
    // Meshing
    // ===============================================================

    /**
     * The world-space result of meshing a coarse section, or {@code null} when the
     * section produced no geometry.
     *
     * @param vertices    interleaved vertex floats in {@link VertexLayout} order.
     * @param indices     triangle indices.
     * @param vertexCount number of vertices.
     * @param bounds      world-space {@code [minX,minY,minZ,maxX,maxY,maxZ]} extent.
     */
    public record Result(float[] vertices, int[] indices, int vertexCount, float[] bounds) {
    }

    /**
     * Greedy-meshes a coarse section into world space.
     *
     * @param blocks  the {@code 32³} block ids, indexed {@code (y*32 + z)*32 + x}.
     * @param level   the LOD level (voxel step is {@code 2^level} blocks).
     * @param originX section world-space minimum X, in blocks.
     * @param originY section world-space minimum Y, in blocks.
     * @param originZ section world-space minimum Z, in blocks.
     * @return the world-space mesh, or {@code null} if nothing was emitted.
     */
    public Result mesh(short[] blocks, int level, int originX, int originY, int originZ) {
        verts.clear();
        indices.clear();
        int step = 1 << level;

        for (int axis = 0; axis < 3; axis++) {
            meshAxis(blocks, axis, +1, step, originX, originY, originZ);
            meshAxis(blocks, axis, -1, step, originX, originY, originZ);
        }
        emitSkirts(blocks, step, originX, originY, originZ);

        int vertexCount = verts.size() / VertexLayout.FLOATS_PER_VERTEX;
        if (vertexCount == 0) {
            return null;
        }
        float[] va = verts.toArray();
        float[] bounds = computeBounds(va, vertexCount);
        return new Result(va, indices.toArray(), vertexCount, bounds);
    }

    // ===============================================================
    // Greedy per-axis
    // ===============================================================

    private void meshAxis(short[] blocks, int axis, int sign, int step,
                          int originX, int originY, int originZ) {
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

        for (int layer = 0; layer < S; layer++) {
            for (int b = 0; b < S; b++) {
                for (int a = 0; a < S; a++) {
                    int vx = comp(0, axis, aAxis, bAxis, layer, a, b);
                    int vy = comp(1, axis, aAxis, bAxis, layer, a, b);
                    int vz = comp(2, axis, aAxis, bAxis, layer, a, b);
                    int m = -1;
                    short id = blockAt(blocks, vx, vy, vz);
                    if (id != air) {
                        // Visible if the neighbour toward the face is air or off the
                        // section (border faces are drawn).
                        if (blockAt(blocks, vx + nx, vy + ny, vz + nz) == air) {
                            m = faceFor(id, faceOrdinal);
                        }
                    }
                    mask[a + b * S] = m;
                }
            }
            emitSlice(layer, axis, aAxis, bAxis, sign, nx, ny, nz, flipV,
                    step, originX, originY, originZ);
        }
    }

    private void emitSlice(int layer, int axis, int aAxis, int bAxis, int sign,
                           int nx, int ny, int nz, boolean flipV,
                           int step, int originX, int originY, int originZ) {
        float planePos = sign > 0 ? layer + 1 : layer;
        for (int b0 = 0; b0 < S; b0++) {
            for (int a0 = 0; a0 < S; a0++) {
                int m = mask[a0 + b0 * S];
                if (m < 0) {
                    continue;
                }
                int w = 1;
                while (a0 + w < S && mask[(a0 + w) + b0 * S] == m) {
                    w++;
                }
                int h = 1;
                boolean grow = true;
                while (b0 + h < S && grow) {
                    for (int aa = 0; aa < w; aa++) {
                        if (mask[(a0 + aa) + (b0 + h) * S] != m) {
                            grow = false;
                            break;
                        }
                    }
                    if (grow) {
                        h++;
                    }
                }
                for (int bb = 0; bb < h; bb++) {
                    for (int aa = 0; aa < w; aa++) {
                        mask[(a0 + aa) + (b0 + bb) * S] = -1;
                    }
                }
                emitQuad(a0, b0, w, h, planePos, axis, aAxis, bAxis, nx, ny, nz, m, flipV,
                        step, originX, originY, originZ);
            }
        }
    }

    private void emitQuad(int a0, int b0, int w, int h, float planePos,
                          int axis, int aAxis, int bAxis, int nx, int ny, int nz,
                          int matIdx, boolean flipV,
                          int step, int originX, int originY, int originZ) {
        int base = verts.size() / VertexLayout.FLOATS_PER_VERTEX;
        int[] ca = {a0, a0 + w, a0 + w, a0};
        int[] cb = {b0, b0, b0 + h, b0 + h};
        float[] cu = {0, w, w, 0};
        float[] cv = flipV ? new float[]{h, h, 0, 0} : new float[]{0, 0, h, h};

        for (int i = 0; i < 4; i++) {
            // Voxel-grid coords -> world blocks: coord * step + section origin.
            float px = originX + coordF(0, axis, aAxis, bAxis, planePos, ca[i], cb[i]) * step;
            float py = originY + coordF(1, axis, aAxis, bAxis, planePos, ca[i], cb[i]) * step;
            float pz = originZ + coordF(2, axis, aAxis, bAxis, planePos, ca[i], cb[i]) * step;
            pushVertex(px, py, pz, nx, ny, nz, cu[i], cv[i], matIdx);
        }
        indices.add(base);     indices.add(base + 1); indices.add(base + 2);
        indices.add(base);     indices.add(base + 2); indices.add(base + 3);
    }

    // ===============================================================
    // Perimeter skirts
    // ===============================================================

    /**
     * Emits a downward skirt along the four vertical borders of the section. For
     * each border column the topmost solid voxel's exposed side face is extended
     * down by {@link #SKIRT_DEPTH_VOXELS} voxels, so a coarser or finer neighbour
     * whose surface sits lower cannot open a see-through crack at the boundary. The
     * skirt reuses the surface block's own side material, so where it does show it
     * reads as terrain, and it is hidden inside solid ground everywhere the
     * neighbouring surfaces line up. Back-face culling is disabled for this geometry,
     * so the quads need no particular winding.
     */
    private void emitSkirts(short[] blocks, int step, int originX, int originY, int originZ) {
        float drop = (float) SKIRT_DEPTH_VOXELS * step;
        for (int c = 0; c < S; c++) {
            // WEST (x = 0, -X) and EAST (x = S-1, +X): columns run along z.
            skirtColumn(blocks, 0, c, -1, 0, 0, 4, step, originX, originY, originZ, drop);
            skirtColumn(blocks, S - 1, c, 1, 0, 0, 5, step, originX, originY, originZ, drop);
            // NORTH (z = 0, -Z) and SOUTH (z = S-1, +Z): columns run along x.
            skirtColumn(blocks, c, 0, 0, 0, -1, 2, step, originX, originY, originZ, drop);
            skirtColumn(blocks, c, S - 1, 0, 0, 1, 3, step, originX, originY, originZ, drop);
        }
    }

    /**
     * Emits one border column's skirt quad. {@code x} and {@code z} are the voxel
     * coordinates of the column; one of them is pinned to a border. The normal and
     * face ordinal select the outward side and its material.
     */
    private void skirtColumn(short[] blocks, int x, int z, int nx, int ny, int nz,
                             int faceOrdinal, int step, int originX, int originY, int originZ,
                             float drop) {
        int yTop = topSolid(blocks, x, z);
        if (yTop < 0) {
            return;
        }
        int mat = faceFor(blockAt(blocks, x, yTop, z), faceOrdinal);
        // The border plane sits on the outer face of the pinned voxel.
        float planeX = originX + (nx > 0 ? x + 1 : x) * step;
        float planeZ = originZ + (nz > 0 ? z + 1 : z) * step;
        float top = originY + (yTop + 1) * step;
        float bot = top - drop;

        float x0;
        float z0;
        float x1;
        float z1;
        if (nx != 0) {                 // WEST/EAST: quad spans one voxel along z.
            x0 = planeX; x1 = planeX;
            z0 = originZ + z * step; z1 = originZ + (z + 1) * step;
        } else {                       // NORTH/SOUTH: quad spans one voxel along x.
            z0 = planeZ; z1 = planeZ;
            x0 = originX + x * step; x1 = originX + (x + 1) * step;
        }

        int base = verts.size() / VertexLayout.FLOATS_PER_VERTEX;
        pushVertex(x0, bot, z0, nx, ny, nz, 0, 0, mat);
        pushVertex(x1, bot, z1, nx, ny, nz, 1, 0, mat);
        pushVertex(x1, top, z1, nx, ny, nz, 1, SKIRT_DEPTH_VOXELS, mat);
        pushVertex(x0, top, z0, nx, ny, nz, 0, SKIRT_DEPTH_VOXELS, mat);
        indices.add(base);     indices.add(base + 1); indices.add(base + 2);
        indices.add(base);     indices.add(base + 2); indices.add(base + 3);
    }

    /** @return the highest solid voxel Y in the column at {@code (x, z)}, or {@code -1} if none. */
    private int topSolid(short[] blocks, int x, int z) {
        for (int y = S - 1; y >= 0; y--) {
            if (blockAt(blocks, x, y, z) != air) {
                return y;
            }
        }
        return -1;
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private short blockAt(short[] blocks, int x, int y, int z) {
        if (x < 0 || x >= S || y < 0 || y >= S || z < 0 || z >= S) {
            return air;
        }
        return blocks[(y * S + z) * S + x];
    }

    private int faceFor(short id, int faceOrdinal) {
        int[] cached = faceMaterials.get(id);
        if (cached == null) {
            cached = new int[6];
            Block block = BlockRegistry.getByNumericId(id);
            BlockMaterial bm = block.getMaterial();
            for (int f = 0; f < 6; f++) {
                cached[f] = bm != null && bm.face(f) != null ? materials.indexOf(bm.face(f)) : 0;
            }
            faceMaterials.put(id, cached);
        }
        return cached[faceOrdinal];
    }

    private void pushVertex(float x, float y, float z, int nx, int ny, int nz,
                            float u, float v, int matIdx) {
        verts.add(x); verts.add(y); verts.add(z);
        verts.add(nx); verts.add(ny); verts.add(nz);
        verts.add(u); verts.add(v);
        verts.add((float) matIdx);
    }

    private static int comp(int target, int axis, int aAxis, int bAxis, int layer, int a, int b) {
        if (target == axis) return layer;
        if (target == aAxis) return a;
        return b;
    }

    private static float coordF(int target, int axis, int aAxis, int bAxis,
                                float planePos, int a, int b) {
        if (target == axis) return planePos;
        if (target == aAxis) return a;
        return b;
    }

    private static int faceOrdinal(int axis, int sign) {
        if (axis == 1) return sign > 0 ? 0 : 1; // UP / DOWN
        if (axis == 2) return sign > 0 ? 3 : 2; // SOUTH(+z) / NORTH(-z)
        return sign > 0 ? 5 : 4;                // EAST(+x) / WEST(-x)
    }

    private static float[] computeBounds(float[] verts, int vertexCount) {
        int stride = VertexLayout.FLOATS_PER_VERTEX;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int v = 0; v < vertexCount; v++) {
            int base = v * stride;
            float x = verts[base], y = verts[base + 1], z = verts[base + 2];
            if (x < minX) minX = x; if (y < minY) minY = y; if (z < minZ) minZ = z;
            if (x > maxX) maxX = x; if (y > maxY) maxY = y; if (z > maxZ) maxZ = z;
        }
        return new float[]{minX, minY, minZ, maxX, maxY, maxZ};
    }

    // ===============================================================
    // Growable primitive arrays
    // ===============================================================

    private static final class FloatArray {
        private float[] arr;
        private int size;
        FloatArray(int cap) { arr = new float[cap]; }
        void clear() { size = 0; }
        void add(float v) { if (size == arr.length) arr = java.util.Arrays.copyOf(arr, arr.length * 2); arr[size++] = v; }
        int size() { return size; }
        float[] toArray() { return java.util.Arrays.copyOf(arr, size); }
    }

    private static final class IntArray {
        private int[] arr;
        private int size;
        IntArray(int cap) { arr = new int[cap]; }
        void clear() { size = 0; }
        void add(int v) { if (size == arr.length) arr = java.util.Arrays.copyOf(arr, arr.length * 2); arr[size++] = v; }
        int[] toArray() { return java.util.Arrays.copyOf(arr, size); }
    }
}
