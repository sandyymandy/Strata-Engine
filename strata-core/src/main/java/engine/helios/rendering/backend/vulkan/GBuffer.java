package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// GBuffer
// ===============================================================

/**
 * The deferred geometry buffer: the set of full-resolution attachments the
 * geometry pass writes and the lighting pass samples.
 *
 * <p>Deferred shading decouples geometry cost from light count by first
 * rasterizing surface attributes into these targets, then shading every pixel
 * once. Helios uses a compact, tightly-packed layout:
 *
 * <ul>
 *   <li><b>Albedo</b> ({@code R8G8B8A8_SRGB}) &mdash; base color + emissive mask.</li>
 *   <li><b>Normal</b> ({@code R16G16B16A16_SFLOAT}) &mdash; world-space normal + roughness.</li>
 *   <li><b>Material</b> ({@code R8G8B8A8_UNORM}) &mdash; metallic, AO, and packed flags.</li>
 *   <li><b>Depth</b> ({@code D32_SFLOAT}) &mdash; scene depth, reconstructed to world pos.</li>
 * </ul>
 *
 * <p>Each attachment is a device-local image with a matching view and dedicated
 * allocation. The whole buffer is sized to the swapchain and is disposed and
 * rebuilt on resize. Package-scoped to the Vulkan backend.
 */
final class GBuffer {

    private static final HeliosLog LOG = HeliosLog.of("Deferred");

    /** Number of color attachments (albedo, normal, material). */
    static final int COLOR_ATTACHMENTS = 3;

    static final int FORMAT_ALBEDO = VK_FORMAT_R8G8B8A8_SRGB;
    static final int FORMAT_NORMAL = VK_FORMAT_R16G16B16A16_SFLOAT;
    static final int FORMAT_MATERIAL = VK_FORMAT_R8G8B8A8_UNORM;
    static final int FORMAT_DEPTH = VK_FORMAT_D32_SFLOAT;

    /**
     * Format of the HDR lighting target the deferred lighting pass writes and
     * the present pass tonemaps. A floating-point target preserves values above
     * 1.0 for correct exposure handling.
     */
    static final int FORMAT_LIGHT = VK_FORMAT_R16G16B16A16_SFLOAT;

    private final VulkanDevice device;
    private final int width;
    private final int height;

    private final Attachment albedo;
    private final Attachment normal;
    private final Attachment material;
    private final Attachment depth;
    private final Attachment light;

    // ===============================================================
    // Construction
    // ===============================================================

    GBuffer(VulkanDevice device, int width, int height) {
        this.device = device;
        this.width = width;
        this.height = height;

        this.albedo = createAttachment(FORMAT_ALBEDO,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        this.normal = createAttachment(FORMAT_NORMAL,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        this.material = createAttachment(FORMAT_MATERIAL,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        this.depth = createAttachment(FORMAT_DEPTH,
                VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT);
        this.light = createAttachment(FORMAT_LIGHT,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);

        LOG.status("Init", "G-buffer allocated at {}x{} ({} color + depth + HDR light)",
                width, height, COLOR_ATTACHMENTS);
    }

    // ===============================================================
    // Attachment Allocation
    // ===============================================================

    private Attachment createAttachment(int format, int usage, int aspect) {
        try (MemoryStack stack = stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(width).height(height).depth(1);

            LongBuffer pImage = stack.mallocLong(1);
            check(vkCreateImage(device.logical(), imageInfo, null, pImage),
                    "Creating a G-buffer image");
            long image = pImage.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device.logical(), image, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(
                            memReq.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));

            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating G-buffer image memory");
            long memory = pMemory.get(0);
            vkBindImageMemory(device.logical(), image, memory, 0);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(format);
            viewInfo.subresourceRange()
                    .aspectMask(aspect)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);

            LongBuffer pView = stack.mallocLong(1);
            check(vkCreateImageView(device.logical(), viewInfo, null, pView),
                    "Creating a G-buffer image view");

            return new Attachment(image, memory, pView.get(0), format);
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    Attachment albedo() {
        return albedo;
    }

    Attachment normal() {
        return normal;
    }

    Attachment material() {
        return material;
    }

    Attachment depth() {
        return depth;
    }

    /**
     * @return the HDR lighting target the lighting pass writes and the present
     *         pass reads.
     */
    Attachment light() {
        return light;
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
        albedo.destroy(device);
        normal.destroy(device);
        material.destroy(device);
        depth.destroy(device);
        light.destroy(device);
        LOG.status("Shutdown", "G-buffer destroyed");
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A single G-buffer attachment: image, backing memory, and view.
     *
     * @param image  the {@code VkImage} handle.
     * @param memory the backing {@code VkDeviceMemory}.
     * @param view   the {@code VkImageView} used by passes and samplers.
     * @param format the attachment's {@code VkFormat}.
     */
    record Attachment(long image, long memory, long view, int format) {

        /**
         * Destroys this attachment's view, image, and memory.
         *
         * @param device the owning device.
         */
        void destroy(VulkanDevice device) {
            vkDestroyImageView(device.logical(), view, null);
            vkDestroyImage(device.logical(), image, null);
            vkFreeMemory(device.logical(), memory, null);
        }
    }
}
