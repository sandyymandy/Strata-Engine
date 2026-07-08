package engine.helios.rendering.rendering.shader;

import engine.strata.api.registry.Identifier;

// ===============================================================
// ShaderProgramKey
// ===============================================================

/**
 * Immutable cache key identifying a shader program by its source assets.
 *
 * <p>A deferred pass is defined by a vertex + fragment pair, both resolved from
 * the addon virtual filesystem via {@link ShaderSourceProvider}. Using the pair
 * of {@link Identifier Identifiers} as a key lets the engine dedupe identical
 * pipeline builds and lets a shader-pack hot-swap re-resolve every program by
 * simply re-running its key through the (now updated) resource manager.
 *
 * @param vertex   the logical identifier of the vertex shader.
 * @param fragment the logical identifier of the fragment shader.
 */
public record ShaderProgramKey(Identifier vertex, Identifier fragment) {

    public ShaderProgramKey {
        if (vertex == null || fragment == null) {
            throw new IllegalArgumentException(
                    "ShaderProgramKey requires both a vertex and fragment identifier");
        }
    }

    /**
     * Convenience factory from string identifiers, parsed via
     * {@link Identifier#of(String)}.
     *
     * @param vertex   the vertex shader identifier string.
     * @param fragment the fragment shader identifier string.
     * @return a program key.
     */
    public static ShaderProgramKey of(String vertex, String fragment) {
        return new ShaderProgramKey(Identifier.of(vertex), Identifier.of(fragment));
    }
}
