package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.shader.ShaderStage;
import engine.helios.rendering.util.HeliosLog;
import engine.strata.api.registry.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// NodeTraversalPipelines
// ===============================================================

/**
 * Owns the single compute pipeline that walks the LOD octree &mdash; the
 * {@code lod/node_traverse} shader &mdash; along with its descriptor-set and
 * pipeline layouts.
 *
 * <p>One dispatch of the pipeline consumes one breadth-first frontier of the node
 * tree and produces the next; the traversal is driven over several dispatches by
 * the pass recorder. Like {@link OcclusionPipelines}, the pipeline is independent
 * of the swapchain/G-buffer resolution, so it is built once and outlives resize;
 * only the descriptor <em>sets</em> that bind the resolution-dependent Hi-Z image
 * are rewritten on resize, and those live in {@link NodeTraversalResources}.
 *
 * <p>The descriptor set layout matches the shader's bindings: seven storage buffers
 * (node records, the two flip-flop work queues, the render list of indirect draw
 * commands, the request list, the shared counts/dispatch-args block, and the
 * per-geometry draw-params table) and one combined image sampler for the Hi-Z
 * pyramid. Package-scoped to the Vulkan backend.
 */
final class NodeTraversalPipelines {

    private static final HeliosLog LOG = HeliosLog.of("LodTraversal");

    /** Push-constant size of the traversal stage (mat4 + parameters); matches {@code node_traverse.comp}. */
    static final int TRAVERSE_PUSH_SIZE = 96;

    /** Storage-buffer bindings 0..6, then the Hi-Z combined image sampler at binding 7. */
    private static final int STORAGE_BINDINGS = 7;

    private final VulkanDevice device;

    private long setLayout;
    private long pipelineLayout;
    private long pipeline;

    // ===============================================================
    // Construction
    // ===============================================================

    NodeTraversalPipelines(VulkanDevice device, VulkanShaderModules shaderModules) {
        this.device = device;
        createSetLayout();
        createPipelineLayout();
        createPipeline(shaderModules);
        LOG.info("LOD node-traversal compute pipeline built");
    }

    // ===============================================================
    // Layouts
    // ===============================================================

    private void createSetLayout() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(STORAGE_BINDINGS + 1, stack);
            for (int i = 0; i < STORAGE_BINDINGS; i++) {
                bindings.get(i).binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            bindings.get(STORAGE_BINDINGS).binding(STORAGE_BINDINGS)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);

            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(bindings);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device.logical(), info, null, p),
                    "Creating the node-traversal descriptor set layout");
            this.setLayout = p.get(0);
        }
    }

    private void createPipelineLayout() {
        try (MemoryStack stack = stackPush()) {
            VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
            push.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(TRAVERSE_PUSH_SIZE);

            VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(stack.longs(setLayout))
                    .pPushConstantRanges(push);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreatePipelineLayout(device.logical(), info, null, p),
                    "Creating the node-traversal pipeline layout");
            this.pipelineLayout = p.get(0);
        }
    }

    private void createPipeline(VulkanShaderModules modules) {
        long module = modules.build(Identifier.of("strata", "lod/node_traverse"), ShaderStage.COMPUTE);
        try (MemoryStack stack = stackPush()) {
            VkPipelineShaderStageCreateInfo stage = VkPipelineShaderStageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(module)
                    .pName(stack.UTF8("main"));

            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                    .stage(stage)
                    .layout(pipelineLayout);

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateComputePipelines(device.logical(), NULL, info, null, p),
                    "Creating the node-traversal compute pipeline");
            modules.destroy(module);
            this.pipeline = p.get(0);
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    long setLayout() {
        return setLayout;
    }

    long pipelineLayout() {
        return pipelineLayout;
    }

    long pipeline() {
        return pipeline;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        vkDestroyPipeline(device.logical(), pipeline, null);
        vkDestroyPipelineLayout(device.logical(), pipelineLayout, null);
        vkDestroyDescriptorSetLayout(device.logical(), setLayout, null);
        LOG.info("LOD node-traversal compute pipeline destroyed");
    }
}
