package engine.helios.rendering.backend.vulkan;

// ===============================================================
// OcclusionContext
// ===============================================================

/**
 * The set of occlusion-culling objects the geometry recorder needs, bundled so
 * the two-phase path can be threaded through {@link DeferredPasses} as a single
 * parameter.
 *
 * <p>When {@link #enabled()} is false, or when the pipelines/resources are absent,
 * the recorder falls back to the direct single indirect draw. This is the switch
 * that lets GPU occlusion be turned off at runtime if a device misbehaves.
 *
 * @param pipelines the occlusion compute pipelines, or {@code null} if unbuilt.
 * @param resources the occlusion buffers and descriptor sets, or {@code null}.
 * @param hiZ       the current Hi-Z pyramid, or {@code null}.
 * @param enabled   whether GPU occlusion culling is active this frame.
 */
record OcclusionContext(OcclusionPipelines pipelines,
                        OcclusionResources resources,
                        HiZPyramid hiZ,
                        boolean enabled) {

    /**
     * @return {@code true} when every object required to record the occlusion path
     *         is present and occlusion is enabled.
     */
    boolean isActive() {
        return enabled && pipelines != null && resources != null && hiZ != null;
    }
}
