package engine.strata.client.render.entity.model;

import engine.strata.api.registry.Identifier;
import engine.strata.client.render.MaterialRegistry;
import engine.strata.client.render.RenderUtils;
import engine.strata.client.render.entity.format.EntityModelFormatException;
import engine.strata.client.render.entity.format.EntitySkin;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.StrEntityReader;
import engine.strata.client.render.entity.format.StrSkinReader;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.FaceMaterial;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

// ===============================================================
// EntityModelLoader
// ===============================================================

/**
 * Finds an entity model on disk, bakes it, and registers its materials.
 *
 * <p>A model identifier names the geometry and nothing else: {@code
 * strata:models/entities/player} resolves to
 * {@code assets/strata/models/entities/player.strentity}, and its skin to
 * {@code assets/strata/materials/entities/player.strskin} by exchanging one path
 * segment. The geometry does not name its materials &mdash; see
 * {@link #skinFor(Identifier)} for why that reference was removed rather than
 * followed.
 *
 * <h2>Loading happens before the material table is baked</h2>
 *
 * <p>Materials are handed indices by the shared {@link MaterialRegistry} and
 * packed into one GPU buffer at {@code bake()}. Anything registering afterwards
 * gets an index the GPU never received, so entity models are loaded during
 * material baking alongside blocks and the debug overlay &mdash; the same
 * constraint the debug renderer already documents. A model discovered later
 * needs a rebake path, which is deferred until something actually loads one.
 *
 * <p>Results are cached by identifier: three hundred players share one model,
 * and reading and baking it once is the difference between a load and a stall.
 */
public final class EntityModelLoader {

    private static final Logger LOG = CoreLogger.get(EntityModelLoader.class);

    /** Where models live, and where their skins live, under an asset namespace. */
    private static final String MODEL_PREFIX = "models/";
    private static final String MATERIAL_PREFIX = "materials/";

    private final MaterialRegistry materials;
    private final Map<Identifier, EntityAsset> cache = new HashMap<>();

    /**
     * What each model's bones are for, when it is not the default.
     *
     * <p>Set in code rather than read from a file. A rig is three bone names and
     * three numbers; a format, a schema, a version and a loader to carry them
     * would be more machinery than the thing it describes, and one more file for
     * an artist to keep in step with the model.
     */
    private final Map<Identifier, EntityRig> rigs = new HashMap<>();

    /**
     * Identifiers already attempted and failed, so a missing model produces one
     * log line rather than one per frame per entity.
     */
    private final Map<Identifier, Boolean> failed = new HashMap<>();

    public EntityModelLoader(MaterialRegistry materials) {
        this.materials = materials;
    }

    // ===============================================================
    // Loading
    // ===============================================================

    /**
     * Loads a model, or returns the one already loaded.
     *
     * @param modelId the model's identifier, without a file extension.
     * @return the loaded asset, or {@code null} when it could not be loaded.
     */
    public EntityAsset load(Identifier modelId) {
        return load(modelId, null);
    }

    /**
     * Loads a model wearing a specific skin.
     *
     * <p>The overload that exists so a model is not married to one set of
     * textures. Nothing calls it yet; it is what per-player skins will use, and
     * it costs one parameter now against a redesign later.
     *
     * @param modelId the model's identifier, without a file extension.
     * @param skinId  the skin to wear, or {@code null} to derive one from the model.
     * @return the loaded asset, or {@code null} when it could not be loaded.
     */
    public EntityAsset load(Identifier modelId, Identifier skinId) {
        Identifier cacheKey = skinId == null ? modelId
                : Identifier.of(modelId.getNamespace(), modelId.getPath() + "#" + skinId);
        EntityAsset cached = cache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        if (failed.containsKey(cacheKey)) {
            return null;
        }

        try {
            EntityAsset asset = read(modelId, skinId);
            cache.put(cacheKey, asset);
            LOG.info("Loaded entity model {} ({} triangles, {} bones, {} texture(s))",
                    modelId, asset.model().triangleCount(),
                    asset.model().skeleton().size(), asset.model().textures().size());
            return asset;
        } catch (RuntimeException e) {
            /*
             * A model that will not load is reported once and then not drawn. Failing the
             * whole client over one asset would make a broken texture path fatal, and
             * retrying every frame would bury the one line that says what is wrong.
             */
            failed.put(cacheKey, Boolean.TRUE);
            LOG.error("Entity model {} could not be loaded; entities using it will not draw",
                    modelId, e);
            return null;
        }
    }

    private EntityAsset read(Identifier modelId, Identifier skinId) {
        Identifier modelFile = Identifier.of(modelId.getNamespace(), modelId.getPath() + ".strentity");
        RawModel raw;
        try (InputStream stream = RenderUtils.openAsset(modelFile)) {
            if (stream == null) {
                throw new EntityModelFormatException("\"" + modelFile
                        + "\" was not found under assets/");
            }
            raw = StrEntityReader.read(stream, modelFile.toString());
        } catch (EntityModelFormatException e) {
            throw e;
        } catch (Exception e) {
            throw new EntityModelFormatException("\"" + modelFile + "\" could not be opened", e);
        }

        EntityModel model = ModelBaker.bake(raw, modelFile.toString());
        EntitySkin skin = readSkin(modelId, skinId);
        EntityRig rig = rigOf(modelId);

        Skeleton skeleton = model.skeleton();
        int headBone = skeleton.indexOf(rig.headBone());
        if (headBone < 0) {
            /*
             * Not an error. A model with no bone by that name simply does not turn to
             * look at anything, which is the right behaviour for a crate and worth one
             * line for a character that was expected to have one.
             */
            LOG.info("Model {} has no '{}' bone; it will not turn to look",
                    modelId, rig.headBone());
        }

        /*
         * Both fall back to the head, which is where the camera used to be and what the
         * first-person cut used to take. A model that names neither behaves as it did
         * before any of this was data.
         */
        int cameraBone = boneOr(skeleton, rig.cameraBone(), headBone, modelId,
                "carry the camera");
        int hiddenBone = boneOr(skeleton, rig.firstPersonHiddenBone(), headBone, modelId,
                "hide in first person");

        return new EntityAsset(
                modelId, model, skin, registerMaterials(model, skin, modelId),
                headBone, cameraBone, hiddenBone, rig);
    }

    /**
     * Resolves one of the rig's named bones, saying so once when it is not there.
     *
     * @param fallback what to use instead, normally the head bone.
     * @param role     what the bone would have done, for the log line.
     */
    static int boneOr(Skeleton skeleton, String name, int fallback,
                      Identifier modelId, String role) {
        int bone = skeleton.indexOf(name);
        if (bone >= 0) {
            return bone;
        }
        LOG.info("Model {} has no '{}' bone to {}; falling back to '{}'",
                modelId, name, role,
                fallback >= 0 ? skeleton.bone(fallback).name() : "nothing");
        return fallback;
    }

    /**
     * Declares what a model's bones are for, overriding {@link EntityRig#DEFAULT}
     * for one model.
     *
     * <p>Must be called before the model is loaded; a rig set afterwards does not
     * disturb an asset already in the cache, because the bone indices were
     * resolved against it once and are not re-resolved per frame.
     *
     * @param modelId the model this applies to.
     * @param rig     what its bones are for.
     */
    public void useRig(Identifier modelId, EntityRig rig) {
        rigs.put(modelId, rig);
    }

    /** @return the rig declared for a model, or {@link EntityRig#DEFAULT}. */
    public EntityRig rigOf(Identifier modelId) {
        return rigs.getOrDefault(modelId, EntityRig.DEFAULT);
    }

    /**
     * The skin a model wears, resolved from the model's own identifier.
     *
     * <pre>
     *   strata:models/entities/player  &rarr;  strata:materials/entities/player.strskin
     * </pre>
     *
     * <p>The geometry is <em>not</em> asked. A v4.0 file does carry the identifier
     * of the skin it was exported beside, and using it was a mistake in two
     * directions: renaming a model left it asking for a file under its old name,
     * with the geometry reading and baking perfectly and then being discarded
     * whole because a sibling file was spelled differently; and a model welded to
     * one skin at export time can never wear a second, which is exactly what
     * per-player skins will need. So the reference is read, recorded, and ignored,
     * and newer exports do not write one at all.
     *
     * @param modelId the model being loaded.
     * @param skinId  an explicit skin to wear, or {@code null} to derive one.
     */
    private EntitySkin readSkin(Identifier modelId, Identifier skinId) {
        Identifier resolved = skinId != null ? skinId : skinFor(modelId);
        Identifier skinFile = Identifier.of(
                resolved.getNamespace(), resolved.getPath() + ".strskin");

        try (InputStream stream = RenderUtils.openAsset(skinFile)) {
            if (stream == null) {
                throw new EntityModelFormatException("\"" + modelId + "\" has no skin: \""
                        + skinFile + "\" was not found under assets/. A model's skin is"
                        + " resolved from its own identifier, so the two must be named alike");
            }
            return StrSkinReader.read(stream, skinFile.toString());
        } catch (EntityModelFormatException e) {
            throw e;
        } catch (Exception e) {
            throw new EntityModelFormatException("\"" + skinFile + "\" could not be opened", e);
        }
    }

    /**
     * The skin identifier a model wears by default: the same path with
     * {@code models/} exchanged for {@code materials/}.
     *
     * <p>A convention rather than a stored reference, so that renaming a model
     * renames its skin with it and neither file has to know the other's name. A
     * path not under {@code models/} simply gains the {@code materials/} prefix,
     * which keeps the rule total rather than leaving a case that silently resolves
     * to something surprising.
     *
     * @param modelId the model's identifier.
     * @return the skin identifier, without a file extension.
     */
    public static Identifier skinFor(Identifier modelId) {
        String path = modelId.getPath();
        String materials = path.startsWith(MODEL_PREFIX)
                ? MATERIAL_PREFIX + path.substring(MODEL_PREFIX.length())
                : MATERIAL_PREFIX + path;
        return Identifier.of(modelId.getNamespace(), materials);
    }

    /**
     * Registers one bindless material per texture slot.
     *
     * <p>Albedo only for now: a skin's PBR material block is not resolved yet, so
     * every slot becomes a plain textured surface with the builder's default
     * roughness. That is the honest rendering of what is currently read, rather
     * than inventing channel values the skin did not give.
     */
    private int[] registerMaterials(EntityModel model, EntitySkin skin, Identifier modelId) {
        int[] indices = new int[model.textures().size()];
        for (int i = 0; i < indices.length; i++) {
            EntityModel.TextureSlot slot = model.textures().get(i);
            EntitySkin.SkinTexture texture = skin.texture(slot.name());
            if (texture == null) {
                throw new EntityModelFormatException("\"" + modelId + "\" uses texture \""
                        + slot.name() + "\", which its skin does not declare");
            }
            if (texture.width() != slot.width() || texture.height() != slot.height()) {
                /*
                 * UVs were normalised by the model's own record, so a skin that disagrees
                 * means every coordinate is scaled by the ratio between two images —
                 * geometry that is the right shape and textured wrongly all over.
                 */
                LOG.warn("Texture '{}' of {} is {}x{} in the model and {}x{} in the skin; "
                                + "UVs were normalised by the model's size",
                        slot.name(), modelId, slot.width(), slot.height(),
                        texture.width(), texture.height());
            }
            indices[i] = materials.register(
                    new FaceMaterial.Builder(texture.path()).build());
        }
        return indices;
    }

}
