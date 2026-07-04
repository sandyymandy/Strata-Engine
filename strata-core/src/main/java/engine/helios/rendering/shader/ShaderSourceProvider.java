package engine.helios.rendering.shader;

import engine.helios.util.HeliosLog;
import engine.helios.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;

// ===============================================================
// ShaderSourceProvider
// ===============================================================

/**
 * Resolves and streams shader program bytes from the addon virtual filesystem.
 *
 * <p>This is the bridge between the addon shader-pack model and the Vulkan
 * backend. Shaders live under a dedicated top-level {@code shaders/} root
 * &mdash; the {@code addon/shaders/<namespace>/<path>} convention &mdash; and
 * resolve through the API {@link ResourceManager#getResource(String, Identifier)}
 * to {@code shaders/<namespace>/<path>} via
 * {@link Identifier#getResourcePath(String)}. The shader tree is a sibling of
 * {@code assets/}, not nested inside it.
 *
 * <p>Because addons are streamed rather than extracted, this provider never
 * touches disk paths; it opens an {@link InputStream} straight from whichever
 * pack wins the priority order. That means a shader pack can transparently
 * override a built-in shader simply by supplying an asset at the same
 * identifier, mirroring how Minecraft resource/shader packs layer over each
 * other.
 *
 * <p>Two forms of shader stage are supported and resolved transparently via
 * {@link #resolveSpirv(Identifier, ShaderStage, ShaderCompilerCache)}: a
 * precompiled {@code .spv} binary (the fast path, if a pack chooses to ship
 * one), or raw GLSL text, which is compiled once at runtime via
 * {@link ShaderCompilerCache} and cached thereafter. This means a shader-pack
 * author can ship plain {@code .vert}/{@code .frag} source with no build step
 * of their own, exactly like a Minecraft shader pack.
 */
public final class ShaderSourceProvider {

    private static final HeliosLog LOG = HeliosLog.of("Shaders");

    /**
     * The top-level virtual filesystem root under which all shader resources
     * live, resolved as {@code shaders/<namespace>/<path>} via
     * {@link Identifier#getResourcePath(String)}. This is a sibling of the
     * {@code assets/} root, not nested inside it, so an addon lays shaders out
     * as {@code <addon>/shaders/<namespace>/...}.
     */
    private static final String SHADER_ROOT = "shaders";

    /** Suffix appended for pre-compiled SPIR-V binaries. */
    private static final String SPIRV_SUFFIX = ".spv";

    private final ResourceManager resources;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a provider backed by the engine's addon resource manager.
     *
     * @param resources the virtual addon filesystem; must not be {@code null}.
     */
    public ShaderSourceProvider(ResourceManager resources) {
        if (resources == null) {
            throw new RenderInitException(
                    "ShaderSourceProvider requires a ResourceManager; "
                            + "the addon virtual filesystem is not yet initialized");
        }
        this.resources = resources;
    }

    // ===============================================================
    // Resolution
    // ===============================================================

    /**
     * Streams the pre-compiled SPIR-V for a shader stage into a native-order
     * direct {@link ByteBuffer} suitable for handing to the Vulkan backend.
     *
     * <p>The identifier's path is the logical shader name; the stage suffix and
     * the {@code .spv} suffix are appended, and the whole thing is resolved under
     * the top-level {@code shaders/} root via
     * {@link Identifier#getResourcePath(String)}. For example a base identifier of
     * {@code strata:deferred/geometry} at stage {@link ShaderStage#VERTEX}
     * resolves to {@code shaders/strata/deferred/geometry.vert.spv}.
     *
     * @param shader the logical shader identifier (namespace + base path).
     * @param stage  the pipeline stage to load.
     * @return a direct, native-ordered buffer holding the SPIR-V words.
     * @throws RenderInitException if no addon pack provides the shader.
     */
    public ByteBuffer loadSpirv(Identifier shader, ShaderStage stage) {
        Identifier resourceId = toShaderResource(shader, stage.suffix() + SPIRV_SUFFIX);
        try (InputStream stream = openOrThrow(resourceId)) {
            byte[] bytes = stream.readAllBytes();
            if (bytes.length == 0 || (bytes.length % 4) != 0) {
                throw new RenderInitException(
                        "[Shaders] - Error - SPIR-V for " + resourceId
                                + " is empty or not a multiple of 4 bytes ("
                                + bytes.length + "); recompile the shader pack");
            }
            ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length)
                    .order(ByteOrder.nativeOrder());
            buffer.put(bytes);
            buffer.flip();
            LOG.debug("Load", "Streamed {} SPIR-V bytes for {}", bytes.length,
                    resourceId.getResourcePath(SHADER_ROOT));
            return buffer;
        } catch (IOException e) {
            throw new RenderInitException(
                    "[Shaders] - Error - Failed to stream shader "
                            + resourceId.getResourcePath(SHADER_ROOT)
                            + " from the addon virtual filesystem", e);
        }
    }

    /**
     * Streams the raw GLSL text for a shader stage, resolved under the
     * {@code shaders/} root, for the runtime compilation path.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage to load.
     * @return the shader source text.
     * @throws RenderInitException if no addon pack provides the shader.
     */
    public String loadGlsl(Identifier shader, ShaderStage stage) {
        Identifier resourceId = toShaderResource(shader, stage.suffix());
        try (InputStream stream = openOrThrow(resourceId)) {
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RenderInitException(
                    "[Shaders] - Error - Failed to stream GLSL "
                            + resourceId.getResourcePath(SHADER_ROOT), e);
        }
    }

    /**
     * Reports whether any loaded addon pack can serve the given shader stage,
     * allowing callers to probe for an override before committing to a load.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage.
     * @return {@code true} if a SPIR-V binary for the stage exists in some pack.
     */
    public boolean hasSpirv(Identifier shader, ShaderStage stage) {
        return resources.hasResource(SHADER_ROOT,
                toShaderResource(shader, stage.suffix() + SPIRV_SUFFIX));
    }

    /**
     * Reports whether a shader stage can be resolved at all &mdash; either as a
     * precompiled {@code .spv} binary or as raw GLSL text that can be compiled
     * at runtime.
     *
     * <p>This is the check {@code useShaderPack} performs before activating a
     * pack, since a shader-pack author is never required to ship precompiled
     * SPIR-V: shipping the {@code .vert}/{@code .frag} source is sufficient.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage.
     * @return {@code true} if either a {@code .spv} or GLSL resource exists.
     */
    public boolean hasSource(Identifier shader, ShaderStage stage) {
        return hasSpirv(shader, stage)
                || resources.hasResource(SHADER_ROOT, toShaderResource(shader, stage.suffix()));
    }

    /**
     * Resolves SPIR-V for a shader stage, preferring a precompiled {@code .spv}
     * binary and falling back to compiling streamed GLSL at runtime.
     *
     * <p>This is the fast-path/fallback the Vulkan backend actually drives from:
     * built-in engine shaders may ship precompiled and hit the fast path, while
     * addon shader packs may ship plain GLSL text and are transparently compiled
     * once, then cached by {@code cache} for every subsequent load. Both forms
     * live under the top-level {@code shaders/} root.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage to resolve.
     * @param cache  the runtime compiler cache used for the GLSL fallback.
     * @return a direct, native-ordered buffer holding the SPIR-V words.
     * @throws RenderInitException if neither a {@code .spv} nor GLSL resource exists,
     *                             or if runtime compilation fails.
     */
    public ByteBuffer resolveSpirv(Identifier shader, ShaderStage stage, ShaderCompilerCache cache) {
        if (hasSpirv(shader, stage)) {
            return loadSpirv(shader, stage);
        }
        Identifier glslResourceId = toShaderResource(shader, stage.suffix());
        if (!resources.hasResource(SHADER_ROOT, glslResourceId)) {
            throw new RenderInitException(
                    "[Shaders] - Error - No addon pack provides shader " + shader + " " + stage
                            + " as either a precompiled " + SPIRV_SUFFIX + " binary or GLSL source "
                            + "(expected at " + glslResourceId.getResourcePath(SHADER_ROOT) + ")");
        }
        String glslSource = loadGlsl(shader, stage);
        return cache.getOrCompile(shader, stage, glslSource);
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Builds the concrete resource identifier for a shader stage by appending
     * the given suffix to the logical shader's path. The namespace is preserved,
     * and the resulting identifier is resolved under the {@link #SHADER_ROOT}
     * root ({@code shaders/<namespace>/<path><suffix>}) &mdash; the shader tree
     * is a sibling of {@code assets/}, not nested inside it.
     *
     * @param shader the logical shader identifier.
     * @param suffix the suffix to append to the path (stage + optional {@code .spv}).
     * @return the concrete resource identifier.
     */
    private Identifier toShaderResource(Identifier shader, String suffix) {
        return Identifier.of(shader.getNamespace(), shader.getPath() + suffix);
    }

    private InputStream openOrThrow(Identifier resourceId) throws IOException {
        Optional<InputStream> stream = resources.getResource(SHADER_ROOT, resourceId);
        if (stream.isEmpty()) {
            throw new RenderInitException(
                    "[Shaders] - Error - No addon pack provides shader resource "
                            + resourceId + " (expected at "
                            + resourceId.getResourcePath(SHADER_ROOT) + ")");
        }
        return stream.get();
    }
}
