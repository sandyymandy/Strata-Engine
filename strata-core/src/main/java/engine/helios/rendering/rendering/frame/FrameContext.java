package engine.helios.rendering.rendering.frame;

import engine.helios.rendering.rendering.light.SceneLighting;
import engine.strata.core.client.frontend.render.Camera;

// ===============================================================
// FrameContext
// ===============================================================

/**
 * Opaque, per-frame handle threaded through the render passes.
 *
 * <p>A {@code FrameContext} is produced by the render engine when a frame's
 * swapchain image has been acquired and its command buffer opened. It carries
 * the API-agnostic frame inputs (camera, lighting, timing) plus an internal
 * command-buffer handle that only Helios' Vulkan passes read.
 *
 * <p>Strata Core never constructs one of these; it receives one inside a
 * geometry-submission callback and uses it purely to submit renderables. This
 * keeps the raw Vulkan command buffer entirely inside Helios.
 *
 * @param frameIndex     the frame-in-flight slot index.
 * @param imageIndex     the acquired swapchain image index.
 * @param commandBuffer  the raw {@code VkCommandBuffer} handle (Helios-internal use only).
 * @param camera         the camera view for this frame.
 * @param lighting       the scene lighting for this frame.
 * @param deltaSeconds   wall-clock time since the previous frame, in seconds.
 * @param partialTicks   interpolation factor between fixed game ticks, in {@code [0,1]}.
 */
public record FrameContext(
        int frameIndex,
        int imageIndex,
        long commandBuffer,
        Camera camera,
        SceneLighting lighting,
        float deltaSeconds,
        float partialTicks
) {
}
