package engine.helios.rendering.backend.vulkan;

// ===============================================================
// LodContext
// ===============================================================

/**
 * Bundles the LOD node-traversal GPU objects the frame recorder needs, mirroring
 * {@link OcclusionContext}. When {@link #isActive()} the geometry pass records the
 * traversal and draws its render list from the shared arena instead of the direct
 * or occlusion chunk draw; otherwise LOD is skipped and nothing changes.
 * Package-scoped to the Vulkan backend.
 */
final class LodContext {

    private final NodeTraversalPipelines pipelines;
    private final NodeTraversalResources resources;
    private final HiZPyramid hiZ;
    private final boolean enabled;

    LodContext(NodeTraversalPipelines pipelines, NodeTraversalResources resources,
               HiZPyramid hiZ, boolean enabled) {
        this.pipelines = pipelines;
        this.resources = resources;
        this.hiZ = hiZ;
        this.enabled = enabled;
    }

    boolean isActive() {
        return enabled && pipelines != null && resources != null;
    }

    NodeTraversalPipelines pipelines() {
        return pipelines;
    }

    NodeTraversalResources resources() {
        return resources;
    }

    HiZPyramid hiZ() {
        return hiZ;
    }
}
