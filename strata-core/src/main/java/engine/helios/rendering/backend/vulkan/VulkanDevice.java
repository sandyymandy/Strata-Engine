package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
import static org.lwjgl.vulkan.VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;

// ===============================================================
// VulkanDevice
// ===============================================================

/**
 * Selects a physical device and creates the logical device, queues, and the
 * primary command pool.
 *
 * <p>Device selection requires a queue family that supports both graphics and
 * presentation to the engine's surface, and the swapchain extension. The first
 * discrete GPU meeting these requirements is preferred; otherwise the first
 * eligible device is used. Failing to find any eligible device is fatal and
 * fails fast with an actionable message.
 *
 * <p>Package-scoped: no {@code VkDevice} escapes the Vulkan backend.
 */
final class VulkanDevice {

    private static final HeliosLog LOG = HeliosLog.of("Vulkan");

    private final VkPhysicalDevice physicalDevice;
    private final VkDevice device;
    private final int graphicsFamily;
    private final VkQueue graphicsQueue;
    private final VkQueue presentQueue;
    private final long commandPool;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Picks a device and creates the logical device and command pool.
     *
     * @param instance the Vulkan instance and surface.
     * @throws RenderInitException if no suitable device exists.
     */
    VulkanDevice(VulkanInstance instance) {
        try (MemoryStack stack = stackPush()) {
            this.physicalDevice = pickPhysicalDevice(instance, stack);
            this.graphicsFamily = findGraphicsPresentFamily(physicalDevice, instance.surface(), stack);

            FloatBuffer priority = stack.floats(1.0f);
            VkDeviceQueueCreateInfo.Buffer queueInfo = VkDeviceQueueCreateInfo.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                    .queueFamilyIndex(graphicsFamily)
                    .pQueuePriorities(priority);

            VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.calloc(stack);
            features.samplerAnisotropy(true);
            /*
             * The chunk renderer draws the whole visible set with a single
             * vkCmdDrawIndexedIndirect over a per-frame command buffer, which
             * requires the multiDrawIndirect feature when the draw count exceeds
             * one. It is a universally supported core feature on desktop GPUs;
             * enabling it here (and failing fast at device creation if absent) is
             * consistent with how the other required features are enabled.
             */
            features.multiDrawIndirect(true);

            /*
             * The deferred renderer records with vkCmdBeginRendering/EndRendering
             * instead of VkRenderPass objects, which requires the Vulkan 1.3
             * dynamicRendering feature to be explicitly enabled at device
             * creation. It is chained through pNext; the base feature set stays in
             * pEnabledFeatures (legal as long as VkPhysicalDeviceFeatures2 is not
             * also used in the chain).
             */
            VkPhysicalDeviceVulkan13Features vulkan13Features =
                    VkPhysicalDeviceVulkan13Features.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES)
                            .dynamicRendering(true);

            /*
             * Bindless textures require the descriptor-indexing features: a single
             * large sampled-image array bound once, indexed per draw by a
             * non-uniform material index in the shader, with partial binding
             * (sparse slots), update-after-bind (stream textures in without
             * rebuilding the set), and a runtime-sized array. Chained ahead of the
             * 1.3 features so the whole feature chain reaches the driver.
             */
            VkPhysicalDeviceVulkan12Features vulkan12Features =
                    VkPhysicalDeviceVulkan12Features.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
                            .descriptorIndexing(true)
                            .runtimeDescriptorArray(true)
                            .shaderSampledImageArrayNonUniformIndexing(true)
                            .descriptorBindingSampledImageUpdateAfterBind(true)
                            .descriptorBindingPartiallyBound(true)
                            .descriptorBindingVariableDescriptorCount(true)
                            .pNext(vulkan13Features.address());

            PointerBuffer deviceExtensions = stack.pointers(
                    stack.UTF8(VK_KHR_SWAPCHAIN_EXTENSION_NAME));

            VkDeviceCreateInfo deviceInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                    .pNext(vulkan12Features)
                    .pQueueCreateInfos(queueInfo)
                    .pEnabledFeatures(features)
                    .ppEnabledExtensionNames(deviceExtensions);

            PointerBuffer pDevice = stack.mallocPointer(1);
            check(vkCreateDevice(physicalDevice, deviceInfo, null, pDevice),
                    "Creating the logical device");
            this.device = new VkDevice(pDevice.get(0), physicalDevice, deviceInfo);

            PointerBuffer pQueue = stack.mallocPointer(1);
            vkGetDeviceQueue(device, graphicsFamily, 0, pQueue);
            this.graphicsQueue = new VkQueue(pQueue.get(0), device);
            /*
             * A single graphics+present family is required by selection, so the
             * present queue is the same queue. Separate-family presentation is a
             * future enhancement and intentionally not modelled here.
             */
            this.presentQueue = graphicsQueue;

            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(graphicsFamily);

            LongBuffer pPool = stack.mallocLong(1);
            check(vkCreateCommandPool(device, poolInfo, null, pPool),
                    "Creating the primary command pool");
            this.commandPool = pPool.get(0);

            LOG.status("Init", "Logical device ready on queue family {}", graphicsFamily);
        }
    }

    // ===============================================================
    // Device Selection
    // ===============================================================

    private VkPhysicalDevice pickPhysicalDevice(VulkanInstance instance, MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        check(vkEnumeratePhysicalDevices(instance.handle(), count, null),
                "Counting physical devices");
        if (count.get(0) == 0) {
            throw new RenderInitException(
                    "[Vulkan] - Error - No Vulkan-capable GPU found; update GPU drivers");
        }

        PointerBuffer devices = stack.mallocPointer(count.get(0));
        check(vkEnumeratePhysicalDevices(instance.handle(), count, devices),
                "Enumerating physical devices");

        VkPhysicalDevice fallback = null;
        for (int i = 0; i < count.get(0); i++) {
            VkPhysicalDevice candidate = new VkPhysicalDevice(devices.get(i), instance.handle());
            if (!supportsSurface(candidate, instance.surface(), stack)) {
                continue;
            }
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(candidate, props);
            if (props.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) {
                LOG.status("Init", "Selected discrete GPU {}", props.deviceNameString());
                return candidate;
            }
            if (fallback == null) {
                fallback = candidate;
            }
        }

        if (fallback == null) {
            throw new RenderInitException(
                    "[Vulkan] - Error - No GPU exposes a graphics+present queue for the surface");
        }
        LOG.warn("Init", "No discrete GPU; falling back to first eligible device");
        return fallback;
    }

    private boolean supportsSurface(VkPhysicalDevice candidate, long surface, MemoryStack stack) {
        try {
            findGraphicsPresentFamily(candidate, surface, stack);
            return true;
        } catch (RenderInitException e) {
            return false;
        }
    }

    private int findGraphicsPresentFamily(VkPhysicalDevice dev, long surface, MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        vkGetPhysicalDeviceQueueFamilyProperties(dev, count, null);
        VkQueueFamilyProperties.Buffer families =
                VkQueueFamilyProperties.calloc(count.get(0), stack);
        vkGetPhysicalDeviceQueueFamilyProperties(dev, count, families);

        IntBuffer presentSupport = stack.mallocInt(1);
        for (int i = 0; i < families.capacity(); i++) {
            boolean graphics = (families.get(i).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0;
            vkGetPhysicalDeviceSurfaceSupportKHR(dev, i, surface, presentSupport);
            boolean present = presentSupport.get(0) == VK_TRUE;
            if (graphics && present) {
                return i;
            }
        }
        throw new RenderInitException(
                "[Vulkan] - Error - Device has no combined graphics+present queue family");
    }

    // ===============================================================
    // Access
    // ===============================================================

    VkPhysicalDevice physical() {
        return physicalDevice;
    }

    VkDevice logical() {
        return device;
    }

    int graphicsFamily() {
        return graphicsFamily;
    }

    VkQueue graphicsQueue() {
        return graphicsQueue;
    }

    VkQueue presentQueue() {
        return presentQueue;
    }

    long commandPool() {
        return commandPool;
    }

    /**
     * Finds a memory type index satisfying a type filter and property flags.
     *
     * @param typeFilter    bitmask of acceptable memory type indices.
     * @param properties    required {@code VkMemoryPropertyFlags}.
     * @return the chosen memory type index.
     * @throws RenderInitException if no memory type matches.
     */
    int findMemoryType(int typeFilter, int properties) {
        try (MemoryStack stack = stackPush()) {
            VkPhysicalDeviceMemoryProperties memProps =
                    VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(physicalDevice, memProps);
            for (int i = 0; i < memProps.memoryTypeCount(); i++) {
                boolean typeOk = (typeFilter & (1 << i)) != 0;
                boolean propsOk =
                        (memProps.memoryTypes(i).propertyFlags() & properties) == properties;
                if (typeOk && propsOk) {
                    return i;
                }
            }
        }
        throw new RenderInitException(
                "[Vulkan] - Error - No memory type satisfies filter " + typeFilter);
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        vkDestroyCommandPool(device, commandPool, null);
        vkDestroyDevice(device, null);
        LOG.status("Shutdown", "Logical device and command pool destroyed");
    }
}
