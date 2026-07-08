package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.RenderInitException;
import org.lwjgl.PointerBuffer;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.memAlloc;
import static org.lwjgl.system.MemoryUtil.memFree;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanTexture
// ===============================================================

/**
 * A single sampled 2D texture: a device-local {@code VkImage} with a full mip
 * chain and an image view, decoded from PNG bytes.
 *
 * <p>Pixels are decoded with STB into RGBA8, staged through a host-visible
 * buffer, copied into the image's top mip, and then successively blitted down to
 * generate mipmaps. The image ends in {@code SHADER_READ_ONLY_OPTIMAL}, ready to
 * be referenced from the bindless descriptor array. The sampler is shared and
 * owned elsewhere ({@link BindlessTextureTable}), so this type carries only the
 * image, its memory, and the view. Package-scoped to the Vulkan backend.
 */
final class VulkanTexture {

    private final VulkanDevice device;
    private final long image;
    private final long memory;
    private final long view;
    private final int width;
    private final int height;
    private final int mipLevels;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Decodes {@code pngBytes} and uploads the texture.
     *
     * @param device   the owning device.
     * @param pngBytes the raw PNG file bytes.
     * @throws RenderInitException if decoding fails.
     */
    VulkanTexture(VulkanDevice device, byte[] pngBytes) {
        this.device = device;

        ByteBuffer pixels;
        int w;
        int h;
        ByteBuffer encoded = memAlloc(pngBytes.length);
        try {
            encoded.put(pngBytes).flip();
            try (MemoryStack stack = stackPush()) {
                IntBuffer pW = stack.mallocInt(1);
                IntBuffer pH = stack.mallocInt(1);
                IntBuffer pChannels = stack.mallocInt(1);
                pixels = STBImage.stbi_load_from_memory(encoded, pW, pH, pChannels, 4);
                if (pixels == null) {
                    throw new RenderInitException(
                            "[Texture] - Error - Failed to decode PNG: " + STBImage.stbi_failure_reason());
                }
                w = pW.get(0);
                h = pH.get(0);
            }
        } finally {
            memFree(encoded);
        }

        this.width = w;
        this.height = h;
        this.mipLevels = (int) (Math.floor(log2(Math.max(w, h)))) + 1;

        try {
            long[] imageAndMemory = createImage();
            this.image = imageAndMemory[0];
            this.memory = imageAndMemory[1];
            uploadPixels(pixels);
            generateMipmaps();
            this.view = createView();
        } finally {
            STBImage.stbi_image_free(pixels);
        }
    }

    // ===============================================================
    // Image Creation
    // ===============================================================

    private long[] createImage() {
        try (MemoryStack stack = stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(VK_FORMAT_R8G8B8A8_SRGB)
                    .mipLevels(mipLevels)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                            | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().set(width, height, 1);

            LongBuffer pImage = stack.mallocLong(1);
            check(vkCreateImage(device.logical(), info, null, pImage), "Creating a texture image");
            long img = pImage.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device.logical(), img, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));

            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating texture memory");
            long mem = pMemory.get(0);
            vkBindImageMemory(device.logical(), img, mem, 0);
            return new long[]{img, mem};
        }
    }

    // ===============================================================
    // Upload & Mipmaps
    // ===============================================================

    private void uploadPixels(ByteBuffer pixels) {
        long imageSize = (long) width * height * 4;
        long[] staging = createStagingBuffer(imageSize, pixels);
        long stagingBuffer = staging[0];
        long stagingMemory = staging[1];

        VulkanTransientCommands.run(device, cmd -> {
            transitionLayout(cmd, VK_IMAGE_LAYOUT_UNDEFINED,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, mipLevels);
            copyBufferToImage(cmd, stagingBuffer);
        });

        vkDestroyBuffer(device.logical(), stagingBuffer, null);
        vkFreeMemory(device.logical(), stagingMemory, null);
    }

    private long[] createStagingBuffer(long size, ByteBuffer pixels) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pBuffer = stack.mallocLong(1);
            check(vkCreateBuffer(device.logical(), bufferInfo, null, pBuffer),
                    "Creating texture staging buffer");
            long buffer = pBuffer.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device.logical(), buffer, memReq);
            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT));
            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating texture staging memory");
            long memoryHandle = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memoryHandle, 0);

            PointerBuffer pData = stack.mallocPointer(1);
            vkMapMemory(device.logical(), memoryHandle, 0, size, 0, pData);
            org.lwjgl.system.MemoryUtil.memCopy(
                    org.lwjgl.system.MemoryUtil.memAddress(pixels), pData.get(0), size);
            vkUnmapMemory(device.logical(), memoryHandle);
            return new long[]{buffer, memoryHandle};
        }
    }

    private void copyBufferToImage(VkCommandBuffer cmd, long buffer) {
        try (MemoryStack stack = stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0)
                    .bufferOffset(0)
                    .bufferRowLength(0)
                    .bufferImageHeight(0);
            region.get(0).imageSubresource()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);
            region.get(0).imageOffset().set(0, 0, 0);
            region.get(0).imageExtent().set(width, height, 1);
            vkCmdCopyBufferToImage(cmd, buffer, image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
        }
    }

    /**
     * Generates the mip chain by successively blitting each level down to the
     * next, transitioning each source level to shader-read as it is consumed and
     * finally the smallest level too.
     */
    private void generateMipmaps() {
        VulkanTransientCommands.run(device, cmd -> {
            int mipWidth = width;
            int mipHeight = height;
            try (MemoryStack stack = stackPush()) {
                for (int i = 1; i < mipLevels; i++) {
                    transitionLayout(cmd, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, i - 1, 1);

                    VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
                    blit.get(0).srcOffsets(0).set(0, 0, 0);
                    blit.get(0).srcOffsets(1).set(mipWidth, mipHeight, 1);
                    blit.get(0).srcSubresource()
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(i - 1)
                            .baseArrayLayer(0).layerCount(1);
                    int nextW = mipWidth > 1 ? mipWidth / 2 : 1;
                    int nextH = mipHeight > 1 ? mipHeight / 2 : 1;
                    blit.get(0).dstOffsets(0).set(0, 0, 0);
                    blit.get(0).dstOffsets(1).set(nextW, nextH, 1);
                    blit.get(0).dstSubresource()
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(i)
                            .baseArrayLayer(0).layerCount(1);

                    vkCmdBlitImage(cmd,
                            image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                            image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            blit, VK_FILTER_LINEAR);

                    transitionLayout(cmd, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, i - 1, 1);

                    mipWidth = nextW;
                    mipHeight = nextH;
                }
                transitionLayout(cmd, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, mipLevels - 1, 1);
            }
        });
    }

    private void transitionLayout(VkCommandBuffer cmd, int oldLayout, int newLayout,
                                  int baseMip, int levelCount) {
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT
                            | VK_ACCESS_SHADER_READ_BIT);
            barrier.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(baseMip).levelCount(levelCount)
                    .baseArrayLayer(0).layerCount(1);
            vkCmdPipelineBarrier(cmd,
                    VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    0, null, null, barrier);
        }
    }

    private long createView() {
        try (MemoryStack stack = stackPush()) {
            VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK_FORMAT_R8G8B8A8_SRGB);
            info.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(mipLevels)
                    .baseArrayLayer(0).layerCount(1);
            LongBuffer pView = stack.mallocLong(1);
            check(vkCreateImageView(device.logical(), info, null, pView),
                    "Creating a texture image view");
            return pView.get(0);
        }
    }

    // ===============================================================
    // Access & Teardown
    // ===============================================================

    long view() {
        return view;
    }

    void destroy() {
        vkDestroyImageView(device.logical(), view, null);
        vkDestroyImage(device.logical(), image, null);
        vkFreeMemory(device.logical(), memory, null);
    }

    private static double log2(int n) {
        return Math.log(n) / Math.log(2);
    }
}
