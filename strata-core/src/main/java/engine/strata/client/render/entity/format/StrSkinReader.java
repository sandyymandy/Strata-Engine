package engine.strata.client.render.entity.format;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataFormatException;
import engine.strata.api.data.DataJson;
import engine.strata.api.data.schema.DataSchema;
import engine.strata.api.registry.Identifier;
import engine.strata.client.render.entity.format.EntitySkin.SkinTexture;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

// ===============================================================
// StrSkinReader
// ===============================================================

/**
 * Reads a {@code .strskin} file: the texture and material set a model wears.
 *
 * <p>JSON rather than binary, unlike the geometry beside it, and deliberately:
 * a skin is small, is read and edited by people, and is the file somebody
 * retextures. Geometry is neither.
 *
 * <pre>
 * {
 *   "id": "strata:base_character",
 *   "format_version": 3,
 *   "textures": {
 *     "skin.png": {
 *       "path": "strata:textures/entities/base_character/skin.png",
 *       "width": 128, "height": 128,
 *       "translucent": true, "render_priority": 2
 *     }
 *   }
 * }
 * </pre>
 *
 * <p>The shape is declared as a {@link DataSchema} rather than checked field by field, so
 * the file is judged in one pass, every mistake in it is reported at once, and what a skin
 * may contain is something Java can be asked rather than something only this class knows.
 *
 * <h2>What is not read yet</h2>
 *
 * <p>A skin may also carry a {@code materials} block, giving a texture full PBR
 * channels rather than an albedo alone. The schema knows the block exists and carries it
 * through untouched; nothing resolves it yet. The models in hand use plain textures, and
 * resolving channels the renderer would then ignore is work with nothing to check it
 * against. A model that needs it says so in the log rather than quietly rendering flat.
 */
public final class StrSkinReader {

    private static final Logger LOG = CoreLogger.get(StrSkinReader.class);

    /** One texture slot. The path is required: a slot without one names nothing. */
    private static final DataSchema TEXTURE = DataSchema.of("skin texture")
            .name("path")
            .whole("width", 0)
            .whole("height", 0)
            .flag("translucent", false)
            .whole("render_priority", 0)
            .build();

    private static final DataSchema SKIN = DataSchema.of("skin")
            .version(AssetVersion.ENTITY_SKIN)
            .optionalText("id")
            .map("textures", TEXTURE)
            .any("materials")
            .build();

    private StrSkinReader() {
    }

    /**
     * Reads a skin from a stream, closing it.
     *
     * @param stream the file's bytes.
     * @param source the file's name or path, quoted in any error.
     * @return the parsed skin.
     * @throws EntityModelFormatException if it is not a readable skin.
     */
    public static EntitySkin read(InputStream stream, String source) {
        DataContainer file;
        try {
            file = SKIN.read(DataJson.parse(stream, source), source);
        } catch (DataFormatException notASkin) {
            throw new EntityModelFormatException(notASkin.getMessage(), notASkin);
        }

        for (String key : SKIN.unknown(file)) {
            LOG.warn("\"{}\" declares \"{}\", which no version of this format reads",
                    source, key);
        }

        DataContainer textures = file.getCompound("textures");
        Map<String, SkinTexture> slots = new LinkedHashMap<>();
        for (String slot : textures.keys()) {
            if (DataContainer.isReserved(slot)) {
                continue;
            }
            slots.put(slot, readTexture(textures.getCompound(slot)));
        }

        if (file.contains("materials")) {
            LOG.warn("Skin {} declares PBR materials, which are not resolved yet; "
                    + "its textures will be sampled as albedo alone", source);
        }

        int version = file.getInt(DataSchema.VERSION_KEY, AssetVersion.ENTITY_SKIN.current());
        String id = file.getString("id", source);
        LOG.debug("Read skin {} ({} texture(s))", id, slots.size());
        return new EntitySkin(id, version, Map.copyOf(slots));
    }

    /**
     * Reads one texture slot. Every optional key is present by the time this runs, which
     * is the whole point of reading through the schema: there is nothing left to decide.
     */
    private static SkinTexture readTexture(DataContainer texture) {
        return new SkinTexture(
                Identifier.of(texture.getString("path")),
                texture.getInt("width"),
                texture.getInt("height"),
                texture.getBoolean("translucent"),
                texture.getInt("render_priority"));
    }
}
