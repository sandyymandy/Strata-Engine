    package engine.strata.core.world.block.model;

import engine.strata.api.registry.Identifier;
import engine.strata.core.world.block.BlockMaterial;
import engine.strata.core.world.block.FaceMaterial;

// ===============================================================
// BlockModelMaterial
// ===============================================================

/**
 * Bridges a resolved {@link BlockModel} onto the engine's bindless PBR material
 * system.
 *
 * <p>The original engine's block models describe geometry plus a single texture
 * per face. This engine is a deferred PBR renderer, where each face is a full
 * {@link FaceMaterial} carrying an albedo texture and metallic, roughness,
 * normal, ambient-occlusion, and emissive channels. This class performs the
 * adaptation: the model's per-face resolved texture becomes the face's
 * <em>albedo</em>, and the PBR channels take the {@link FaceMaterial.Builder}
 * defaults (non-metallic, mid-high roughness suited to terrain, flat normal).
 * A model that wants to drive the PBR channels can be extended later without
 * touching the mesher or the material buffer.
 *
 * <p>Only the per-face texture assignment is consumed here; element geometry
 * ({@link BlockModel.Element}) is not yet read, because the chunk mesher emits
 * full cubes. Arbitrary model geometry is a later step that belongs in the
 * mesher, not in this material bridge.
 */
public final class BlockModelMaterial {

    /** Terrain-appropriate default roughness for a model-derived face. */
    private static final float DEFAULT_ROUGHNESS = 0.9f;

    private BlockModelMaterial() {
    }

    // ===============================================================
    // Model → BlockMaterial
    // ===============================================================

    /**
     * Builds a {@link BlockMaterial} from a fully resolved model by reading the
     * texture assigned to each of the six cube faces.
     *
     * <p>The model's first element supplies the face textures (the common case
     * for cube archetypes). Each mesher face is matched to the corresponding
     * {@link BlockModel.Face}; a face the model does not define falls back to the
     * missing texture so it is visibly wrong rather than silently skipped.
     *
     * @param model a resolved model (see {@link BlockModel#isResolved()}).
     * @return the assembled per-face PBR material.
     */
    public static BlockMaterial fromModel(BlockModel model) {
        FaceMaterial[] faces = new FaceMaterial[BlockMaterial.FACE_COUNT];
        faces[BlockMaterial.FACE_UP] = faceMaterial(model, BlockModel.Face.UP);
        faces[BlockMaterial.FACE_DOWN] = faceMaterial(model, BlockModel.Face.DOWN);
        faces[BlockMaterial.FACE_NORTH] = faceMaterial(model, BlockModel.Face.NORTH);
        faces[BlockMaterial.FACE_SOUTH] = faceMaterial(model, BlockModel.Face.SOUTH);
        faces[BlockMaterial.FACE_WEST] = faceMaterial(model, BlockModel.Face.WEST);
        faces[BlockMaterial.FACE_EAST] = faceMaterial(model, BlockModel.Face.EAST);

        BlockMaterial.Builder builder = BlockMaterial.builder(faces[BlockMaterial.FACE_UP]);
        for (int i = 0; i < BlockMaterial.FACE_COUNT; i++) {
            builder.face(i, faces[i]);
        }
        return builder.build();
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Resolves the texture for a single model face into a PBR {@link FaceMaterial}
     * with that texture as albedo and default PBR channels.
     */
    private static FaceMaterial faceMaterial(BlockModel model, BlockModel.Face face) {
        Identifier texture = textureFor(model, face);
        return new FaceMaterial.Builder(texture)
                .roughness(FaceMaterial.Channel.constant(DEFAULT_ROUGHNESS))
                .build();
    }

    /**
     * Finds the resolved texture identifier for a face by scanning the model's
     * elements for one that declares that face, falling back to the missing
     * texture when none does.
     */
    private static Identifier textureFor(BlockModel model, BlockModel.Face face) {
        for (BlockModel.Element element : model.getElements()) {
            BlockModel.FaceData data = element.getFaces().get(face);
            if (data != null && data.getTexture() != null) {
                return data.getTexture();
            }
        }
        return Identifier.ofEngine("textures/blocks/missing");
    }
}
