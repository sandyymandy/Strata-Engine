package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;

// ===============================================================
// BindlessTextureTable
// ===============================================================

/**
 * The engine's bindless texture registry: one large descriptor array of sampled
 * images that every draw indexes into by a material's texture slot, bound once
 * for the whole frame.
 *
 * <p>Rather than a descriptor set per material (rebound between draws) or a
 * fixed texture array (capped, uniform size), a single
 * {@code descriptorBindingPartiallyBound}, {@code UpdateAfterBind} sampled-image
 * array holds up to {@link #MAX_TEXTURES} entries. A block material references a
 * texture purely by its integer slot; the shader samples
 * {@code textures[nonuniformEXT(index)]}. New textures stream in at runtime by
 * writing a single descriptor at the next free slot &mdash; no set rebuild, no
 * pipeline change.
 *
 * <p>Textures are decoded from PNG bytes streamed out of the addon
 * {@link ResourceManager} under the {@code textures/} root. Slot {@code 0} is
 * always a generated magenta/black missing-texture, returned for any identifier
 * that cannot be resolved, so a missing asset degrades visibly rather than
 * crashing. A shared anisotropic sampler with full mip range serves every entry.
 */
final class BindlessTextureTable {

    private static final HeliosLog LOG = HeliosLog.of("Bindless");

    /** Maximum number of bindless texture slots. */
    static final int MAX_TEXTURES = 4096;

    /**
     * The virtual filesystem root assets resolve under. Texture identifiers carry
     * their own {@code textures/blocks/...} path, so the base root is the common
     * {@code assets} directory: an identifier {@code strata:textures/blocks/stone}
     * resolves to {@code assets/strata/textures/blocks/stone.png}.
     */
    private static final String ASSET_ROOT = "assets";

    /** Slot reserved for the generated missing-texture fallback. */
    static final int MISSING_TEXTURE_SLOT = 0;

    private final VulkanDevice device;
    private final ResourceManager resources;

    private long descriptorSetLayout;
    private long descriptorPool;
    private long descriptorSet;
    private long sampler;

    private final Map<Identifier, Integer> slotByIdentifier = new HashMap<>();
    private final VulkanTexture[] textures = new VulkanTexture[MAX_TEXTURES];
    private int nextSlot = 0;

    // ===============================================================
    // Construction
    // ===============================================================

    BindlessTextureTable(VulkanDevice device, ResourceManager resources) {
        this.device = device;
        this.resources = resources;

        createSampler();
        createDescriptorLayout();
        createDescriptorPool();
        allocateDescriptorSet();
        registerMissingTexture();

        LOG.status("Init", "Bindless texture table ready ({} slots)", MAX_TEXTURES);
    }

    // ===============================================================
    // Sampler
    // ===============================================================

    private void createSampler() {
        try (MemoryStack stack = stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_NEAREST)
                    .minFilter(VK_FILTER_NEAREST)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .anisotropyEnable(true)
                    .maxAnisotropy(8.0f)
                    .minLod(0.0f)
                    .maxLod(VK_LOD_CLAMP_NONE)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreateSampler(device.logical(), info, null, p),
                    "Creating the bindless sampler");
            this.sampler = p.get(0);
        }
    }

    // ===============================================================
    // Descriptor Layout / Pool / Set
    // ===============================================================

    private void createDescriptorLayout() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0)
                    .binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(MAX_TEXTURES)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);

            int bindingFlags = VK_DESCRIPTOR_BINDING_PARTIALLY_BOUND_BIT
                    | VK_DESCRIPTOR_BINDING_UPDATE_AFTER_BIND_BIT
                    | VK_DESCRIPTOR_BINDING_UPDATE_UNUSED_WHILE_PENDING_BIT;

            VkDescriptorSetLayoutBindingFlagsCreateInfo flagsInfo =
                    VkDescriptorSetLayoutBindingFlagsCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_BINDING_FLAGS_CREATE_INFO)
                            .pBindingFlags(stack.ints(bindingFlags));

            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pNext(flagsInfo)
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_UPDATE_AFTER_BIND_POOL_BIT)
                    .pBindings(binding);

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device.logical(), info, null, p),
                    "Creating the bindless descriptor set layout");
            this.descriptorSetLayout = p.get(0);
        }
    }

    private void createDescriptorPool() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorPoolSize.Buffer size = VkDescriptorPoolSize.calloc(1, stack);
            size.get(0)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(MAX_TEXTURES);

            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .flags(VK_DESCRIPTOR_POOL_CREATE_UPDATE_AFTER_BIND_BIT)
                    .pPoolSizes(size)
                    .maxSets(1);

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device.logical(), info, null, p),
                    "Creating the bindless descriptor pool");
            this.descriptorPool = p.get(0);
        }
    }

    private void allocateDescriptorSet() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(descriptorPool)
                    .pSetLayouts(stack.longs(descriptorSetLayout));
            LongBuffer p = stack.mallocLong(1);
            check(vkAllocateDescriptorSets(device.logical(), info, p),
                    "Allocating the bindless descriptor set");
            this.descriptorSet = p.get(0);
        }
    }

    // ===============================================================
    // Texture Registration
    // ===============================================================

    /**
     * Resolves an identifier to its bindless slot, loading the texture on first
     * request. A texture that cannot be found or decoded resolves to the missing
     * texture slot, and the failure is logged once (the mapping is cached).
     *
     * @param textureId the texture identifier (resolved under {@code textures/}).
     * @return the bindless slot index to store in a material.
     */
    int resolve(Identifier textureId) {
        Integer existing = slotByIdentifier.get(textureId);
        if (existing != null) {
            return existing;
        }

        byte[] png = loadPng(textureId);
        if (png == null) {
            LOG.status("Missing", "No texture for {}; using missing-texture", textureId);
            slotByIdentifier.put(textureId, MISSING_TEXTURE_SLOT);
            return MISSING_TEXTURE_SLOT;
        }

        try {
            VulkanTexture texture = new VulkanTexture(device, png);
            int slot = allocateSlot(texture);
            writeDescriptor(slot, texture);
            slotByIdentifier.put(textureId, slot);
            LOG.debug("Load", "Loaded texture {} into slot {}", textureId, slot);
            return slot;
        } catch (RenderInitException e) {
            LOG.status("Error", "Failed to decode {}: {}; using missing-texture",
                    textureId, e.getMessage());
            slotByIdentifier.put(textureId, MISSING_TEXTURE_SLOT);
            return MISSING_TEXTURE_SLOT;
        }
    }

    private byte[] loadPng(Identifier textureId) {
        Identifier withExtension = Identifier.of(textureId.getNamespace(),
                textureId.getPath() + ".png");
        String resourcePath = withExtension.getResourcePath(ASSET_ROOT);

        /*
         * Mounted addon packs win over built-ins, so a pack can override any
         * engine texture by shipping its own under textures/. When no pack
         * provides it, fall back to the engine's built-in textures on the
         * strata-core classpath, mirroring how built-in shaders resolve.
         */
        try {
            Optional<InputStream> stream = resources.getResource(ASSET_ROOT, withExtension);
            if (stream.isPresent()) {
                try (InputStream in = stream.get()) {
                    return in.readAllBytes();
                }
            }
        } catch (IOException e) {
            return null;
        }

        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resourcePath)) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private int allocateSlot(VulkanTexture texture) {
        if (nextSlot >= MAX_TEXTURES) {
            throw new RenderInitException(
                    "[Bindless] - Error - Exhausted the " + MAX_TEXTURES + " bindless texture slots");
        }
        int slot = nextSlot++;
        textures[slot] = texture;
        return slot;
    }

    private void writeDescriptor(int slot, VulkanTexture texture) {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
            imageInfo.get(0)
                    .sampler(sampler)
                    .imageView(texture.view())
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0)
                    .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descriptorSet)
                    .dstBinding(0)
                    .dstArrayElement(slot)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(imageInfo);
            vkUpdateDescriptorSets(device.logical(), write, null);
        }
    }

    /**
     * Registers the generated missing-texture into the reserved slot 0 so any
     * unresolved lookup has a valid, obvious placeholder to sample.
     */
    private void registerMissingTexture() {
        VulkanTexture missing = new VulkanTexture(device, MissingTexture.pngBytes());
        int slot = allocateSlot(missing);
        if (slot != MISSING_TEXTURE_SLOT) {
            throw new RenderInitException(
                    "[Bindless] - Error - Missing-texture did not take reserved slot 0");
        }
        writeDescriptor(MISSING_TEXTURE_SLOT, missing);
    }

    // ===============================================================
    // Access
    // ===============================================================

    long descriptorSetLayout() {
        return descriptorSetLayout;
    }

    long descriptorSet() {
        return descriptorSet;
    }

    int textureCount() {
        return nextSlot;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        for (int i = 0; i < nextSlot; i++) {
            if (textures[i] != null) {
                textures[i].destroy();
            }
        }
        vkDestroyDescriptorPool(device.logical(), descriptorPool, null);
        vkDestroyDescriptorSetLayout(device.logical(), descriptorSetLayout, null);
        vkDestroySampler(device.logical(), sampler, null);
        LOG.status("Shutdown", "Bindless texture table destroyed");
    }
}
