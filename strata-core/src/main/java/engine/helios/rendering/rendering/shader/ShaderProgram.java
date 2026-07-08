package engine.helios.rendering.rendering.shader;

// ===============================================================
// ShaderProgram
// ===============================================================

/**
 * Opaque handle to a compiled and linked GPU shader program.
 *
 * <p>A program bundles the {@code VkShaderModule}s and the pipeline object the
 * backend built from a set of {@link ShaderStage} sources. Strata Core never
 * inspects the internals; it only references programs by handle when configuring
 * render passes, and disposes them at shutdown or hot-swap.
 *
 * <p>Programs are produced by the render engine from a {@link ShaderProgramKey}
 * so that identical requests share one compiled pipeline, and a shader-pack
 * reload can rebuild all programs by re-resolving their keys against the updated
 * addon virtual filesystem.
 */
public interface ShaderProgram {

    /**
     * @return the key this program was built from, identifying its source assets.
     */
    ShaderProgramKey key();

    /**
     * @return {@code true} if the program's GPU resources are still allocated.
     */
    boolean isAlive();

    /**
     * Frees the program's GPU resources. Idempotent; render thread only.
     */
    void dispose();
}
