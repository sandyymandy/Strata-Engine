package engine.helios.rendering.backend;

// ===============================================================
// RenderSurface
// ===============================================================

/**
 * Opaque handle to the presentable surface Helios renders into.
 *
 * <p>This contract hides the underlying windowing library. Strata Core interacts
 * with the surface only in API-agnostic terms &mdash; framebuffer dimensions,
 * resize signalling, and lifecycle &mdash; while the concrete implementation
 * ({@code GlfwVulkanSurface}, etc.) owns the native handles and the raw
 * {@code VkSurfaceKHR}.
 *
 * <p>The {@code long}-typed native accessors are consumed exclusively inside the
 * Helios Vulkan backend; no direct Vulkan or GLFW call is ever made against them
 * from outside Helios.
 */
public interface RenderSurface {

    /**
     * @return the framebuffer width in pixels (may differ from window size on HiDPI).
     */
    int framebufferWidth();

    /**
     * @return the framebuffer height in pixels.
     */
    int framebufferHeight();

    double getMouseX();

    double getMouseY();

    /**
     * Polls and clears the pending-resize flag.
     *
     * @return {@code true} if the framebuffer size changed since the last poll,
     *         signalling that the swapchain must be recreated.
     */
    boolean pollResized();

    /**
     * @return {@code true} once the surface has been asked to close.
     */
    boolean shouldClose();

    /**
     * Pumps the platform event queue for this surface.
     */
    void pollEvents();

    /**
     * Brings this surface to the front and gives it input focus.
     *
     * <p>Call this once the engine is fully initialized and about to start its
     * frame loop, not at window creation: a window that is shown but whose event
     * queue is not yet being pumped is not a window the platform will reliably hand
     * the foreground to.
     */
    void focus();

    /**
     * Blocks until the surface has a non-zero framebuffer area again. Used to
     * park the render loop while the window is minimized rather than spinning on
     * zero-extent swapchain recreation.
     */
    void awaitRestored();

    /**
     * @return the native window handle (GLFW window pointer, or {@code 0} when headless).
     */
    long nativeWindowHandle();

    /**
     * @return the raw {@code VkSurfaceKHR} handle, or {@code 0} if not yet created.
     */
    long vulkanSurfaceHandle();

    /**
     * Binds the raw {@code VkSurfaceKHR} produced by the Vulkan backend. Called
     * exactly once during backend initialization.
     *
     * @param handle the created {@code VkSurfaceKHR}.
     */
    void bindVulkanSurface(long handle);

    /**
     * Destroys native window resources. Idempotent.
     */
    void destroy();
}
