package engine.strata.client.render.entity.format;

import engine.strata.api.registry.Identifier;

import java.util.Map;

// ===============================================================
// EntitySkin
// ===============================================================

/**
 * A parsed {@code .strskin}: what a model's texture slots actually point at.
 *
 * <p>A {@code .strentity} names its textures only by key &mdash; {@code skin.png},
 * {@code mouth.png} &mdash; and carries no path, no material and no idea where
 * the pixels are. The skin is what resolves them, and it is a separate file so
 * that one can be re-authored, or swapped for another, without touching a single
 * byte of geometry.
 *
 * @param id       the skin's own identifier.
 * @param version  the skin's format version.
 * @param textures every texture slot, by the key the model's records use.
 */
public record EntitySkin(
        String id,
        int version,
        Map<String, SkinTexture> textures) {

    /**
     * Looks a texture up by the key a model's texture record names.
     *
     * @param key the texture key.
     * @return the slot, or {@code null} when the skin does not declare it.
     */
    public SkinTexture texture(String key) {
        return textures.get(key);
    }

    /**
     * One texture the skin declares.
     *
     * <p>The declared size is kept even though the model's own texture record
     * carries one too: the two disagreeing means UVs were authored against a
     * different image than the one that will be sampled, which produces geometry
     * that looks right and is textured wrongly everywhere.
     *
     * @param path           where the image lives, as a resource identifier.
     * @param width          declared width in pixels.
     * @param height         declared height in pixels.
     * @param translucent    whether the exporter saw any pixel with partial alpha.
     *                       Note that this conflates cutout with translucency: a
     *                       mask whose alpha is only ever 0 or 255 sets it too,
     *                       and such a texture belongs in the opaque pass with an
     *                       alpha test rather than in a sorted one.
     * @param renderPriority the draw order the author gave it, lowest first.
     */
    public record SkinTexture(
            Identifier path,
            int width,
            int height,
            boolean translucent,
            int renderPriority) {
    }
}
