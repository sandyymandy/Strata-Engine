package engine.helios.backend;

// ===============================================================
// GraphicsApi
// ===============================================================

/**
 * Selects which windowing/surface provider drives the Vulkan device.
 *
 * <p>Helios always renders through Vulkan; this enum only decides how the
 * presentable {@link RenderSurface} is created. Both variants funnel into the
 * same {@link RenderBackend} &mdash; the device, swapchain, and deferred pipeline
 * are identical, only the source of the {@code VkSurfaceKHR} differs.
 */
public enum GraphicsApi {

    /**
     * Drive Vulkan via an LWJGL-managed Vulkan surface. Reserved for embedding
     * scenarios where the host already owns a Vulkan-capable surface provider.
     */
    LWJGL_VULKAN,

    /**
     * Drive Vulkan via a GLFW-created window surface. The standard windowed
     * client path used by {@link engine.helios.backend.glfw.GlfwVulkanSurface}.
     */
    GLFW_VULKAN
}
