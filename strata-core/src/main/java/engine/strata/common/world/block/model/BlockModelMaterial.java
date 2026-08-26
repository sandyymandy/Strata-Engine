package engine.strata.common.world.block.model;

import engine.strata.api.registry.Identifier;
import engine.strata.common.world.block.BlockMaterial;
import engine.strata.common.world.block.FaceMaterial;

// ===============================================================
// BlockModelMaterial
// ===============================================================

/**
 * Bridges a resolved {@link BlockModel} into the engine's bindless PBR
 * {@link BlockMaterial}.
 *
 * <p>Because each texture variable in the model JSON now declares a full
 * {@link FaceMaterial} (albedo + PBR channels), the bridge simply reads the
 * material already stored in each resolved {@link BlockModel.FaceData} and
 * assembles them into a {@link BlockMaterial}. No per-face material synthesis
 * is needed; the author controls every PBR channel in the model JSON.
 *
 * <p>A face whose {@link BlockModel.FaceData} is absent or unresolved falls
 * back to the missing-texture material so it is visibly wrong rather than
 * silently black.
 */
public final class BlockModelMaterial {

    private static final Identifier MISSING =
            Identifier.ofEngine("textures/blocks/missing");

    private BlockModelMaterial() {}

    // ===============================================================
    // Model → BlockMaterial
    // ===============================================================

    /**
     * Assembles a per-face {@link BlockMaterial} from a fully resolved model.
     *
     * <p>Only the first element of the model is consumed here (the standard
     * case for all cube archetypes). Non-cube model geometry is handled in the
     * mesher, not in the material bridge.
     *
     * @param model a resolved model (see {@link BlockModel#isResolved()}).
     * @return the assembled per-face PBR material.
     */
    public static BlockMaterial fromModel(BlockModel model) {
        FaceMaterial[] faces = new FaceMaterial[BlockMaterial.FACE_COUNT];
        faces[BlockMaterial.FACE_UP]    = materialFor(model, BlockModel.Face.UP);
        faces[BlockMaterial.FACE_DOWN]  = materialFor(model, BlockModel.Face.DOWN);
        faces[BlockMaterial.FACE_NORTH] = materialFor(model, BlockModel.Face.NORTH);
        faces[BlockMaterial.FACE_SOUTH] = materialFor(model, BlockModel.Face.SOUTH);
        faces[BlockMaterial.FACE_WEST]  = materialFor(model, BlockModel.Face.WEST);
        faces[BlockMaterial.FACE_EAST]  = materialFor(model, BlockModel.Face.EAST);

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
     * Returns the resolved {@link FaceMaterial} for the given face by scanning
     * the model's first element. Falls back to a missing-texture material when
     * the face is absent or its material was not resolved.
     */
    private static FaceMaterial materialFor(BlockModel model, BlockModel.Face face) {
        for (BlockModel.Element element : model.getElements()) {
            BlockModel.FaceData data = element.getFaces().get(face);
            if (data != null && data.getMaterial() != null) {
                return data.getMaterial();
            }
        }
        return new FaceMaterial.Builder(MISSING).build();
    }
}
