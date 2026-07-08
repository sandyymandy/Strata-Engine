package engine.helios.rendering.rendering.shader;

// ===============================================================
// ShaderStage
// ===============================================================

/**
 * The programmable pipeline stages Helios compiles and links.
 *
 * <p>Each stage maps to a Vulkan {@code VkShaderStageFlagBits} inside the
 * backend and to a conventional file suffix inside the addon virtual
 * filesystem. The deferred engine uses only vertex/fragment stages for its
 * geometry, lighting, and present passes, plus an optional compute stage
 * reserved for future GPU-driven culling.
 */
public enum ShaderStage {

    /** Vertex stage; addon suffix {@code .vert}. */
    VERTEX(".vert"),

    /** Fragment stage; addon suffix {@code .frag}. */
    FRAGMENT(".frag"),

    /** Compute stage; addon suffix {@code .comp}. */
    COMPUTE(".comp");

    private final String suffix;

    ShaderStage(String suffix) {
        this.suffix = suffix;
    }

    /**
     * @return the conventional source-file suffix for this stage.
     */
    public String suffix() {
        return suffix;
    }
}
