package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.mesh.ArenaMesh;

// ===============================================================
// VulkanArenaMesh
// ===============================================================

/**
 * The Vulkan-backed {@link ArenaMesh}: a sub-range inside the shared
 * {@link GeometryArena} identified by its vertex- and index-element start
 * addresses. Disposal returns both ranges to the arena's allocators and releases
 * the mesh's occlusion slot id.
 *
 * <p>Addresses are stored as {@code long} but exposed as {@code int} through the
 * {@link ArenaMesh} draw parameters; arena capacities are chosen so element
 * addresses stay within the signed 32-bit range that a
 * {@code VkDrawIndexedIndirectCommand} uses. The world-space bounding box and the
 * stable slot id are carried so the GPU occlusion pass can build a per-chunk draw
 * record without any CPU-side lookup. Package-scoped to the backend.
 */
final class VulkanArenaMesh implements ArenaMesh {

    private final GeometryArena arena;
    private final long vertexAddr;
    private final long indexAddr;
    private final int vertexCount;
    private final int indexCount;
    private final int slotId;

    private final float minX;
    private final float minY;
    private final float minZ;
    private final float maxX;
    private final float maxY;
    private final float maxZ;

    private boolean alive = true;

    VulkanArenaMesh(GeometryArena arena, long vertexAddr, long indexAddr,
                    int vertexCount, int indexCount, int slotId,
                    float minX, float minY, float minZ,
                    float maxX, float maxY, float maxZ) {
        this.arena = arena;
        this.vertexAddr = vertexAddr;
        this.indexAddr = indexAddr;
        this.vertexCount = vertexCount;
        this.indexCount = indexCount;
        this.slotId = slotId;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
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
    public int slotId() {
        return slotId;
    }

    @Override
    public void worldBounds(float[] out) {
        out[0] = minX;
        out[1] = minY;
        out[2] = minZ;
        out[3] = maxX;
        out[4] = maxY;
        out[5] = maxZ;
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
