package engine.helios.rendering.shader;

import engine.helios.util.HeliosLog;
import engine.helios.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import org.lwjgl.util.shaderc.Shaderc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.lwjgl.util.shaderc.Shaderc.*;

// ===============================================================
// ShaderCompilerCache
// ===============================================================

/**
 * Compiles GLSL shader sources to SPIR-V at runtime via {@code shaderc} and
 * caches the result, in memory and on disk, keyed by the source's own content.
 *
 * <p>This is what lets an addon shader pack ship plain {@code .vert}/{@code
 * .frag} text &mdash; exactly like a Minecraft shader pack &mdash; with no
 * compile toolchain of its own. The first time a stage is requested, Helios
 * compiles it via {@code shaderc} and writes the SPIR-V to the cache
 * directory; every subsequent load (including across engine restarts) is a
 * disk read instead of a compile.
 *
 * <p>The cache key is derived from the shader identifier, stage, and a SHA-256
 * hash of the GLSL source text itself, so editing a shader pack's {@code
 * .frag} file automatically invalidates the stale cache entry &mdash; no
 * version bump or manual cache-clear is required.
 *
 * <p>Compilation failures are fatal and fail fast: a broken shader pack should
 * never silently fall back to a stale binary or a default shader.
 */
public final class ShaderCompilerCache {

    private static final HeliosLog LOG = HeliosLog.of("ShaderCompiler");

    private final Path cacheDirectory;
    private final long compiler;
    private final Map<String, ByteBuffer> memoryCache = new ConcurrentHashMap<>();

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a compiler cache backed by a disk directory.
     *
     * <p>The directory is created if absent. Per the engine's file-system
     * separation directive, the caller is responsible for resolving this path
     * dynamically through its own context-bound structures (e.g. an instance's
     * cache subdirectory) rather than this class hardcoding a location.
     *
     * @param cacheDirectory the directory SPIR-V binaries are cached under.
     * @throws RenderInitException if the directory cannot be created or the
     *                             {@code shaderc} compiler fails to initialize.
     */
    public ShaderCompilerCache(Path cacheDirectory) {
        if (cacheDirectory == null) {
            throw new RenderInitException(
                    "[ShaderCompiler] - Error - A cache directory Path is required; "
                            + "bind one via the instance's context-managed file system");
        }
        try {
            Files.createDirectories(cacheDirectory);
        } catch (IOException e) {
            throw new RenderInitException(
                    "[ShaderCompiler] - Error - Could not create shader cache directory "
                            + cacheDirectory, e);
        }
        this.cacheDirectory = cacheDirectory;

        this.compiler = shaderc_compiler_initialize();
        if (compiler == 0L) {
            throw new RenderInitException(
                    "[ShaderCompiler] - Error - shaderc_compiler_initialize returned NULL; "
                            + "the shaderc native library failed to load");
        }

        LOG.status("Init", "Shader compiler cache ready at {}", cacheDirectory);
    }

    // ===============================================================
    // Compilation
    // ===============================================================

    /**
     * Returns SPIR-V for the given GLSL source, compiling and caching it on
     * first request and reusing the cached binary thereafter.
     *
     * <p>Resolution order: in-memory cache, then on-disk cache, then a fresh
     * {@code shaderc} compile (which populates both caches for next time).
     *
     * @param shader     the logical shader identifier, used only for cache
     *                   naming and error messages.
     * @param stage      the pipeline stage being compiled.
     * @param glslSource the GLSL source text streamed from the addon pack.
     * @return a direct, native-ordered buffer holding the SPIR-V words.
     * @throws RenderInitException if compilation fails.
     */
    public ByteBuffer getOrCompile(Identifier shader, ShaderStage stage, String glslSource) {
        String key = cacheKey(shader, stage, glslSource);

        ByteBuffer cached = memoryCache.get(key);
        if (cached != null) {
            return cached.duplicate().order(ByteOrder.nativeOrder());
        }

        Path diskEntry = cacheDirectory.resolve(key + ".spv");
        if (Files.isRegularFile(diskEntry)) {
            ByteBuffer fromDisk = readFromDisk(diskEntry, shader, stage);
            memoryCache.put(key, fromDisk);
            LOG.debug("Cache", "Loaded cached SPIR-V for {} {} from disk", shader, stage);
            return fromDisk.duplicate().order(ByteOrder.nativeOrder());
        }

        ByteBuffer compiled = compile(shader, stage, glslSource);
        writeToDisk(diskEntry, compiled, shader, stage);
        memoryCache.put(key, compiled);
        return compiled.duplicate().order(ByteOrder.nativeOrder());
    }

    /**
     * Invokes {@code shaderc} to compile GLSL source into SPIR-V.
     *
     * @param shader     the logical shader identifier (for diagnostics).
     * @param stage      the pipeline stage, mapped to a {@code shaderc_shader_kind}.
     * @param glslSource the GLSL source text.
     * @return a direct, native-ordered buffer holding the compiled SPIR-V.
     * @throws RenderInitException if {@code shaderc} reports a compile error.
     */
    private ByteBuffer compile(Identifier shader, ShaderStage stage, String glslSource) {
        String fileName = shader + stage.suffix();
        long result = shaderc_compile_into_spv(
                compiler,
                glslSource,
                shadercKind(stage),
                fileName,
                "main",
                0L);

        try {
            int status = shaderc_result_get_compilation_status(result);
            if (status != shaderc_compilation_status_success) {
                String message = shaderc_result_get_error_message(result);
                throw new RenderInitException(
                        "[ShaderCompiler] - Error - Failed to compile " + fileName
                                + " (status " + status + "): " + message);
            }

            long length = shaderc_result_get_length(result);
            ByteBuffer spirv = shaderc_result_get_bytes(result);
            if (spirv == null || length == 0) {
                throw new RenderInitException(
                        "[ShaderCompiler] - Error - shaderc produced empty SPIR-V for " + fileName);
            }

            ByteBuffer owned = ByteBuffer.allocateDirect((int) length)
                    .order(ByteOrder.nativeOrder());
            owned.put(spirv.duplicate());
            owned.flip();

            LOG.status("Compile", "Compiled {} to {} bytes of SPIR-V", fileName, length);
            return owned;
        } finally {
            shaderc_result_release(result);
        }
    }

    private int shadercKind(ShaderStage stage) {
        return switch (stage) {
            case VERTEX -> shaderc_vertex_shader;
            case FRAGMENT -> shaderc_fragment_shader;
            case COMPUTE -> shaderc_compute_shader;
        };
    }

    // ===============================================================
    // Disk Cache
    // ===============================================================

    private ByteBuffer readFromDisk(Path entry, Identifier shader, ShaderStage stage) {
        try {
            byte[] bytes = Files.readAllBytes(entry);
            ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length)
                    .order(ByteOrder.nativeOrder());
            buffer.put(bytes);
            buffer.flip();
            return buffer;
        } catch (IOException e) {
            throw new RenderInitException(
                    "[ShaderCompiler] - Error - Failed to read cached SPIR-V for "
                            + shader + " " + stage + " from " + entry, e);
        }
    }

    private void writeToDisk(Path entry, ByteBuffer spirv, Identifier shader, ShaderStage stage) {
        try {
            byte[] bytes = new byte[spirv.remaining()];
            spirv.duplicate().get(bytes);
            Files.write(entry, bytes);
            LOG.debug("Cache", "Cached compiled SPIR-V for {} {} at {}", shader, stage, entry);
        } catch (IOException e) {
            /*
             * A failure to persist the cache entry does not invalidate the
             * compile that already succeeded; log and continue so the frame
             * currently in flight is unaffected. The next request simply
             * recompiles rather than reading a disk entry.
             */
            LOG.warn("Cache", "Could not persist SPIR-V cache entry {} for {} {}: {}",
                    entry, shader, stage, e.getMessage());
        }
    }

    // ===============================================================
    // Cache Key
    // ===============================================================

    /**
     * Derives a stable, filesystem-safe cache key from the shader identifier,
     * stage, and a SHA-256 digest of the source text, so any edit to the
     * source produces a different key and therefore a cache miss.
     *
     * @param shader     the logical shader identifier.
     * @param stage      the pipeline stage.
     * @param glslSource the GLSL source text being compiled.
     * @return a filesystem-safe cache key string.
     */
    private String cacheKey(Identifier shader, ShaderStage stage, String glslSource) {
        String safeName = (shader.getNamespace() + "_" + shader.getPath())
                .replace('/', '_')
                .replace(':', '_');
        return safeName + "-" + stage.name().toLowerCase() + "-" + sha256(glslSource);
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new RenderInitException(
                    "[ShaderCompiler] - Error - SHA-256 is unavailable on this JVM", e);
        }
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    /**
     * Releases the underlying {@code shaderc} compiler instance and clears the
     * in-memory cache. Disk-cached entries are left in place for the next run.
     */
    public void close() {
        memoryCache.clear();
        if (compiler != 0L) {
            shaderc_compiler_release(compiler);
        }
        LOG.status("Shutdown", "Shader compiler cache released");
    }
}
