package engine.helios.rendering.rendering.pbr;

import engine.strata.api.registry.Identifier;
import org.joml.Vector4f;

// ===============================================================
// PbrMaterial
// ===============================================================

/**
 * A metallic-roughness PBR material, described purely by asset
 * {@link Identifier Identifiers} and scalar factors.
 *
 * <p>Every texture is referenced by identifier and resolved lazily through the
 * addon virtual filesystem, so a material is a lightweight, immutable value
 * that Strata Core can build without touching the GPU. Helios resolves the
 * identifiers to streamed texture bytes and uploads them on demand, caching by
 * identifier.
 *
 * <p>Texture identifiers follow the standard addon asset convention and resolve
 * to {@code assets/<namespace>/<path>}. Any {@code null} texture slot falls back
 * to a Helios-provided default (flat white albedo, flat normal, no displacement,
 * etc.), with the corresponding scalar factor still applied.
 *
 * <p>Materials carry a surface height map rather than authored ambient occlusion,
 * matching the block material path: occlusion is to be derived from geometry
 * instead of shipped per texture. Nothing samples the height map yet.
 *
 * @param albedo             base-color texture, or {@code null} for a flat factor.
 * @param normal             tangent-space normal map, or {@code null} for a flat normal.
 * @param metallicRoughness  packed metallic (B) / roughness (G) texture, or {@code null}.
 * @param height             surface height/displacement map, or {@code null} for none.
 * @param emissive           emissive texture, or {@code null} for no emission.
 * @param albedoFactor       multiplied into albedo (RGBA), default opaque white.
 * @param metallicFactor     scalar multiplied into sampled metallic, in {@code [0,1]}.
 * @param roughnessFactor    scalar multiplied into sampled roughness, in {@code [0,1]}.
 * @param emissiveFactor     multiplied into emissive (RGB in xyz, strength in w).
 * @param alphaCutout        if {@code > 0}, fragments below this alpha are discarded.
 */
public record PbrMaterial(
        Identifier albedo,
        Identifier normal,
        Identifier metallicRoughness,
        Identifier height,
        Identifier emissive,
        Vector4f albedoFactor,
        float metallicFactor,
        float roughnessFactor,
        Vector4f emissiveFactor,
        float alphaCutout
) {

    /**
     * Defensive-copies mutable vector factors and clamps scalar factors so a
     * material can never carry out-of-range values into the shader.
     */
    public PbrMaterial {
        albedoFactor = albedoFactor == null
                ? new Vector4f(1.0f, 1.0f, 1.0f, 1.0f)
                : new Vector4f(albedoFactor);
        emissiveFactor = emissiveFactor == null
                ? new Vector4f(0.0f, 0.0f, 0.0f, 0.0f)
                : new Vector4f(emissiveFactor);
        metallicFactor = clamp01(metallicFactor);
        roughnessFactor = clamp01(roughnessFactor);
    }

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : Math.min(v, 1.0f);
    }

    /**
     * Builds a simple opaque material from a single albedo texture with default
     * dielectric surface response (fully rough, non-metallic).
     *
     * @param albedo the base-color texture identifier.
     * @return an opaque, dielectric material.
     */
    public static PbrMaterial ofAlbedo(Identifier albedo) {
        return new PbrMaterial(
                albedo, null, null, null, null,
                new Vector4f(1.0f, 1.0f, 1.0f, 1.0f),
                0.0f, 1.0f,
                new Vector4f(0.0f, 0.0f, 0.0f, 0.0f),
                0.0f);
    }

    /**
     * @return {@code true} if this material uses alpha-cutout (masked) rendering.
     */
    public boolean isCutout() {
        return alphaCutout > 0.0f;
    }
}
