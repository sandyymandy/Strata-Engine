package engine.strata.client.render.entity.model;

import engine.strata.api.registry.Identifier;
import engine.strata.client.render.entity.format.EntitySkin;

// ===============================================================
// EntityAsset
// ===============================================================

/**
 * A loaded model and everything needed to draw it: geometry, the skin that says
 * what its textures are, and the material index each texture slot resolved to.
 *
 * <p>The three arrive together because they are only useful together. Geometry
 * without material indices cannot be given a bindless material; a skin without
 * geometry describes nothing; and the indices are handed out by the shared
 * {@link engine.strata.client.render.MaterialRegistry} at load time and are
 * meaningless anywhere else.
 *
 * @param modelId               the identifier this was loaded under. Carried so that
 *                              anything resolved from it later &mdash; its clips, a
 *                              per-player skin &mdash; can be found without the
 *                              caller having to remember what it asked for.
 * @param model                 the baked geometry and its skeleton.
 * @param skin                  where its textures live.
 * @param materialByTextureSlot one bindless material index per texture slot of
 *                              {@link EntityModel#textures()}, in that order.
 * @param headBone              the bone the model looks with, or {@code -1} when it
 *                              has none. Resolved by name once at load rather than
 *                              per frame, because a map lookup per entity per frame
 *                              buys nothing over a field.
 * @param cameraBone            the bone the local player's camera rides, or {@code -1}
 *                              when the model names none.
 * @param firstPersonHiddenBone the root of the subtree the local player's camera sits
 *                              inside, or {@code -1} when the model has none.
 * @param rig                   what its bones are for, and how the camera treats them.
 *                              {@link EntityRig#DEFAULT} when the model ships no
 *                              {@code .strrig}, which is most of them.
 */
public record EntityAsset(
        Identifier modelId,
        EntityModel model,
        EntitySkin skin,
        int[] materialByTextureSlot,
        int headBone,
        int cameraBone,
        int firstPersonHiddenBone,
        EntityRig rig) {

    /**
     * Resolves the material a part should be drawn with.
     *
     * @param textureIndex the part's texture slot.
     * @return the bindless material index.
     */
    public int materialOf(int textureIndex) {
        if (textureIndex < 0 || textureIndex >= materialByTextureSlot.length) {
            return 0;
        }
        return materialByTextureSlot[textureIndex];
    }
}
