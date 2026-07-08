package engine.helios.rendering.rendering.shader;

import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.AddonPack;
import engine.strata.api.resource.ResourceManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

// ===============================================================
// ShaderSourceProvider
// ===============================================================

/**
 * Resolves and streams shader program bytes for the Vulkan backend, applying
 * pack-level shader override semantics.
 *
 * <p>Shaders live under a dedicated top-level {@code shaders/} root &mdash; the
 * {@code addon/shaders/<namespace>/<path>} convention &mdash; resolved via
 * {@link Identifier#getResourcePath(String)} to {@code shaders/<namespace>/<path>}.
 * The shader tree is a sibling of {@code assets/}, not nested inside it.
 *
 * <p>Resolution order for any stage is:
 * <ol>
 *   <li>The <em>active shader pack</em> &mdash; the single highest-priority
 *       mounted pack that ships any resource under {@code shaders/}, chosen by
 *       {@link ShaderPackResolver}. This is a whole-pack override: lower packs
 *       are ignored entirely, never merged file-by-file.</li>
 *   <li>The engine's built-in shaders on the {@code strata-core} classpath, used
 *       for anything the active pack does not provide (and used exclusively when
 *       no pack ships shaders at all), so a partial pack still yields a complete
 *       pipeline.</li>
 * </ol>
 *
 * <p>Two forms of each stage are supported transparently via
 * {@link #resolveSpirv(Identifier, ShaderStage, ShaderCompilerCache)}: a
 * precompiled {@code .spv} binary (fast path), or raw GLSL text compiled once at
 * runtime through {@link ShaderCompilerCache} and cached thereafter. A shader
 * pack author can therefore ship plain {@code .vert}/{@code .frag} source with no
 * build step, exactly like a Minecraft shader pack.
 *
 * <p>{@link #refreshActivePack()} must be called whenever the mounted pack set
 * changes (shader-pack activation and hot-swap) so the winning pack is
 * recomputed; resolution itself never re-enumerates packs per lookup.
 */
public final class ShaderSourceProvider {

    private static final HeliosLog LOG = HeliosLog.of("Shaders");

    /** Suffix appended for pre-compiled SPIR-V binaries. */
    private static final String SPIRV_SUFFIX = ".spv";

    private final ResourceManager resources;
    private final ClassLoader builtinLoader;

    /**
     * The pack that owns the shader pipeline, or {@code null} when no mounted
     * pack ships shaders and only the engine built-ins are in play.
     */
    private AddonPack activePack;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a provider backed by the engine's addon resource manager. The
     * active shader pack is resolved immediately from the current pack set.
     *
     * @param resources the virtual addon filesystem; must not be {@code null}.
     */
    public ShaderSourceProvider(ResourceManager resources) {
        if (resources == null) {
            throw new RenderInitException(
                    "[Shaders] - Error - ShaderSourceProvider requires a ResourceManager; "
                            + "the addon virtual filesystem is not yet initialized");
        }
        this.resources = resources;
        this.builtinLoader = ShaderSourceProvider.class.getClassLoader();
        refreshActivePack();
    }

    // ===============================================================
    // Active Pack Management
    // ===============================================================

    /**
     * Recomputes which mounted pack owns the shader pipeline, applying the
     * pack-level override rule. Call after the mounted pack set changes.
     */
    public void refreshActivePack() {
        this.activePack = ShaderPackResolver.resolveActivePack(resources).orElse(null);
    }

    // ===============================================================
    // Resolution
    // ===============================================================

    /**
     * Streams the pre-compiled SPIR-V for a shader stage into a native-order
     * direct {@link ByteBuffer} suitable for handing to the Vulkan backend.
     *
     * <p>The identifier's path is the logical shader name; the stage suffix and
     * the {@code .spv} suffix are appended. For example {@code strata:deferred/geometry}
     * at {@link ShaderStage#VERTEX} resolves to
     * {@code shaders/strata/deferred/geometry.vert.spv}.
     *
     * @param shader the logical shader identifier (namespace + base path).
     * @param stage  the pipeline stage to load.
     * @return a direct, native-ordered buffer holding the SPIR-V words.
     * @throws RenderInitException if the shader cannot be resolved.
     */
    public ByteBuffer loadSpirv(Identifier shader, ShaderStage stage) {
        Identifier resourceId = toShaderResource(shader, stage.suffix() + SPIRV_SUFFIX);
        try (InputStream stream = openOrThrow(resourceId)) {
            byte[] bytes = stream.readAllBytes();
            if (bytes.length == 0 || (bytes.length % 4) != 0) {
                throw new RenderInitException(
                        "[Shaders] - Error - SPIR-V for "
                                + resourceId.getResourcePath(ShaderPackResolver.SHADER_ROOT)
                                + " is empty or not a multiple of 4 bytes ("
                                + bytes.length + "); recompile the shader pack");
            }
            ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length)
                    .order(ByteOrder.nativeOrder());
            buffer.put(bytes);
            buffer.flip();
            LOG.debug("Load", "Streamed {} SPIR-V bytes for {}", bytes.length,
                    resourceId.getResourcePath(ShaderPackResolver.SHADER_ROOT));
            return buffer;
        } catch (IOException e) {
            throw new RenderInitException(
                    "[Shaders] - Error - Failed to stream shader "
                            + resourceId.getResourcePath(ShaderPackResolver.SHADER_ROOT), e);
        }
    }

    /**
     * Streams the raw GLSL text for a shader stage, for the runtime compilation
     * path.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage to load.
     * @return the shader source text.
     * @throws RenderInitException if the shader cannot be resolved.
     */
    public String loadGlsl(Identifier shader, ShaderStage stage) {
        Identifier resourceId = toShaderResource(shader, stage.suffix());
        try (InputStream stream = openOrThrow(resourceId)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RenderInitException(
                    "[Shaders] - Error - Failed to stream GLSL "
                            + resourceId.getResourcePath(ShaderPackResolver.SHADER_ROOT), e);
        }
    }

    /**
     * Reports whether the active pack or the engine built-ins can serve the
     * stage as a precompiled {@code .spv} binary.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage.
     * @return {@code true} if SPIR-V for the stage is resolvable.
     */
    public boolean hasSpirv(Identifier shader, ShaderStage stage) {
        return exists(toShaderResource(shader, stage.suffix() + SPIRV_SUFFIX));
    }

    /**
     * Reports whether a shader stage can be resolved at all &mdash; either as a
     * precompiled {@code .spv} binary or as raw GLSL text that can be compiled at
     * runtime, from the active pack or the engine built-ins.
     *
     * <p>This is the check {@code useShaderPack} performs before activating a
     * pack, since neither an addon pack nor the engine is required to ship
     * precompiled SPIR-V: GLSL source is sufficient.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage.
     * @return {@code true} if either a {@code .spv} or GLSL resource exists.
     */
    public boolean hasSource(Identifier shader, ShaderStage stage) {
        return hasSpirv(shader, stage)
                || exists(toShaderResource(shader, stage.suffix()));
    }

    /**
     * Resolves SPIR-V for a shader stage, preferring a precompiled {@code .spv}
     * binary and falling back to compiling streamed GLSL at runtime.
     *
     * <p>This is the fast-path/fallback the Vulkan backend drives from: a stage
     * shipped as {@code .spv} is loaded directly, while a stage shipped as GLSL
     * is compiled once via {@code cache} and reused thereafter. Both forms are
     * resolved through the active-pack-then-built-in order.
     *
     * @param shader the logical shader identifier.
     * @param stage  the pipeline stage to resolve.
     * @param cache  the runtime compiler cache used for the GLSL fallback.
     * @return a direct, native-ordered buffer holding the SPIR-V words.
     * @throws RenderInitException if neither form exists, or if compilation fails.
     */
    public ByteBuffer resolveSpirv(Identifier shader, ShaderStage stage, ShaderCompilerCache cache) {
        if (hasSpirv(shader, stage)) {
            return loadSpirv(shader, stage);
        }
        if (!exists(toShaderResource(shader, stage.suffix()))) {
            throw new RenderInitException(
                    "[Shaders] - Error - No source provides shader " + shader + " " + stage
                            + " as either a precompiled " + SPIRV_SUFFIX + " binary or GLSL "
                            + "(checked active pack '" + activePackName() + "' and engine built-ins)");
        }
        String glslSource = loadGlsl(shader, stage);
        return cache.getOrCompile(shader, stage, glslSource);
    }

    // ===============================================================
    // Source Resolution Helpers
    // ===============================================================

    /**
     * Builds the concrete resource identifier for a shader stage by appending the
     * given suffix to the logical shader's path, preserving the namespace. The
     * result resolves under the {@code shaders/} root.
     *
     * @param shader the logical shader identifier.
     * @param suffix the suffix to append (stage + optional {@code .spv}).
     * @return the concrete resource identifier.
     */
    private Identifier toShaderResource(Identifier shader, String suffix) {
        return Identifier.of(shader.getNamespace(), shader.getPath() + suffix);
    }

    /**
     * Returns whether a shader resource exists in the active pack or, failing
     * that, on the engine's built-in classpath.
     *
     * @param resourceId the concrete shader resource identifier.
     * @return {@code true} if the resource is resolvable.
     */
    private boolean exists(Identifier resourceId) {
        if (activePack != null
                && activePack.hasResourcesUnder(ShaderPackResolver.SHADER_ROOT)
                && activePack.containsResource(ShaderPackResolver.SHADER_ROOT, resourceId)) {
            return true;
        }
        return builtinLoader.getResource(
                resourceId.getResourcePath(ShaderPackResolver.SHADER_ROOT)) != null;
    }

    /**
     * Opens a shader resource, preferring the active pack and falling back to the
     * engine's built-in classpath shaders, throwing if neither provides it.
     *
     * @param resourceId the concrete shader resource identifier.
     * @return an open stream to the resource.
     * @throws IOException          if the underlying source cannot be read.
     * @throws RenderInitException  if the resource exists in no source.
     */
    private InputStream openOrThrow(Identifier resourceId) throws IOException {
        if (activePack != null) {
            Optional<InputStream> fromPack =
                    activePack.openResource(ShaderPackResolver.SHADER_ROOT, resourceId);
            if (fromPack.isPresent()) {
                return fromPack.get();
            }
        }
        String classpathPath = resourceId.getResourcePath(ShaderPackResolver.SHADER_ROOT);
        InputStream builtin = builtinLoader.getResourceAsStream(classpathPath);
        if (builtin != null) {
            return builtin;
        }
        throw new RenderInitException(
                "[Shaders] - Error - No source provides shader resource " + resourceId
                        + " (checked active pack '" + activePackName()
                        + "' and engine built-ins at classpath " + classpathPath + ")");
    }

    private String activePackName() {
        return activePack == null ? "<none>" : activePack.name();
    }
}
