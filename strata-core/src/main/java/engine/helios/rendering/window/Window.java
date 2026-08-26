package engine.helios.rendering.window;

import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.rendering.RenderEngineConfig;
import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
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
public final class Window implements RenderSurface {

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
    public Window(RenderEngineConfig config) {
        if (!glfwInit()) {
            throw new RenderInitException(
                    "Unable to initialize GLFW; no display available?");
        }

        if (!glfwVulkanSupported()) {
            glfwTerminate();
            throw new RenderInitException(
                    "GLFW reports Vulkan is unsupported; "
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
        /*
         * The window is created hidden and shown once it is positioned, so ask GLFW
         * to focus it at that point rather than leaving it behind whatever launched
         * the engine.
         */
        glfwWindowHint(GLFW_FOCUS_ON_SHOW, GLFW_TRUE);
        glfwWindowHint(GLFW_FOCUSED, GLFW_TRUE);

        this.window = glfwCreateWindow(
                config.width(),
                config.height(),
                config.title(),
                NULL,
                NULL);

        if (window == NULL) {
            glfwTerminate();
            throw new RenderInitException(
                    "Failed to create GLFW window ("
                            + config.width() + "x" + config.height() + ")");
        }

        queryFramebufferSize();

        glfwSetFramebufferSizeCallback(window, (win, width, height) -> {
            this.framebufferWidth = width;
            this.framebufferHeight = height;
            this.resized = true;
        });

        centerOnPrimaryMonitor(config);
        applyWindowIcon();
        glfwShowWindow(window);
        /*
         * Focus is deliberately NOT taken here. Backend initialization and world
         * preload run for seconds after this point, and the event queue is not pumped
         * until the frame loop starts, so a foreground request made now is dropped by
         * the platform. The client calls focus() once it is ready to render instead.
         */

        LOG.info("Created GLFW Vulkan window {}x{} '{}'",
                framebufferWidth, framebufferHeight, config.title());
    }

    // ===============================================================
    // Window Icon
    // ===============================================================

    /**
     * Loads and applies the window icon from the built-in engine assets.
     *
     * <p>The icon has identifier {@code strata:icon.png}, which resolves to
     * {@code assets/strata/icon.png} on the core classpath. It is decoded to RGBA
     * with STB and handed to GLFW. A missing or undecodable icon is non-fatal:
     * the window simply keeps the platform default, since an icon is cosmetic and
     * must never prevent the client from starting.
     */
    private void applyWindowIcon() {
        String iconPath = "assets/strata/icon.png";
        byte[] pngBytes;
        try (java.io.InputStream in =
                     getClass().getClassLoader().getResourceAsStream(iconPath)) {
            if (in == null) {
                LOG.info("No window icon at '{}'; using platform default", iconPath);
                return;
            }
            pngBytes = in.readAllBytes();
        } catch (java.io.IOException e) {
            LOG.info("Failed reading window icon '{}': {}", iconPath, e.getMessage());
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.ByteBuffer encoded = org.lwjgl.system.MemoryUtil.memAlloc(pngBytes.length);
            try {
                encoded.put(pngBytes).flip();
                IntBuffer w = stack.mallocInt(1);
                IntBuffer h = stack.mallocInt(1);
                IntBuffer channels = stack.mallocInt(1);
                java.nio.ByteBuffer pixels =
                        org.lwjgl.stb.STBImage.stbi_load_from_memory(encoded, w, h, channels, 4);
                if (pixels == null) {
                    LOG.info("Failed decoding window icon: {}",
                            org.lwjgl.stb.STBImage.stbi_failure_reason());
                    return;
                }
                try {
                    org.lwjgl.glfw.GLFWImage.Buffer icons =
                            org.lwjgl.glfw.GLFWImage.malloc(1, stack);
                    icons.position(0).width(w.get(0)).height(h.get(0)).pixels(pixels);
                    glfwSetWindowIcon(window, icons);
                    LOG.info("Applied window icon ({}x{})", w.get(0), h.get(0));
                } finally {
                    org.lwjgl.stb.STBImage.stbi_image_free(pixels);
                }
            } finally {
                org.lwjgl.system.MemoryUtil.memFree(encoded);
            }
        }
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
    public double getMouseX() {
        double[] x = new double[1];
        double[] y = new double[1];
        org.lwjgl.glfw.GLFW.glfwGetCursorPos(window, x, y);
        return x[0];
    }

    @Override
    public double getMouseY() {
        double[] x = new double[1];
        double[] y = new double[1];
        org.lwjgl.glfw.GLFW.glfwGetCursorPos(window, x, y);
        return y[0];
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
    public void focus() {
        glfwShowWindow(window);
        /*
         * Raising and activating are separate things. A process that does not already
         * own the foreground has its activation request refused, so simply asking for
         * focus (or lifting the window in the Z-order) leaves it drawn in front while
         * keystrokes still go to whatever was focused before.
         *
         * Restoring a window from the iconified state is an activation the platform
         * does grant to the window's owner, so bounce through it: the restore both
         * fronts the window and makes it the active, keyboard-focused window. The
         * focus call afterwards is then a no-op on platforms that already honoured the
         * request, and the attention request remains a harmless fallback (a taskbar
         * flash) that clears itself once the window is focused.
         */
        glfwIconifyWindow(window);
        glfwRestoreWindow(window);
        glfwFocusWindow(window);
        glfwRequestWindowAttention(window);
        // Let the platform act on the requests before the first frame blocks the loop.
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
                    "Vulkan backend supplied a null VkSurfaceKHR");
        }
        this.vulkanSurface = handle;
    }

    @Override
    public void destroy() {
        if (window != NULL) {
            glfwDestroyWindow(window);
        }
        glfwTerminate();
        LOG.info("Destroyed GLFW window and terminated GLFW");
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
