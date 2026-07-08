package engine.strata.core.world.mesh;

import engine.strata.core.world.chunk.ChunkPos;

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
     * Converts this CPU mesh into a native-buffer Helios {@link MeshData} ready
     * for upload. Must be called on the render thread.
     *
     * @return an uploadable mesh payload.
     */
    public MeshData toMeshData() {
        ByteBuffer vertexBytes = ByteBuffer
                .allocateDirect(vertexCount * VertexLayout.STRIDE_BYTES)
                .order(ByteOrder.nativeOrder());
        vertexBytes.asFloatBuffer().put(vertices, 0, vertexCount * VertexLayout.FLOATS_PER_VERTEX);

        ByteBuffer indexBytes = ByteBuffer
                .allocateDirect(indexCount * Integer.BYTES)
                .order(ByteOrder.nativeOrder());
        indexBytes.asIntBuffer().put(indices, 0, indexCount);

        return new MeshData(vertexBytes, indexBytes, vertexCount, indexCount);
    }
}
