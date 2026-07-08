package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.rendering.RenderEngineConfig;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanSwapchain
// ===============================================================

/**
 * Owns the {@code VkSwapchainKHR}, its images, and their image views.
 *
 * <p>The swapchain is the final present target. Format is chosen preferring
 * 8-bit BGRA sRGB; present mode honours the config's v-sync request (FIFO when
 * on, mailbox/immediate when off if available). Extent is clamped to the
 * surface's reported bounds and driven by the framebuffer size.
 *
 * <p>The swapchain is fully recreatable: on surface resize the backend disposes
 * and rebuilds it (and everything sized to it) without tearing down the device.
 * Package-scoped to the Vulkan backend.
 */
final class VulkanSwapchain {

    private static final HeliosLog LOG = HeliosLog.of("Vulkan");

    private final VulkanDevice device;

    private long swapchain;
    private long[] images;
    private long[] imageViews;
    private int imageFormat;
    private int width;
    private int height;

    // ===============================================================
    // Construction
    // ===============================================================

    VulkanSwapchain(VulkanDevice device,
                    VulkanInstance instance,
                    RenderSurface surface,
                    RenderEngineConfig config) {
        this.device = device;
        create(instance, surface, config);
    }

    // ===============================================================
    // Creation
    // ===============================================================

    private void create(VulkanInstance instance, RenderSurface surface, RenderEngineConfig config) {
        try (MemoryStack stack = stackPush()) {
            long surf = instance.surface();

            VkSurfaceCapabilitiesKHR caps = VkSurfaceCapabilitiesKHR.calloc(stack);
            check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(device.physical(), surf, caps),
                    "Querying surface capabilities");

            int format = chooseFormat(surface, surf, stack);
            int presentMode = choosePresentMode(config, surf, stack);
            chooseExtent(caps, surface);

            int minImages = caps.minImageCount() + 1;
            if (caps.maxImageCount() > 0 && minImages > caps.maxImageCount()) {
                minImages = caps.maxImageCount();
            }

            VkSwapchainCreateInfoKHR info = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR)
                    .surface(surf)
                    .minImageCount(minImages)
                    .imageFormat(format)
                    .imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                    .imageExtent(e -> e.width(width).height(height))
                    .imageArrayLayers(1)
                    .imageUsage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)
                    .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .preTransform(caps.currentTransform())
                    .compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                    .presentMode(presentMode)
                    .clipped(true)
                    .oldSwapchain(VK_NULL_HANDLE);

            LongBuffer pSwapchain = stack.mallocLong(1);
            check(vkCreateSwapchainKHR(device.logical(), info, null, pSwapchain),
                    "Creating the swapchain");
            this.swapchain = pSwapchain.get(0);
            this.imageFormat = format;

            IntBuffer imageCount = stack.mallocInt(1);
            vkGetSwapchainImagesKHR(device.logical(), swapchain, imageCount, null);
            LongBuffer pImages = stack.mallocLong(imageCount.get(0));
            vkGetSwapchainImagesKHR(device.logical(), swapchain, imageCount, pImages);

            this.images = new long[imageCount.get(0)];
            this.imageViews = new long[imageCount.get(0)];
            for (int i = 0; i < images.length; i++) {
                images[i] = pImages.get(i);
                imageViews[i] = createView(images[i], format, stack);
            }

            LOG.status("Init", "Swapchain created: {} images at {}x{}",
                    images.length, width, height);
        }
    }

    private long createView(long image, int format, MemoryStack stack) {
        VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                .image(image)
                .viewType(VK_IMAGE_VIEW_TYPE_2D)
                .format(format);
        viewInfo.subresourceRange()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0).levelCount(1)
                .baseArrayLayer(0).layerCount(1);

        LongBuffer pView = stack.mallocLong(1);
        check(vkCreateImageView(device.logical(), viewInfo, null, pView),
                "Creating a swapchain image view");
        return pView.get(0);
    }

    // ===============================================================
    // Format / Present / Extent Selection
    // ===============================================================

    private int chooseFormat(RenderSurface surface, long surf, MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical(), surf, count, null);
        VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(count.get(0), stack);
        vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical(), surf, count, formats);

        for (int i = 0; i < formats.capacity(); i++) {
            if (formats.get(i).format() == VK_FORMAT_B8G8R8A8_SRGB
                    && formats.get(i).colorSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                return VK_FORMAT_B8G8R8A8_SRGB;
            }
        }
        return formats.get(0).format();
    }

    private int choosePresentMode(RenderEngineConfig config, long surf, MemoryStack stack) {
        if (config.vsync()) {
            /* FIFO is always available and is the v-synced mode. */
            return VK_PRESENT_MODE_FIFO_KHR;
        }
        IntBuffer count = stack.mallocInt(1);
        vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical(), surf, count, null);
        IntBuffer modes = stack.mallocInt(count.get(0));
        vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical(), surf, count, modes);
        for (int i = 0; i < modes.capacity(); i++) {
            if (modes.get(i) == VK_PRESENT_MODE_MAILBOX_KHR) {
                return VK_PRESENT_MODE_MAILBOX_KHR;
            }
        }
        return VK_PRESENT_MODE_FIFO_KHR;
    }

    private void chooseExtent(VkSurfaceCapabilitiesKHR caps, RenderSurface surface) {
        if (caps.currentExtent().width() != 0xFFFFFFFF) {
            this.width = caps.currentExtent().width();
            this.height = caps.currentExtent().height();
            return;
        }
        int fbw = surface.framebufferWidth();
        int fbh = surface.framebufferHeight();
        this.width = clamp(fbw, caps.minImageExtent().width(), caps.maxImageExtent().width());
        this.height = clamp(fbh, caps.minImageExtent().height(), caps.maxImageExtent().height());
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(v, hi));
    }

    // ===============================================================
    // Access
    // ===============================================================

    long handle() {
        return swapchain;
    }

    long[] imageViews() {
        return imageViews;
    }

    /**
     * Returns the raw {@code VkImage} handles of the swapchain, indexed the same
     * way as {@link #imageViews()} and the image index returned by acquire. Used
     * to record present-layout transitions on the acquired image.
     *
     * @return the swapchain {@code VkImage} handles.
     */
    long[] images() {
        return images;
    }

    int imageCount() {
        return images.length;
    }

    int format() {
        return imageFormat;
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        for (long view : imageViews) {
            vkDestroyImageView(device.logical(), view, null);
        }
        vkDestroySwapchainKHR(device.logical(), swapchain, null);
        LOG.status("Shutdown", "Swapchain destroyed");
    }
}
