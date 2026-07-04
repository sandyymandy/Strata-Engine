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
 * backend. Shaders live under an addon's {@code shaders/} tree &mdash; exactly
 * the {@code addon/shaders/stuff} convention &mdash; and resolve through the
 * API {@link ResourceManager} to {@code assets/<namespace>/shaders/<path>}.
 *
 * <p>Because addons are streamed rather than extracted, this provider never
 * touches disk paths; it opens an {@link InputStream} straight from whichever
 * pack wins the priority order. That means a shader pack can transparently
 * override a built-in shader simply by supplying an asset at the same
 * identifier, mirroring how Minecraft resource/shader packs layer over each
 * other.
 *
 * <p>Helios consumes pre-compiled SPIR-V (suffix {@code .spv}) for release paths
 * and can fall back to raw GLSL text for tooling; the raw bytes are handed to
 * the backend unchanged, which owns the interpretation.
 */
public final class ShaderSourceProvider {

    private static final HeliosLog LOG = HeliosLog.of("Shaders");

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
     * the addon {@code shaders/} tree. For example a base identifier of
     * {@code strata:deferred/geometry} at stage {@link ShaderStage#VERTEX}
     * resolves to the asset
     * {@code assets/strata/shaders/deferred/geometry.vert.spv}.
     *
     * @param shader the logical shader identifier (namespace + base path).
     * @param stage  the pipeline stage to load.
     * @return a direct, native-ordered buffer holding the SPIR-V words.
     * @throws RenderInitException if no addon pack provides the shader.
     */
    public ByteBuffer loadSpirv(Identifier shader, ShaderStage stage) {
        Identifier assetId = toShaderAsset(shader, stage.suffix() + SPIRV_SUFFIX);
        try (InputStream stream = openOrThrow(assetId)) {
            byte[] bytes = stream.readAllBytes();
            if (bytes.length == 0 || (bytes.length % 4) != 0) {
                throw new RenderInitException(
                        "[Shaders] - Error - SPIR-V for " + assetId
                                + " is empty or not a multiple of 4 bytes ("
                                + bytes.length + "); recompile the shader pack");
            }
            ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length)
                    .order(ByteOrder.nativeOrder());
            buffer.put(bytes);
            buffer.flip();
            LOG.debug("Load", "Streamed {} SPIR-V bytes for {}", bytes.length, assetId);
            return buffer;
        } catch (IOException e) {
            throw new RenderInitException(
                    "[Shaders] - Error - Failed to stream shader " + assetId
                            + " from the addon virtual filesystem", e);
        }
    }

    /**
     * Streams the raw GLSL text for a shader stage, for offline compilation or
     * tooling paths that compile at runtime.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage to load.
     * @return the shader source text.
     * @throws RenderInitException if no addon pack provides the shader.
     */
    public String loadGlsl(Identifier shader, ShaderStage stage) {
        Identifier assetId = toShaderAsset(shader, stage.suffix());
        try (InputStream stream = openOrThrow(assetId)) {
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RenderInitException(
                    "[Shaders] - Error - Failed to stream GLSL " + assetId, e);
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
        return resources.hasAsset(toShaderAsset(shader, stage.suffix() + SPIRV_SUFFIX));
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Rewrites a logical shader identifier into its concrete asset identifier
     * under the {@code shaders/} tree, appending the given suffix to the path.
     *
     * @param shader the logical shader identifier.
     * @param suffix the suffix to append to the path (stage + optional {@code .spv}).
     * @return the concrete asset identifier resolved by the resource manager.
     */
    private Identifier toShaderAsset(Identifier shader, String suffix) {
        return Identifier.of(shader.getNamespace(), "shaders/" + shader.getPath() + suffix);
    }

    private InputStream openOrThrow(Identifier assetId) throws IOException {
        Optional<InputStream> stream = resources.getAsset(assetId);
        if (stream.isEmpty()) {
            throw new RenderInitException(
                    "[Shaders] - Error - No addon pack provides shader asset "
                            + assetId + " (expected at "
                            + assetId.getResourcePath("assets") + ")");
        }
        return stream.get();
    }
}
