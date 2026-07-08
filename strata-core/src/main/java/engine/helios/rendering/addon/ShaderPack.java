package engine.helios.rendering.addon;

import engine.helios.rendering.rendering.shader.ShaderProgramKey;
import engine.strata.api.registry.Identifier;

// ===============================================================
// ShaderPack
// ===============================================================

/**
 * A named set of the deferred pipeline's programmable stages, overridable by
 * addons in the same way Minecraft shader packs replace the vanilla pipeline.
 *
 * <p>The deferred engine has a small, fixed set of pipeline slots: a geometry
 * pass that fills the G-buffer, a lighting pass that shades it, and a present
 * pass that tonemaps to the swapchain. A {@code ShaderPack} names which shader
 * assets fill each slot. Because every slot is a {@link ShaderProgramKey} of
 * addon {@link Identifier Identifiers}, an addon shader pack overrides the look
 * of the engine purely by shipping assets under its {@code shaders/} tree &mdash;
 * the {@code addon/shaders/stuff} convention &mdash; and pointing a pack at them.
 *
 * <p>The engine ships a built-in {@link #DEFAULT} pack in the {@code strata}
 * namespace. Addons may construct their own pack referencing their namespace,
 * and the active pack can be swapped at runtime, driving a shader hot-reload.
 *
 * @param name        a human-readable pack name for logging.
 * @param geometry    the G-buffer geometry-pass program (vertex + fragment).
 * @param lighting    the deferred lighting-pass program (fullscreen + fragment).
 * @param present     the tonemap/present-pass program (fullscreen + fragment).
 */
public record ShaderPack(
        String name,
        ShaderProgramKey geometry,
        ShaderProgramKey lighting,
        ShaderProgramKey present
) {

    public ShaderPack {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("ShaderPack requires a non-blank name");
        }
        if (geometry == null || lighting == null || present == null) {
            throw new IllegalArgumentException(
                    "ShaderPack '" + name + "' must define geometry, lighting and present programs");
        }
    }

    /**
     * The engine's built-in deferred shader pack, resolving to the shipped
     * {@code strata} namespace shaders under {@code shaders/strata/}.
     */
    public static final ShaderPack DEFAULT = new ShaderPack(
            "strata:default",
            new ShaderProgramKey(
                    Identifier.of("strata", "deferred/geometry"),
                    Identifier.of("strata", "deferred/geometry")),
            new ShaderProgramKey(
                    Identifier.of("strata", "deferred/fullscreen"),
                    Identifier.of("strata", "deferred/lighting")),
            new ShaderProgramKey(
                    Identifier.of("strata", "deferred/fullscreen"),
                    Identifier.of("strata", "deferred/present")));
}
