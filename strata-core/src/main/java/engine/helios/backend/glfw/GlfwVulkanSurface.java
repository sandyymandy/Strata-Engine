package engine.helios.backend.glfw;

import engine.helios.backend.RenderSurface;
import engine.helios.rendering.RenderEngineConfig;
import engine.helios.util.HeliosLog;
import engine.helios.util.RenderInitException;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.glfwVulkanSupported;
import static org.lwjgl.system.MemoryUtil.NULL;

// ===============================================================
// GlfwVulkanSurface
// ===============================================================

/**
 * A GLFW-owned window that presents through a Vulkan surface.
 *
 * <p>This is one concrete {@link RenderSurface}. It creates a windowed GLFW
 * window with the client API hint disabled (Vulkan owns rendering, not GL),
 * tracks framebuffer resizes via a callback, and hands its window handle to the
 * Vulkan backend, which creates the actual {@code VkSurfaceKHR}. All GLFW calls
 * are confined to this class so the rest of the engine stays windowing-agnostic.
 *
 * <p>Per the fail-fast directive, any failure to initialize GLFW, find Vulkan
 * support, or create the window throws a {@link RenderInitException} with an
 * actionable message rather than returning a half-built surface.
 */
public final class GlfwVulkanSurface implements RenderSurface {

    private static final HeliosLog LOG = HeliosLog.of("Glfw");

    private final long window;
    private long vulkanSurface = 0L;

    private int framebufferWidth;
    private int framebufferHeight;
    private volatile boolean resized = false;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates the GLFW window and validates Vulkan support.
     *
     * @param config the engine configuration providing dimensions and title.
     * @throws RenderInitException if GLFW or Vulkan support is unavailable.
     */
    public GlfwVulkanSurface(RenderEngineConfig config) {
        if (!glfwInit()) {
            throw new RenderInitException(
                    "[Glfw] - Error - Unable to initialize GLFW; no display available?");
        }

        if (!glfwVulkanSupported()) {
            glfwTerminate();
            throw new RenderInitException(
                    "[Glfw] - Error - GLFW reports Vulkan is unsupported; "
                            + "install a Vulkan-capable driver/loader");
        }

        glfwDefaultWindowHints();
        /*
         * Vulkan owns presentation, so the window must be created with no GL
         * client API. GLFW would otherwise create a GL context we never use.
         */
        glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);

        this.window = glfwCreateWindow(
                config.width(),
                config.height(),
                config.title(),
                NULL,
                NULL);

        if (window == NULL) {
            glfwTerminate();
            throw new RenderInitException(
                    "[Glfw] - Error - Failed to create GLFW window ("
                            + config.width() + "x" + config.height() + ")");
        }

        queryFramebufferSize();

        glfwSetFramebufferSizeCallback(window, (win, width, height) -> {
            this.framebufferWidth = width;
            this.framebufferHeight = height;
            this.resized = true;
        });

        centerOnPrimaryMonitor(config);
        glfwShowWindow(window);

        LOG.status("Init", "Created GLFW Vulkan window {}x{} '{}'",
                framebufferWidth, framebufferHeight, config.title());
    }

    // ===============================================================
    // Surface Contract
    // ===============================================================

    @Override
    public int framebufferWidth() {
        return framebufferWidth;
    }

    @Override
    public int framebufferHeight() {
        return framebufferHeight;
    }

    @Override
    public boolean pollResized() {
        boolean was = resized;
        resized = false;
        return was;
    }

    @Override
    public boolean shouldClose() {
        return glfwWindowShouldClose(window);
    }

    @Override
    public void pollEvents() {
        glfwPollEvents();
    }

    @Override
    public void awaitRestored() {
        /*
         * When the window is minimized the framebuffer collapses to zero area,
         * which cannot back a swapchain. Park here (still pumping events) until
         * the window is restored, rather than spinning on failed recreation.
         */
        queryFramebufferSize();
        while (framebufferWidth == 0 || framebufferHeight == 0) {
            queryFramebufferSize();
            glfwWaitEvents();
        }
    }

    @Override
    public long nativeWindowHandle() {
        return window;
    }

    @Override
    public long vulkanSurfaceHandle() {
        return vulkanSurface;
    }

    @Override
    public void bindVulkanSurface(long handle) {
        if (handle == 0L) {
            throw new RenderInitException(
                    "[Glfw] - Error - Vulkan backend supplied a null VkSurfaceKHR");
        }
        this.vulkanSurface = handle;
    }

    @Override
    public void destroy() {
        if (window != NULL) {
            glfwDestroyWindow(window);
        }
        glfwTerminate();
        LOG.status("Shutdown", "Destroyed GLFW window and terminated GLFW");
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private void queryFramebufferSize() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            glfwGetFramebufferSize(window, w, h);
            this.framebufferWidth = w.get(0);
            this.framebufferHeight = h.get(0);
        }
    }

    private void centerOnPrimaryMonitor(RenderEngineConfig config) {
        long monitor = glfwGetPrimaryMonitor();
        if (monitor == NULL) {
            return;
        }
        GLFWVidMode mode = glfwGetVideoMode(monitor);
        if (mode == null) {
            return;
        }
        int x = (mode.width() - config.width()) / 2;
        int y = (mode.height() - config.height()) / 2;
        glfwSetWindowPos(window, Math.max(0, x), Math.max(0, y));
    }
}
