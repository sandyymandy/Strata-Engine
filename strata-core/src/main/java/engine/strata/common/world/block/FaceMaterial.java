package engine.strata.common.world.block;

import engine.strata.api.registry.Identifier;

// ===============================================================
// FaceMaterial
// ===============================================================

/**
 * A reusable surface material referenced by one or more block faces.
 *
 * <p>Albedo is always a texture (identified for bindless resolution). The scalar
 * PBR channels &mdash; metallic, roughness, normal, emissive &mdash; are each a
 * {@link Channel} that is <em>either</em> a texture or a constant value, exactly
 * the texture-or-float model from the original engine. A grass block, for
 * instance, defines three of these (top, side, bottom) and assigns them across
 * its six faces via {@link BlockMaterial}.
 *
 * <p>Surface height is a plain texture identifier rather than a {@link Channel}:
 * a displacement field only has meaning as an image, so there is no constant
 * form. It occupies the slot ambient occlusion used to hold. Authored AO has
 * been dropped in favour of generating occlusion from geometry later, so nothing
 * currently samples the height map either &mdash; it is carried through to the
 * GPU material record and left for the shading work that will consume it.
 *
 * <p>Materials are immutable and built through {@link Builder}. Texture channels
 * carry an {@link Identifier}; the bindless layer resolves each to an integer
 * slot at bake time, after which the GPU material record holds only slots and
 * constants.
 */
public final class FaceMaterial {

    private final Identifier albedo;
    private final Channel metallic;
    private final Channel roughness;
    private final Channel normal;
    private final Identifier height;
    private final Channel emissive;

    private FaceMaterial(Builder b) {
        this.albedo = b.albedo;
        this.metallic = b.metallic;
        this.roughness = b.roughness;
        this.normal = b.normal;
        this.height = b.height;
        this.emissive = b.emissive;
    }

    // ===============================================================
    // Access
    // ===============================================================

    public Identifier albedo() {
        return albedo;
    }

    public Channel metallic() {
        return metallic;
    }

    public Channel roughness() {
        return roughness;
    }

    public Channel normal() {
        return normal;
    }

    /** @return the surface height (displacement) texture, or {@code null} if none. */
    public Identifier height() {
        return height;
    }

    public Channel emissive() {
        return emissive;
    }

    // ===============================================================
    // Channel
    // ===============================================================

    /**
     * A single PBR channel that is either a texture or a constant scalar.
     *
     * <p>{@link #texture(Identifier)} produces a texture-backed channel resolved
     * to a bindless slot at bake time; {@link #constant(float)} produces a flat
     * value with no texture. The two are distinguished by {@link #isTexture()}.
     *
     * @param textureId the texture identifier, or {@code null} for a constant.
     * @param value     the constant value when not a texture.
     */
    public record Channel(Identifier textureId, float value) {

        /** @return a texture-backed channel. */
        public static Channel texture(Identifier textureId) {
            return new Channel(textureId, 0.0f);
        }

        /** @return a constant scalar channel. */
        public static Channel constant(float value) {
            return new Channel(null, value);
        }

        /** @return {@code true} if this channel samples a texture. */
        public boolean isTexture() {
            return textureId != null;
        }
    }

    // ===============================================================
    // Builder
    // ===============================================================

    /**
     * Builds a {@link FaceMaterial}. Albedo is mandatory; unset channels default
     * to sensible constants (non-metallic, mid-roughness, flat normal via a
     * constant marker, no height map, no emission).
     */
    public static final class Builder {

        private final Identifier albedo;
        private Channel metallic = Channel.constant(0.0f);
        private Channel roughness = Channel.constant(0.85f);
        private Channel normal = Channel.constant(0.0f);
        private Identifier height = null;
        private Channel emissive = Channel.constant(0.0f);

        /**
         * @param albedo the mandatory albedo texture identifier.
         */
        public Builder(Identifier albedo) {
            if (albedo == null) {
                throw new IllegalArgumentException(
                        "Albedo texture is required");
            }
            this.albedo = albedo;
        }

        public Builder metallic(Channel channel) {
            this.metallic = channel;
            return this;
        }

        public Builder roughness(Channel channel) {
            this.roughness = channel;
            return this;
        }

        public Builder normal(Channel channel) {
            this.normal = channel;
            return this;
        }

        /**
         * Sets the surface height (displacement) texture. Texture-only by design:
         * a constant height would displace nothing.
         *
         * @param texture the height texture identifier, or {@code null} for none.
         */
        public Builder height(Identifier texture) {
            this.height = texture;
            return this;
        }

        public Builder emissive(Channel channel) {
            this.emissive = channel;
            return this;
        }

        public FaceMaterial build() {
            return new FaceMaterial(this);
        }
    }
}
