package engine.helios.rendering.rendering.mesh;

import java.nio.ByteBuffer;

// ===============================================================
// MeshData
// ===============================================================

/**
 * Immutable CPU-side geometry payload handed to Helios for GPU upload.
 *
 * <p>Strata Core builds vertex and index buffers using {@link VertexLayout}'s
 * interleaved format and wraps them here. Helios then uploads the data into
 * device-local buffers via {@code GpuMesh}. The buffers are treated as opaque
 * bytes so the exact CPU construction path (Tessellator, model baker, chunk
 * mesher) is irrelevant to the render engine.
 *
 * <p>The wrapped buffers must be positioned at 0 and limited to the valid data
 * range before construction; Helios reads them without rewinding.
 *
 * @param vertices    interleaved vertex data matching {@link VertexLayout}.
 * @param indices     32-bit index data, or {@code null} for non-indexed draws.
 * @param vertexCount number of vertices in {@code vertices}.
 * @param indexCount  number of indices in {@code indices} (0 if non-indexed).
 */
public record MeshData(
        ByteBuffer vertices,
        ByteBuffer indices,
        int vertexCount,
        int indexCount
) {

    /**
     * Validates buffer/count consistency on construction, failing fast on any
     * mismatch rather than corrupting a GPU upload later.
     */
    public MeshData {
        if (vertices == null) {
            throw new IllegalArgumentException("MeshData vertices buffer must not be null");
        }
        if (vertexCount <= 0) {
            throw new IllegalArgumentException("MeshData requires a positive vertex count");
        }
        int expectedVertexBytes = vertexCount * VertexLayout.STRIDE_BYTES;
        if (vertices.remaining() < expectedVertexBytes) {
            throw new IllegalArgumentException(
                    "MeshData vertex buffer holds " + vertices.remaining()
                            + " bytes but " + expectedVertexBytes + " are required for "
                            + vertexCount + " vertices");
        }
        if (indexCount > 0 && indices == null) {
            throw new IllegalArgumentException(
                    "MeshData declares " + indexCount + " indices but index buffer is null");
        }
    }

    /**
     * @return {@code true} if this mesh is drawn with an index buffer.
     */
    public boolean isIndexed() {
        return indexCount > 0 && indices != null;
    }
}
