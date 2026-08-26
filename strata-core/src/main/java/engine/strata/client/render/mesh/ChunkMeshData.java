package engine.strata.client.render.mesh;

import engine.strata.common.world.chunk.ChunkPos;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.mesh.VertexLayout;

// ===============================================================
// ChunkMeshData
// ===============================================================

/**
 * The CPU-side result of meshing one chunk: interleaved vertex floats and a
 * triangle index array, produced entirely off the render thread.
 *
 * <p>The meshing worker owns no GPU resources, so this record carries plain
 * arrays. The render thread converts it to a Helios {@link MeshData} via
 * {@link #toMeshData()} and uploads it, keeping every Vulkan call on the thread
 * that owns the device. An empty result (no visible faces) is represented by a
 * zero {@link #vertexCount()} and is never uploaded.
 *
 * @param pos         the chunk this mesh belongs to.
 * @param vertices    interleaved vertex floats in {@link VertexLayout} order.
 * @param indices     triangle indices into the vertex array.
 * @param vertexCount number of vertices.
 * @param indexCount  number of indices.
 */
public record ChunkMeshData(ChunkPos pos, float[] vertices, int[] indices,
                            int vertexCount, int indexCount) {

    /** @return {@code true} if this mesh has no geometry and should be skipped. */
    public boolean isEmpty() {
        return vertexCount == 0 || indexCount == 0;
    }

    /**
     * Computes the tight chunk-local bounding box of this mesh's vertices into
     * {@code out} as {@code [minX, minY, minZ, maxX, maxY, maxZ]}. Because the
     * mesher only emits vertices for exposed faces, this box is usually far smaller
     * than the full chunk cube (a thin shell for surface terrain), which lets GPU
     * occlusion cull it far more aggressively while remaining conservative &mdash;
     * the box still contains every rendered vertex, so nothing visible is dropped.
     *
     * <p>Only meaningful when {@link #isEmpty()} is false.
     *
     * @param out a six-element array to receive the local bounds.
     */
    public void computeLocalBounds(float[] out) {
        int stride = VertexLayout.FLOATS_PER_VERTEX;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int v = 0; v < vertexCount; v++) {
            int base = v * stride;
            float x = vertices[base];
            float y = vertices[base + 1];
            float z = vertices[base + 2];
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        out[0] = minX; out[1] = minY; out[2] = minZ;
        out[3] = maxX; out[4] = maxY; out[5] = maxZ;
    }

    /**
     * Converts this CPU mesh into a native-buffer Helios {@link MeshData} ready
     * for upload. Must be called on the render thread.
     *
     * @return an uploadable mesh payload.
     */
    public MeshData toMeshData() {
        return build(vertices);
    }

    /**
     * Converts this CPU mesh into a {@link MeshData} with the chunk's world origin
     * baked into every vertex position, for the shared-arena indirect path.
     *
     * <p>The mesher emits chunk-local positions and the old per-chunk draw applied
     * a per-chunk model translation; the arena path instead draws every chunk with
     * one shared identity model, so the world offset must live in the vertices.
     * The remaining vertex attributes (normal, tangent, UV, colour) are copied
     * unchanged.
     *
     * @param originX world-space X of the chunk's local origin.
     * @param originY world-space Y of the chunk's local origin.
     * @param originZ world-space Z of the chunk's local origin.
     * @return an uploadable, world-space mesh payload.
     */
    public MeshData toWorldMeshData(float originX, float originY, float originZ) {
        float[] world = vertices.clone();
        int stride = VertexLayout.FLOATS_PER_VERTEX;
        for (int v = 0; v < vertexCount; v++) {
            int base = v * stride;
            world[base]     += originX;
            world[base + 1] += originY;
            world[base + 2] += originZ;
        }
        return build(world);
    }

    private MeshData build(float[] verts) {
        ByteBuffer vertexBytes = ByteBuffer
                .allocateDirect(vertexCount * VertexLayout.STRIDE_BYTES)
                .order(ByteOrder.nativeOrder());
        vertexBytes.asFloatBuffer().put(verts, 0, vertexCount * VertexLayout.FLOATS_PER_VERTEX);

        ByteBuffer indexBytes = ByteBuffer
                .allocateDirect(indexCount * Integer.BYTES)
                .order(ByteOrder.nativeOrder());
        indexBytes.asIntBuffer().put(indices, 0, indexCount);

        return new MeshData(vertexBytes, indexBytes, vertexCount, indexCount);
    }
}
