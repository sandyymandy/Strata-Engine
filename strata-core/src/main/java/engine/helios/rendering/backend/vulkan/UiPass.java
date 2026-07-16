package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.frame.UiDrawData;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// UiPass
// ===============================================================

/**
 * Records the screen-space UI overlay directly onto the swapchain image inside
 * the present pass. This is a fully orthographic pass: vertices are pixel-space
 * and mapped to clip space in {@code ui.vert} with no camera transform, so the
 * geometry is always finite and on-screen — it cannot produce the degenerate /
 * NaN triangles that a perspective-pipeline text hack did.
 *
 * <h3>Buffering</h3>
 * <p>Per frame-in-flight, UI vertices live in a persistently-mapped host-visible
 * {@link VulkanBuffer}. Writing a frame's geometry is a direct {@code memcpy}
 * into mapped memory — there is no staging buffer and no queue transfer, which
 * removes the device-lost hazard that per-frame device-local mesh uploads have.
 *
 * <h3>Descriptors</h3>
 * <p>The fragment shader samples the shared bindless texture array (set 0). The
 * per-batch texture index and the screen size are supplied through a 12-byte
 * push constant, so switching textures never rebuilds a descriptor set.
 */
final class UiPass {

    private static final HeliosLog LOG = HeliosLog.of("UiPass");

    /** Capacity per frame buffer, in vertices (16384 × 32 B = 512 KB). */
    private static final int MAX_VERTICES = 16384;
    private static final int VERTEX_BYTES = DeferredPipelines.UI_STRIDE_BYTES;

    private final VulkanBuffer[] vertexBuffers;

    UiPass(VulkanDevice device, int framesInFlight) {
        this.vertexBuffers = new VulkanBuffer[framesInFlight];
        long size = (long) MAX_VERTICES * VERTEX_BYTES;
        for (int i = 0; i < framesInFlight; i++) {
            vertexBuffers[i] = new VulkanBuffer(device, size, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        }
        LOG.status("Init", "UI pass ready ({} frames, {} verts each)", framesInFlight, MAX_VERTICES);
    }

    /**
     * Records the UI draws for this frame. Must be called with an open dynamic
     * rendering scope whose colour attachment is the swapchain image (i.e. from
     * inside the present pass, after the fullscreen present draw).
     *
     * @param cmd          the frame command buffer (present pass open).
     * @param frameIndex   frame-in-flight index selecting the vertex buffer.
     * @param ui           the UI geometry for this frame.
     * @param pipelines    the deferred pipelines (owns the UI pipeline + layout).
     * @param bindlessSet  the bindless texture descriptor set (set 0).
     * @param width        framebuffer width in pixels.
     * @param height       framebuffer height in pixels.
     */
    void record(VkCommandBuffer cmd, int frameIndex, UiDrawData ui,
                DeferredPipelines pipelines, long bindlessSet,
                int width, int height) {
        if (ui == null || ui.isEmpty()) return;

        int vertexCount = ui.vertexCount();
        if (vertexCount > MAX_VERTICES) {
            LOG.status("Clamp", "UI vertex count {} exceeds cap {}; clamping",
                    vertexCount, MAX_VERTICES);
            vertexCount = MAX_VERTICES;
        }

        // Upload vertices into the persistently-mapped host buffer (no transfer).
        VulkanBuffer vbuf = vertexBuffers[frameIndex];
        ByteBuffer mapped = vbuf.mapped();
        mapped.clear();
        java.nio.FloatBuffer floats = mapped.asFloatBuffer();
        float[] src = ui.vertices();
        int count = Math.min(ui.floatCount(), vertexCount * UiDrawData.FLOATS_PER_VERTEX);
        floats.put(src, 0, count);

        try (MemoryStack stack = stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.uiPipeline());
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    pipelines.uiPipelineLayout(), 0, stack.longs(bindlessSet), null);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(vbuf.handle()), stack.longs(0L));

            for (UiDrawData.Batch b : ui.batches()) {
                int first = b.firstVertex();
                int drawCount = b.vertexCount();
                if (first + drawCount > vertexCount) {
                    drawCount = Math.max(0, vertexCount - first);
                }
                if (drawCount <= 0) continue;

                // Push: screenSize (vec2) + textureIndex (int) = 12 bytes.
                ByteBuffer push = stack.malloc(12);
                push.putFloat(0, (float) width);
                push.putFloat(4, (float) height);
                push.putInt(8, b.textureIndex());
                vkCmdPushConstants(cmd, pipelines.uiPipelineLayout(),
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, push);

                vkCmdDraw(cmd, drawCount, 1, first, 0);
            }
        }
    }

    void destroy() {
        for (VulkanBuffer b : vertexBuffers) {
            if (b != null) b.destroy();
        }
    }
}
