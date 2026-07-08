package engine.helios.rendering.rendering.mesh;

// ===============================================================
// GpuMesh
// ===============================================================

/**
 * Opaque handle to mesh geometry that has been uploaded to device-local GPU
 * memory.
 *
 * <p>Strata Core obtains one of these from the render engine after uploading a
 * {@link MeshData}, then references it in draw submissions. The interface hides
 * the backing {@code VkBuffer} handles and memory allocations entirely; the only
 * observable state is whether the mesh is still live and how large it is.
 *
 * <p>Meshes are explicitly disposed by their owner. Disposal is idempotent and
 * frees all device memory associated with the mesh.
 */
public interface GpuMesh {

    /**
     * @return the number of vertices in this mesh.
     */
    int vertexCount();

    /**
     * @return the number of indices, or {@code 0} for a non-indexed mesh.
     */
    int indexCount();

    /**
     * @return {@code true} if this mesh is drawn with an index buffer.
     */
    boolean isIndexed();

    /**
     * @return {@code true} if the mesh's GPU resources are still allocated.
     */
    boolean isAlive();

    /**
     * Frees all GPU resources held by this mesh. Idempotent; safe to call from
     * the render thread only.
     */
    void dispose();
}
