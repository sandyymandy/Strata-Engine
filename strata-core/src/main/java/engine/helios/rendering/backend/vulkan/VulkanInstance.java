package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.rendering.RenderEngineConfig;
import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK14.VK_API_VERSION_1_4;

// ===============================================================
// VulkanInstance
// ===============================================================

/**
 * Owns the {@code VkInstance} and the window's {@code VkSurfaceKHR}.
 *
 * <p>The instance enables exactly the extensions GLFW requires for
 * presentation, plus optional validation layers in debug builds. Surface
 * creation is delegated to GLFW so the instance stays independent of which
 * windowing backend produced the {@link RenderSurface}; the resulting handle is
 * bound back onto the surface for later teardown ordering.
 *
 * <p>This type is package-scoped: nothing outside the Vulkan backend sees a
 * {@code VkInstance}.
 */
final class VulkanInstance {

    private static final HeliosLog LOG = HeliosLog.of("Vulkan");

    private final VkInstance instance;
    private final long surface;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates the Vulkan instance and the presentable surface.
     *
     * @param config  the engine configuration (application name, validation flag).
     * @param surface the window surface to create a {@code VkSurfaceKHR} for.
     * @throws RenderInitException if instance or surface creation fails.
     */
    VulkanInstance(RenderEngineConfig config, RenderSurface surface) {
        try (MemoryStack stack = stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8(config.applicationName()))
                    .applicationVersion(VK_MAKE_VERSION(0, 1, 0))
                    .pEngineName(stack.UTF8("Helios"))
                    .engineVersion(VK_MAKE_VERSION(0, 1, 0))
                    .apiVersion(VK_API_VERSION_1_4);

            PointerBuffer glfwExtensions = GLFWVulkan.glfwGetRequiredInstanceExtensions();
            if (glfwExtensions == null) {
                throw new RenderInitException(
                        "[Vulkan] - Error - GLFW could not enumerate the required "
                                + "presentation instance extensions");
            }

            VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                    .pApplicationInfo(appInfo)
                    .ppEnabledExtensionNames(glfwExtensions);

            if (config.enableValidation()) {
                PointerBuffer layers = stack.pointers(
                        stack.UTF8("VK_LAYER_KHRONOS_validation"));
                createInfo.ppEnabledLayerNames(layers);
                LOG.status("Init", "Khronos validation layer requested");
            }

            PointerBuffer pInstance = stack.mallocPointer(1);
            check(vkCreateInstance(createInfo, null, pInstance),
                    "Creating the Vulkan instance");
            this.instance = new VkInstance(pInstance.get(0), createInfo);

            LongBuffer pSurface = stack.mallocLong(1);
            check(GLFWVulkan.glfwCreateWindowSurface(
                            instance, surface.nativeWindowHandle(), null, pSurface),
                    "Creating the window Vulkan surface");
            this.surface = pSurface.get(0);
            surface.bindVulkanSurface(this.surface);

            LOG.status("Init", "Vulkan instance and surface created (API 1.4)");
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the underlying {@code VkInstance}. */
    VkInstance handle() {
        return instance;
    }

    /** @return the raw {@code VkSurfaceKHR}. */
    long surface() {
        return surface;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    /**
     * Destroys the surface and instance. Must run after the device is destroyed.
     */
    void destroy() {
        if (surface != NULL) {
            vkDestroySurfaceKHR(instance, surface, null);
        }
        vkDestroyInstance(instance, null);
        LOG.status("Shutdown", "Vulkan instance and surface destroyed");
    }
}
