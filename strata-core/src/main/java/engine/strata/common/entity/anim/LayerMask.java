package engine.strata.common.entity.anim;

import java.util.List;

// ===============================================================
// LayerMask
// ===============================================================

/**
 * Which bones a layer is allowed to move.
 *
 * <p>What makes "walking while waving" one graph rather than a combinatorial
 * explosion of walk-wave clips: a base locomotion layer moves everything, and an
 * upper-body layer masked to the arms and torso plays over the top of it.
 *
 * <p><b>Bone names, not indices.</b> This lives in {@code common}, which cannot see
 * a skeleton and must not, and that is the boundary working rather than getting in
 * the way. The client resolves these to indices once, when it binds a graph to a
 * model.
 *
 * @param bones              the bones this layer may move; empty when it may move
 *                           every one.
 * @param includeDescendants whether a named bone brings everything beneath it.
 *                           Almost always wanted &mdash; masking {@code armL}
 *                           without the forearm and hand under it gives a shoulder
 *                           that moves and an arm that does not &mdash; so a graph
 *                           that says nothing gets it.
 */
public record LayerMask(List<String> bones, boolean includeDescendants) {

    /** The mask a layer with no mask has: every bone, no filtering. */
    public static final LayerMask ALL = new LayerMask(List.of(), true);

    public LayerMask {
        bones = List.copyOf(bones);
    }

    /** @return {@code true} when this layer may move every bone. */
    public boolean isEverything() {
        return bones.isEmpty();
    }
}
