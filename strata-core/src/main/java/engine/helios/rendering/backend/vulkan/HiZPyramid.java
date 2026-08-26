package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// HiZPyramid
// ===============================================================

/**
 * A hierarchical depth (Hi-Z) image: a mip-chained {@code R32_SFLOAT} pyramid
 * whose level 0 mirrors the scene depth and whose each coarser level holds the
 * farthest depth of the 2x2 region below it.
 *
 * <p>The occlusion cull samples this pyramid to answer, in a single fetch, "is
 * this bounding box entirely behind already-drawn geometry?". Storing the maximum
 * (farthest) depth per region makes that test conservative: a box is only culled
 * when even its nearest point is behind the farthest occluder in its footprint.
 *
 * <p>The image carries two kinds of view. Each single-mip <em>storage</em> view
 * is written by the build compute passes (seed and reduce). One full-chain
 * <em>sampled</em> view, paired with a nearest sampler, is read by the cull pass
 * through {@code textureLod} at a chosen level. The pyramid is sized to the
 * G-buffer and rebuilt with it on resize. Package-scoped to the Vulkan backend.
 */
final class HiZPyramid {

    private static final HeliosLog LOG = HeliosLog.of("HiZ");

    static final int FORMAT = VK_FORMAT_R32_SFLOAT;

    private final VulkanDevice device;
    private final int width;
    private final int height;
    private final int mipCount;

    private final long image;
    private final long memory;

    /** Single-mip storage views, one per level, for the build passes. */
    private final long[] mipViews;

    /** Full mip-chain sampled view read by the cull pass. */
    private final long sampledView;

    /** Nearest, clamp, explicit-LOD sampler paired with {@link #sampledView}. */
    private final long sampler;

    // ===============================================================
    // Construction
    // ===============================================================

    HiZPyramid(VulkanDevice device, int width, int height) {
        this.device = device;
        this.width = width;
        this.height = height;
        this.mipCount = computeMipCount(width, height);

        try (MemoryStack stack = stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(FORMAT)
                    .mipLevels(mipCount)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(width).height(height).depth(1);

            LongBuffer pImage = stack.mallocLong(1);
            check(vkCreateImage(device.logical(), imageInfo, null, pImage),
                    "Creating the Hi-Z image");
            this.image = pImage.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device.logical(), image, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(
                            memReq.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));

            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating Hi-Z image memory");
            this.memory = pMemory.get(0);
            vkBindImageMemory(device.logical(), image, memory, 0);

            this.mipViews = new long[mipCount];
            for (int i = 0; i < mipCount; i++) {
                mipViews[i] = createView(stack, i, 1);
            }
            this.sampledView = createView(stack, 0, mipCount);
            this.sampler = createSampler(stack);
        }

        LOG.info("Hi-Z pyramid allocated at {}x{} ({} mips)", width, height, mipCount);
    }

    private long createView(MemoryStack stack, int baseMip, int levelCount) {
        VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                .image(image)
                .viewType(VK_IMAGE_VIEW_TYPE_2D)
                .format(FORMAT);
        viewInfo.subresourceRange()
                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(baseMip).levelCount(levelCount)
                .baseArrayLayer(0).layerCount(1);

        LongBuffer pView = stack.mallocLong(1);
        check(vkCreateImageView(device.logical(), viewInfo, null, pView),
                "Creating a Hi-Z image view");
        return pView.get(0);
    }

    private long createSampler(MemoryStack stack) {
        VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                .magFilter(VK_FILTER_NEAREST)
                .minFilter(VK_FILTER_NEAREST)
                .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .anisotropyEnable(false)
                .minLod(0.0f)
                .maxLod((float) mipCount)
                .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK)
                .unnormalizedCoordinates(false);
        LongBuffer p = stack.mallocLong(1);
        check(vkCreateSampler(device.logical(), info, null, p), "Creating the Hi-Z sampler");
        return p.get(0);
    }

    // ===============================================================
    // Sizing
    // ===============================================================

    /**
     * Full mip count down to a 1x1 top level: {@code floor(log2(max(w,h))) + 1}.
     */
    private static int computeMipCount(int width, int height) {
        int size = Math.max(width, height);
        int mips = 1;
        while (size > 1) {
            size >>= 1;
            mips++;
        }
        return mips;
    }

    /** @return the width of mip {@code level}, floored at 1. */
    int mipWidth(int level) {
        return Math.max(1, width >> level);
    }

    /** @return the height of mip {@code level}, floored at 1. */
    int mipHeight(int level) {
        return Math.max(1, height >> level);
    }

    // ===============================================================
    // Access
    // ===============================================================

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    int mipCount() {
        return mipCount;
    }

    long image() {
        return image;
    }

    long mipView(int level) {
        return mipViews[level];
    }

    long sampledView() {
        return sampledView;
    }

    long sampler() {
        return sampler;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        vkDestroySampler(device.logical(), sampler, null);
        vkDestroyImageView(device.logical(), sampledView, null);
        for (long view : mipViews) {
            vkDestroyImageView(device.logical(), view, null);
        }
        vkDestroyImage(device.logical(), image, null);
        vkFreeMemory(device.logical(), memory, null);
        LOG.info("Hi-Z pyramid destroyed");
    }
}
