package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.shader.ShaderCompilerCache;
import engine.helios.rendering.rendering.shader.ShaderSourceProvider;
import engine.helios.rendering.rendering.shader.ShaderStage;
import engine.helios.rendering.util.HeliosLog;
import engine.strata.api.registry.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanShaderModules
// ===============================================================

/**
 * Builds {@code VkShaderModule}s from SPIR-V resolved out of the addon virtual
 * filesystem.
 *
 * <p>This is the point where the shader-pack model meets the GPU: a logical
 * shader {@link Identifier} is resolved by {@link ShaderSourceProvider} to
 * SPIR-V bytes, preferring a precompiled {@code .spv} asset and falling back to
 * compiling streamed GLSL text at runtime via {@link ShaderCompilerCache} on
 * first use. Because resolution goes through the resource manager's
 * priority-ordered packs, an addon shader pack transparently overrides a
 * built-in stage simply by shipping either form at the same identifier &mdash;
 * exactly like a Minecraft shader pack, with no compile toolchain required.
 *
 * <p>Package-scoped to the Vulkan backend; the returned handles are raw
 * {@code VkShaderModule}s consumed only by pipeline creation.
 */
final class VulkanShaderModules {

    private static final HeliosLog LOG = HeliosLog.of("Shaders");

    private final VulkanDevice device;
    private final ShaderSourceProvider sources;
    private final ShaderCompilerCache compilerCache;

    VulkanShaderModules(VulkanDevice device, ShaderSourceProvider sources, ShaderCompilerCache compilerCache) {
        this.device = device;
        this.sources = sources;
        this.compilerCache = compilerCache;
    }

    /**
     * Resolves and compiles a single stage into a shader module.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage to build.
     * @return the created {@code VkShaderModule} handle.
     */
    long build(Identifier shader, ShaderStage stage) {
        ByteBuffer spirv = sources.resolveSpirv(shader, stage, compilerCache);
        try (MemoryStack stack = stackPush()) {
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(spirv);

            LongBuffer pModule = stack.mallocLong(1);
            check(vkCreateShaderModule(device.logical(), info, null, pModule),
                    "Creating shader module for " + shader + " " + stage);
            LOG.debug("Build", "Shader module ready for {} ({})", shader, stage);
            return pModule.get(0);
        }
    }

    /**
     * Destroys a previously built shader module.
     *
     * @param module the module handle to destroy.
     */
    void destroy(long module) {
        vkDestroyShaderModule(device.logical(), module, null);
    }
}
