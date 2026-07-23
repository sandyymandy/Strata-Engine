package engine.helios.rendering.rendering.mesh;

// ===============================================================
// ArenaMesh
// ===============================================================

/**
 * An opaque handle to geometry that has been uploaded into Helios's shared chunk
 * geometry arena rather than into its own vertex/index buffers.
 *
 * <p>Where a {@link GpuMesh} owns a standalone pair of buffers and is drawn with
 * its own bind + draw, an {@code ArenaMesh} is just a sub-range inside one large
 * arena buffer shared by every chunk. It carries only the parameters needed to
 * emit an indexed indirect draw command against that shared buffer:
 * {@link #indexCount()} indices starting at {@link #firstIndex()}, with indices
 * rebased by {@link #vertexOffset()}. This is what lets the entire visible chunk
 * set render with a single multi-draw call instead of one draw per chunk.
 *
 * <p>Geometry submitted this way must be indexed and its vertex positions are
 * expected to be in world space (the arena path uses one shared, identity model
 * transform), so no per-chunk model matrix is pushed.
 */
public interface ArenaMesh {

    /** @return the number of indices to draw. */
    int indexCount();

    /** @return the first index into the shared arena index buffer. */
    int firstIndex();

    /** @return the value added to every index (the base vertex in the shared arena vertex buffer). */
    int vertexOffset();

    /** @return {@code true} until {@link #dispose()} has released the arena slot. */
    boolean isAlive();

    /**
     * Releases this mesh's arena slots back to the allocator. Must be deferred
     * past any in-flight frame that could still reference the geometry (the same
     * discipline as {@link GpuMesh#dispose()}).
     */
    void dispose();
}
