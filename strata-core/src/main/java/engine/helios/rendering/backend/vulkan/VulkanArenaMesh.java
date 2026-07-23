package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.mesh.ArenaMesh;

// ===============================================================
// VulkanArenaMesh
// ===============================================================

/**
 * The Vulkan-backed {@link ArenaMesh}: a sub-range inside the shared
 * {@link GeometryArena} identified by its vertex- and index-element start
 * addresses. Disposal returns both ranges to the arena's allocators.
 *
 * <p>Addresses are stored as {@code long} but exposed as {@code int} through the
 * {@link ArenaMesh} draw parameters; arena capacities are chosen so element
 * addresses stay within the signed 32-bit range that a
 * {@code VkDrawIndexedIndirectCommand} uses. Package-scoped to the backend.
 */
final class VulkanArenaMesh implements ArenaMesh {

    private final GeometryArena arena;
    private final long vertexAddr;
    private final long indexAddr;
    private final int vertexCount;
    private final int indexCount;
    private boolean alive = true;

    VulkanArenaMesh(GeometryArena arena, long vertexAddr, long indexAddr,
                    int vertexCount, int indexCount) {
        this.arena = arena;
        this.vertexAddr = vertexAddr;
        this.indexAddr = indexAddr;
        this.vertexCount = vertexCount;
        this.indexCount = indexCount;
    }

    // ===============================================================
    // ArenaMesh Contract
    // ===============================================================

    @Override
    public int indexCount() {
        return indexCount;
    }

    @Override
    public int firstIndex() {
        return (int) indexAddr;
    }

    @Override
    public int vertexOffset() {
        return (int) vertexAddr;
    }

    @Override
    public boolean isAlive() {
        return alive;
    }

    @Override
    public void dispose() {
        if (!alive) {
            return;
        }
        arena.free(this);
        alive = false;
    }

    // ===============================================================
    // Backend Access
    // ===============================================================

    long vertexAddr() {
        return vertexAddr;
    }

    long indexAddr() {
        return indexAddr;
    }

    int vertexCount() {
        return vertexCount;
    }
}
