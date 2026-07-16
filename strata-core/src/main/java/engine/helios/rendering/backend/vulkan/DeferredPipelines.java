package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.addon.ShaderPack;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.helios.rendering.rendering.shader.ShaderStage;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK13.*;

// ===============================================================
// DeferredPipelines
// ===============================================================

/**
 * Owns the graphics pipelines, pipeline layouts, and descriptor-set layouts for
 * the three deferred phases, all built for dynamic rendering.
 *
 * <p>Because the engine targets Vulkan 1.3+/1.4, pipelines are created with
 * {@link VkPipelineRenderingCreateInfo} declaring their attachment formats
 * directly, so no {@code VkRenderPass} or {@code VkFramebuffer} object is needed.
 * The three pipelines are:
 *
 * <ul>
 *   <li><b>Geometry</b> &mdash; consumes the interleaved {@link VertexLayout},
 *       writes the three G-buffer colour targets plus depth, driven by a
 *       per-frame camera UBO and per-draw push constants (model + material).</li>
 *   <li><b>Lighting</b> &mdash; a fullscreen triangle sampling the four G-buffer
 *       targets and a lighting UBO, writing the HDR target. No vertex input,
 *       no depth.</li>
 *   <li><b>Present</b> &mdash; a fullscreen triangle sampling the HDR target,
 *       writing the swapchain image, with an exposure push constant.</li>
 * </ul>
 *
 * <p>All shader modules are streamed and compiled through
 * {@link VulkanShaderModules} (built-in or addon-overridden), destroyed once the
 * pipeline is linked. Package-scoped to the Vulkan backend.
 */
final class DeferredPipelines {

    private static final HeliosLog LOG = HeliosLog.of("Pipelines");

    private final VulkanDevice device;

    /**
     * Externally-owned descriptor set layouts the geometry pipeline also binds:
     * the bindless texture array and the material storage buffer. Owned by
     * {@link BindlessTextureTable} and {@link MaterialTable} respectively, so
     * they are referenced here but not created or destroyed by this class.
     */
    private final long bindlessSetLayout;
    private final long materialSetLayout;

    private long geometrySetLayout;
    private long lightingSetLayout;
    private long presentSetLayout;

    private long geometryPipelineLayout;
    private long lightingPipelineLayout;
    private long presentPipelineLayout;

    private long geometryPipeline;
    private long lightingPipeline;
    private long presentPipeline;

    // UI pass: alpha-blended screen-space pipeline sampling the bindless texture
    // array. Reuses the externally-owned bindless set layout (set 0).
    private long uiPipelineLayout;
    private long uiPipeline;

    // ===============================================================
    // Construction
    // ===============================================================

    DeferredPipelines(VulkanDevice device, VulkanShaderModules shaderModules,
                      ShaderPack pack, int swapchainColorFormat,
                      long bindlessSetLayout, long materialSetLayout) {
        this.device = device;
        this.bindlessSetLayout = bindlessSetLayout;
        this.materialSetLayout = materialSetLayout;
        createDescriptorSetLayouts();
        createPipelineLayouts();
        createPipelines(shaderModules, pack, swapchainColorFormat);
        LOG.status("Init", "Deferred pipelines built for pack '{}'", pack.name());
    }

    // ===============================================================
    // Descriptor Set Layouts
    // ===============================================================

    /**
     * Creates the descriptor-set layouts each phase binds:
     * geometry has a single camera UBO; lighting has four sampled G-buffer
     * images plus a lighting UBO; present has one sampled HDR image.
     */
    private void createDescriptorSetLayouts() {
        try (MemoryStack stack = stackPush()) {
            // Geometry: binding 0 = camera UBO (vertex stage).
            VkDescriptorSetLayoutBinding.Buffer geo = VkDescriptorSetLayoutBinding.calloc(1, stack);
            geo.get(0).binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
            this.geometrySetLayout = createSetLayout(geo, stack);

            // Lighting: bindings 0-3 = G-buffer samplers, binding 4 = lighting UBO (fragment).
            VkDescriptorSetLayoutBinding.Buffer light = VkDescriptorSetLayoutBinding.calloc(5, stack);
            for (int i = 0; i < 4; i++) {
                light.get(i).binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            light.get(4).binding(4)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            this.lightingSetLayout = createSetLayout(light, stack);

            // Present: binding 0 = HDR sampler (fragment).
            VkDescriptorSetLayoutBinding.Buffer present = VkDescriptorSetLayoutBinding.calloc(1, stack);
            present.get(0).binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            this.presentSetLayout = createSetLayout(present, stack);
        }
    }

    private long createSetLayout(VkDescriptorSetLayoutBinding.Buffer bindings, MemoryStack stack) {
        VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                .pBindings(bindings);
        LongBuffer p = stack.mallocLong(1);
        check(vkCreateDescriptorSetLayout(device.logical(), info, null, p),
                "Creating a descriptor set layout");
        return p.get(0);
    }

    // ===============================================================
    // Pipeline Layouts
    // ===============================================================

    /**
     * Creates the pipeline layouts: geometry with a 96-byte push-constant range
     * (model + material) across vertex and fragment; present with a 4-byte
     * exposure push constant in the fragment stage; lighting with no push
     * constants.
     */
    private void createPipelineLayouts() {
        try (MemoryStack stack = stackPush()) {
            /*
             * Geometry binds three sets — set 0 camera UBO, set 1 the bindless
             * texture array, set 2 the material storage buffer — and a single
             * 64-byte push constant carrying the per-draw model matrix. Material
             * data is now per-vertex-indexed through the SSBO rather than pushed,
             * so the push range is the model matrix alone.
             */
            VkPushConstantRange.Buffer geoPush = VkPushConstantRange.calloc(1, stack);
            geoPush.get(0)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT)
                    .offset(0)
                    .size(64);
            this.geometryPipelineLayout = createPipelineLayout(
                    stack.longs(geometrySetLayout, bindlessSetLayout, materialSetLayout),
                    geoPush, stack);

            this.lightingPipelineLayout = createPipelineLayout(
                    stack.longs(lightingSetLayout), null, stack);

            VkPushConstantRange.Buffer presentPush = VkPushConstantRange.calloc(1, stack);
            presentPush.get(0)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .offset(0)
                    .size(4);
            this.presentPipelineLayout = createPipelineLayout(
                    stack.longs(presentSetLayout), presentPush, stack);

            /*
             * UI pass: set 0 is the bindless texture array (shared with geometry).
             * Push constants carry screenSize (vec2, vertex stage) + textureIndex
             * (int, fragment stage) = 12 bytes across both stages.
             */
            VkPushConstantRange.Buffer uiPush = VkPushConstantRange.calloc(1, stack);
            uiPush.get(0)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT)
                    .offset(0)
                    .size(12);
            this.uiPipelineLayout = createPipelineLayout(
                    stack.longs(bindlessSetLayout), uiPush, stack);
        }
    }

    private long createPipelineLayout(LongBuffer setLayouts,
                                      VkPushConstantRange.Buffer pushConstants,
                                      MemoryStack stack) {
        VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                .pSetLayouts(setLayouts);
        if (pushConstants != null) {
            info.pPushConstantRanges(pushConstants);
        }
        LongBuffer p = stack.mallocLong(1);
        check(vkCreatePipelineLayout(device.logical(), info, null, p),
                "Creating a pipeline layout");
        return p.get(0);
    }

    // ===============================================================
    // Pipelines
    // ===============================================================

    private void createPipelines(VulkanShaderModules modules, ShaderPack pack, int swapFormat) {
        this.geometryPipeline = buildGeometryPipeline(modules, pack);
        this.lightingPipeline = buildFullscreenPipeline(modules,
                pack.lighting().vertex(), pack.lighting().fragment(),
                lightingPipelineLayout, GBuffer.FORMAT_LIGHT);
        this.presentPipeline = buildFullscreenPipeline(modules,
                pack.present().vertex(), pack.present().fragment(),
                presentPipelineLayout, swapFormat);
        this.uiPipeline = buildUiPipeline(modules, swapFormat);
    }

    /**
     * Builds the UI pipeline: a screen-space, alpha-blended, depth-less pipeline
     * whose vertex format is {@code pos(vec2) + uv(vec2) + colour(vec4)} = 32
     * bytes. It renders straight onto the swapchain colour format inside the
     * present pass, sampling the bindless texture array by a pushed index.
     */
    private long buildUiPipeline(VulkanShaderModules modules, int swapFormat) {
        long vert = modules.build(
                engine.strata.api.registry.Identifier.of("strata", "ui/ui"), ShaderStage.VERTEX);
        long frag = modules.build(
                engine.strata.api.registry.Identifier.of("strata", "ui/ui"), ShaderStage.FRAGMENT);

        try (MemoryStack stack = stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = shaderStages(vert, frag, stack);

            VkVertexInputBindingDescription.Buffer binding =
                    VkVertexInputBindingDescription.calloc(1, stack);
            binding.get(0).binding(0)
                    .stride(UI_STRIDE_BYTES)
                    .inputRate(VK_VERTEX_INPUT_RATE_VERTEX);

            VkVertexInputAttributeDescription.Buffer attrs =
                    VkVertexInputAttributeDescription.calloc(3, stack);
            attrs.get(0).location(0).binding(0).format(VK_FORMAT_R32G32_SFLOAT).offset(0);
            attrs.get(1).location(1).binding(0).format(VK_FORMAT_R32G32_SFLOAT).offset(8);
            attrs.get(2).location(2).binding(0).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(16);

            VkPipelineVertexInputStateCreateInfo vertexInput =
                    VkPipelineVertexInputStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                            .pVertexBindingDescriptions(binding)
                            .pVertexAttributeDescriptions(attrs);

            long pipeline = assemblePipeline(stack, stages, vertexInput,
                    uiPipelineLayout, new int[]{swapFormat}, false, 0, 1, true);

            modules.destroy(vert);
            modules.destroy(frag);
            return pipeline;
        }
    }

    /** UI vertex stride: pos(2) + uv(2) + colour(4) floats. */
    static final int UI_STRIDE_BYTES = 8 * Float.BYTES;

    /**
     * Builds the geometry pipeline: full vertex input, depth test/write, three
     * colour attachments, dynamic viewport/scissor.
     */
    private long buildGeometryPipeline(VulkanShaderModules modules, ShaderPack pack) {
        long vert = modules.build(pack.geometry().vertex(), ShaderStage.VERTEX);
        long frag = modules.build(pack.geometry().fragment(), ShaderStage.FRAGMENT);

        try (MemoryStack stack = stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = shaderStages(vert, frag, stack);

            // Vertex input: one interleaved binding, five attributes.
            VkVertexInputBindingDescription.Buffer binding =
                    VkVertexInputBindingDescription.calloc(1, stack);
            binding.get(0).binding(0)
                    .stride(VertexLayout.STRIDE_BYTES)
                    .inputRate(VK_VERTEX_INPUT_RATE_VERTEX);

            VkVertexInputAttributeDescription.Buffer attrs =
                    VkVertexInputAttributeDescription.calloc(5, stack);
            attrs.get(0).location(VertexLayout.LOC_POSITION).binding(0)
                    .format(VK_FORMAT_R32G32B32_SFLOAT).offset(VertexLayout.OFFSET_POSITION);
            attrs.get(1).location(VertexLayout.LOC_NORMAL).binding(0)
                    .format(VK_FORMAT_R32G32B32_SFLOAT).offset(VertexLayout.OFFSET_NORMAL);
            attrs.get(2).location(VertexLayout.LOC_TANGENT).binding(0)
                    .format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(VertexLayout.OFFSET_TANGENT);
            attrs.get(3).location(VertexLayout.LOC_UV).binding(0)
                    .format(VK_FORMAT_R32G32_SFLOAT).offset(VertexLayout.OFFSET_UV);
            attrs.get(4).location(VertexLayout.LOC_COLOR).binding(0)
                    .format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(VertexLayout.OFFSET_COLOR);

            VkPipelineVertexInputStateCreateInfo vertexInput =
                    VkPipelineVertexInputStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                            .pVertexBindingDescriptions(binding)
                            .pVertexAttributeDescriptions(attrs);

            int[] colorFormats = {
                    GBuffer.FORMAT_ALBEDO, GBuffer.FORMAT_NORMAL, GBuffer.FORMAT_MATERIAL
            };
            long pipeline = assemblePipeline(stack, stages, vertexInput,
                    geometryPipelineLayout, colorFormats, true, GBuffer.FORMAT_DEPTH, 3);

            modules.destroy(vert);
            modules.destroy(frag);
            return pipeline;
        }
    }

    /**
     * Builds a fullscreen-triangle pipeline (lighting or present): no vertex
     * input, no depth, a single colour attachment.
     */
    private long buildFullscreenPipeline(VulkanShaderModules modules,
                                         engine.strata.api.registry.Identifier vertId,
                                         engine.strata.api.registry.Identifier fragId,
                                         long layout, int colorFormat) {
        long vert = modules.build(vertId, ShaderStage.VERTEX);
        long frag = modules.build(fragId, ShaderStage.FRAGMENT);

        try (MemoryStack stack = stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = shaderStages(vert, frag, stack);
            VkPipelineVertexInputStateCreateInfo vertexInput =
                    VkPipelineVertexInputStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO);

            long pipeline = assemblePipeline(stack, stages, vertexInput,
                    layout, new int[]{colorFormat}, false, 0, 1);

            modules.destroy(vert);
            modules.destroy(frag);
            return pipeline;
        }
    }

    /**
     * Assembles a graphics pipeline from the common fixed-function state plus the
     * per-pipeline shader stages, vertex input, colour/depth formats, and blend
     * attachment count, using dynamic rendering (no render pass).
     */
    private long assemblePipeline(MemoryStack stack,
                                  VkPipelineShaderStageCreateInfo.Buffer stages,
                                  VkPipelineVertexInputStateCreateInfo vertexInput,
                                  long layout,
                                  int[] colorFormats,
                                  boolean depthTest,
                                  int depthFormat,
                                  int colorAttachmentCount) {
        return assemblePipeline(stack, stages, vertexInput, layout, colorFormats,
                depthTest, depthFormat, colorAttachmentCount, false);
    }

    private long assemblePipeline(MemoryStack stack,
                                  VkPipelineShaderStageCreateInfo.Buffer stages,
                                  VkPipelineVertexInputStateCreateInfo vertexInput,
                                  long layout,
                                  int[] colorFormats,
                                  boolean depthTest,
                                  int depthFormat,
                                  int colorAttachmentCount,
                                  boolean alphaBlend) {
        VkPipelineInputAssemblyStateCreateInfo inputAssembly =
                VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                        .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST)
                        .primitiveRestartEnable(false);

        VkPipelineViewportStateCreateInfo viewportState =
                VkPipelineViewportStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                        .viewportCount(1)
                        .scissorCount(1);

        VkPipelineRasterizationStateCreateInfo raster =
                VkPipelineRasterizationStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                        .polygonMode(VK_POLYGON_MODE_FILL)
                        .cullMode(VK_CULL_MODE_NONE)
                        .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
                        .lineWidth(1.0f);

        VkPipelineMultisampleStateCreateInfo multisample =
                VkPipelineMultisampleStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                        .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);

        VkPipelineColorBlendAttachmentState.Buffer blendAttachments =
                VkPipelineColorBlendAttachmentState.calloc(colorAttachmentCount, stack);
        for (int i = 0; i < colorAttachmentCount; i++) {
            VkPipelineColorBlendAttachmentState att = blendAttachments.get(i)
                    .colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                            | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT)
                    .blendEnable(alphaBlend);
            if (alphaBlend) {
                att.srcColorBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA)
                   .dstColorBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                   .colorBlendOp(VK_BLEND_OP_ADD)
                   .srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE)
                   .dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                   .alphaBlendOp(VK_BLEND_OP_ADD);
            }
        }

        VkPipelineColorBlendStateCreateInfo colorBlend =
                VkPipelineColorBlendStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                        .pAttachments(blendAttachments);

        VkPipelineDepthStencilStateCreateInfo depthStencil =
                VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                        .depthTestEnable(depthTest)
                        .depthWriteEnable(depthTest)
                        .depthCompareOp(VK_COMPARE_OP_LESS)
                        .depthBoundsTestEnable(false)
                        .stencilTestEnable(false);

        VkPipelineDynamicStateCreateInfo dynamicState =
                VkPipelineDynamicStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                        .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));

        // Dynamic rendering: declare attachment formats directly.
        VkPipelineRenderingCreateInfo renderingInfo =
                VkPipelineRenderingCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                        .pColorAttachmentFormats(stack.ints(colorFormats));
        if (depthTest) {
            renderingInfo.depthAttachmentFormat(depthFormat);
        }

        VkGraphicsPipelineCreateInfo.Buffer pipelineInfo =
                VkGraphicsPipelineCreateInfo.calloc(1, stack)
                        .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                        .pNext(renderingInfo)
                        .pStages(stages)
                        .pVertexInputState(vertexInput)
                        .pInputAssemblyState(inputAssembly)
                        .pViewportState(viewportState)
                        .pRasterizationState(raster)
                        .pMultisampleState(multisample)
                        .pDepthStencilState(depthStencil)
                        .pColorBlendState(colorBlend)
                        .pDynamicState(dynamicState)
                        .layout(layout)
                        .renderPass(NULL)
                        .subpass(0);

        LongBuffer p = stack.mallocLong(1);
        check(vkCreateGraphicsPipelines(device.logical(), NULL, pipelineInfo, null, p),
                "Creating a graphics pipeline");
        return p.get(0);
    }

    private VkPipelineShaderStageCreateInfo.Buffer shaderStages(long vert, long frag,
                                                                MemoryStack stack) {
        VkPipelineShaderStageCreateInfo.Buffer stages =
                VkPipelineShaderStageCreateInfo.calloc(2, stack);
        stages.get(0)
                .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                .stage(VK_SHADER_STAGE_VERTEX_BIT)
                .module(vert)
                .pName(stack.UTF8("main"));
        stages.get(1)
                .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                .module(frag)
                .pName(stack.UTF8("main"));
        return stages;
    }

    // ===============================================================
    // Access
    // ===============================================================

    long geometrySetLayout() {
        return geometrySetLayout;
    }

    long lightingSetLayout() {
        return lightingSetLayout;
    }

    long presentSetLayout() {
        return presentSetLayout;
    }

    long geometryPipelineLayout() {
        return geometryPipelineLayout;
    }

    long lightingPipelineLayout() {
        return lightingPipelineLayout;
    }

    long presentPipelineLayout() {
        return presentPipelineLayout;
    }

    long geometryPipeline() {
        return geometryPipeline;
    }

    long lightingPipeline() {
        return lightingPipeline;
    }

    long presentPipeline() {
        return presentPipeline;
    }

    long uiPipeline() {
        return uiPipeline;
    }

    long uiPipelineLayout() {
        return uiPipelineLayout;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        vkDestroyPipeline(device.logical(), geometryPipeline, null);
        vkDestroyPipeline(device.logical(), lightingPipeline, null);
        vkDestroyPipeline(device.logical(), presentPipeline, null);
        vkDestroyPipeline(device.logical(), uiPipeline, null);

        vkDestroyPipelineLayout(device.logical(), geometryPipelineLayout, null);
        vkDestroyPipelineLayout(device.logical(), lightingPipelineLayout, null);
        vkDestroyPipelineLayout(device.logical(), presentPipelineLayout, null);
        vkDestroyPipelineLayout(device.logical(), uiPipelineLayout, null);

        vkDestroyDescriptorSetLayout(device.logical(), geometrySetLayout, null);
        vkDestroyDescriptorSetLayout(device.logical(), lightingSetLayout, null);
        vkDestroyDescriptorSetLayout(device.logical(), presentSetLayout, null);

        LOG.status("Shutdown", "Deferred pipelines destroyed");
    }
}
