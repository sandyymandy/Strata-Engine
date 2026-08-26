package engine.strata.client.render.entity.model;

import engine.strata.client.render.RenderUtils;
import engine.strata.client.render.entity.format.EntityModelFormatException;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawArmature;
import engine.strata.client.render.entity.format.RawModel.RawBone;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3f;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Both authored hierarchies, flattened into one poseable tree.
 *
 * <p>A model carries group bones and armature bones as separate lists, and an
 * armature may hang off a group bone. Neither kind is discarded &mdash; see
 * {@link BoneNode.Kind} &mdash; but both become nodes in a single array, ordered
 * parents before children, so posing is one forward walk with no recursion and
 * no per-frame allocation.
 *
 * <h2>The transform, and why the two kinds bind differently</h2>
 *
 * <p>Every node's local transform is a rotation about its own pivot:
 *
 * <pre>
 *   L(b) = T(pivot) &middot; T(translation) &middot; R(rotation) &middot; S(scale) &middot; T(-pivot)
 *   W(b) = W(parent) &middot; L(b)
 * </pre>
 *
 * <p>Translation and scale are zero and one at rest and come only from a pose;
 * see {@link #pose} for how the three compose and {@link #CHANNELS_PER_BONE} for
 * how they are laid out.
 *
 * <p>The difference is what a vertex means. A <b>group bone</b> owns its
 * geometry, which is authored in absolute model space; at rest, {@code W(b)}
 * carries that geometry into the pose Blockbench displays, rest rotations
 * included. So the matrix a group-bone vertex needs is {@code W(b)} itself, and
 * its inverse bind is the identity.
 *
 * <p>An <b>armature bone</b> deforms a mesh authored in its own bind pose, so a
 * vertex must first come out of that pose before the animated transform is
 * applied &mdash; the usual {@code W(b) &middot; W_rest(b)^-1}. Its inverse bind
 * is therefore the inverse of its rest world matrix.
 *
 * <p><b>The two pivots are not in the same space, and this is the trap.</b> A
 * group bone's pivot is absolute model space, as Blockbench stores a group's
 * origin. An armature bone's {@code head} is <em>relative to its parent bone</em>
 * &mdash; a chain reads {@code (0,25,-28.5)}, {@code (0,6,0)}, {@code (0,4,0)},
 * where each offset is the previous bone's length. So the two compose
 * differently:
 *
 * <pre>
 *   group:    L(b) = T(pivot) &middot; T(t) &middot; R &middot; S &middot; T(-pivot)
 *   armature: L(b) = T(head)  &middot; T(t) &middot; R &middot; S
 * </pre>
 *
 * <p>The trailing {@code T(-pivot)} is what carries geometry authored in
 * absolute space into bone-local space, and an armature bone does not need it
 * because the head offset already places it. Giving an armature bone the group
 * form rotates it about its offset as though that were a model-space point,
 * which is invisible at rest &mdash; {@code T(p)&middot;R&middot;T(-p)} is the
 * identity while {@code R} is &mdash; and tears the mesh apart the moment a clip
 * drives the bone.
 *
 * <p>Both end up as one matrix per bone an authored vertex is multiplied by, which is why
 * the GPU never learns there were two kinds. Getting it wrong either way produces a model
 * that is intact but posed incorrectly at rest — which reads as a bad export rather than a
 * bad bind.
 *
 * <h2>Rotation order</h2>
 *
 * <p>Euler angles apply Z, then Y, then X, matching Blockbench: its
 * {@code ModelFormat.euler_order} defaults to {@code 'ZYX'} and the entity format does not
 * override it.
 *
 * <p><b>No asset exercises this yet.</b> The player model rotates one axis at a time, where
 * every order agrees. A clip rotating one bone on two axes at once is what would tell ZYX
 * from any other order.
 */
public final class Skeleton {

    private static final Logger LOG = CoreLogger.get(Skeleton.class);

    private final BoneNode[] bones;
    private final Map<String, Integer> byName;

    /**
     * Where each armature's bones begin in {@link #bones}, so a skinned mesh's
     * armature-local influence index can be resolved to a palette index.
     */
    private final int[] armatureBase;

    /**
     * Every bone's authored rest rotation in radians, three per bone. {@link BoneNode}
     * holds degrees, which is what Blockbench authors and the file carries; a matrix wants
     * radians. Converting here rather than in {@link #pose} takes three conversions per
     * bone per entity per frame off a value that never changes.
     */
    private final float[] restRadians;

    private Skeleton(BoneNode[] bones, Map<String, Integer> byName, int[] armatureBase) {
        this.bones = bones;
        this.byName = byName;
        this.armatureBase = armatureBase;
        this.restRadians = new float[bones.length * 3];
        for (int i = 0; i < bones.length; i++) {
            Vec3f rotation = bones[i].restRotation();
            restRadians[i * 3] = (float) Math.toRadians(rotation.getX());
            restRadians[i * 3 + 1] = (float) Math.toRadians(rotation.getY());
            restRadians[i * 3 + 2] = (float) Math.toRadians(rotation.getZ());
        }
    }

    // ===============================================================
    // The pose buffer's layout
    // ===============================================================

    /**
     * How many floats {@link #pose} reads per bone: three of rotation, three of
     * translation, three of scale, interleaved so one bone's nine are contiguous. The tree
     * walk reads them a bone at a time, and three separate blocks would touch three cache
     * lines to pose one joint.
     */
    public static final int CHANNELS_PER_BONE = 9;

    /** Offset of a bone's rotation within its nine floats: radians, added to rest. */
    public static final int ROTATION = 0;

    /** Offset of a bone's translation: blocks, added to rest, in parent space. */
    public static final int TRANSLATION = 3;

    /**
     * Offset of a bone's scale, held as a <em>delta from one</em> so zero means "unchanged"
     * for all nine floats alike — which makes clearing a pose one zero-fill rather than a
     * strided loop that knows which three lanes of nine mean scale. Blockbench composes a
     * scale contribution as {@code 1 + (value - 1) * multiplier}, so this is already the
     * editor's own representation of one layer.
     */
    public static final int SCALE = 6;

    // ===============================================================
    // Building
    // ===============================================================

    /**
     * Flattens a parsed model's two hierarchies into one skeleton, quoting {@code source}
     * in any error.
     *
     * <p>Group bones come first and keep their original indices, so a raw element reference
     * or an armature's {@code parentGroupBoneIndex} needs no translation. Each armature's
     * bones are appended as a block, local parent indices rebased, and a root bone
     * re-parented onto the group bone its armature hangs from.
     *
     * @throws EntityModelFormatException if the hierarchy is not usable.
     */
    public static Skeleton from(RawModel model, String source) {
        List<BoneNode> nodes = new ArrayList<>(
                model.groupBones().size() + model.armatures().size() * 8);

        for (RawGroupBone bone : model.groupBones()) {
            nodes.add(new BoneNode(
                    bone.name(),
                    bone.parentIndex(),
                    BoneNode.Kind.GROUP,
                    RenderUtils.toBlocks(bone.pivot()),
                    bone.rotation(),
                    0.0f,
                    bone.hidden(),
                    false));
        }

        int groupCount = nodes.size();
        int[] armatureBase = new int[model.armatures().size()];

        for (int a = 0; a < model.armatures().size(); a++) {
            RawArmature armature = model.armatures().get(a);
            int base = nodes.size();
            armatureBase[a] = base;

            int parentGroup = armature.parentGroupBoneIndex();
            if (parentGroup >= groupCount) {
                throw new EntityModelFormatException("\"" + source + "\" has armature \""
                        + armature.name() + "\" parented to group bone " + parentGroup
                        + ", but the model has " + groupCount + " group bone(s)");
            }

            for (RawBone bone : armature.bones()) {
                /*
                 * A bone with no parent inside its armature inherits the armature's own
                 * parent, which is how a hair rig ends up following the head rather than
                 * standing still at the model origin.
                 */
                int parent = bone.parentIndex() < 0
                        ? parentGroup
                        : base + bone.parentIndex();

                nodes.add(new BoneNode(
                        bone.name(),
                        parent,
                        BoneNode.Kind.ARMATURE,
                        RenderUtils.toBlocks(bone.head()),
                        bone.rotation(),
                        RenderUtils.toBlocks(bone.length()),
                        bone.hidden(),
                        armature.physics()));
            }
        }

        BoneNode[] bones = nodes.toArray(new BoneNode[0]);
        validate(bones, source);
        return new Skeleton(bones, indexNames(bones), armatureBase);
    }

    /**
     * Rejects a hierarchy the pose walk could not evaluate. Posing is a single forward pass
     * reading each node's parent matrix, which is only valid while every parent precedes
     * its child — and a violation would not crash, it would silently pose against the
     * previous frame's matrix.
     */
    private static void validate(BoneNode[] bones, String source) {
        for (int i = 0; i < bones.length; i++) {
            int parent = bones[i].parentIndex();
            if (parent >= bones.length) {
                throw new EntityModelFormatException("\"" + source + "\" has bone \""
                        + bones[i].name() + "\" naming parent " + parent
                        + " of " + bones.length + " bones");
            }
            if (parent >= i) {
                throw new EntityModelFormatException("\"" + source + "\" has bone \""
                        + bones[i].name() + "\" at index " + i + " parented to " + parent
                        + ", which comes after it; a skeleton must list parents first");
            }
        }
    }

    /**
     * Indexes bones by name for attachment and clip targeting. A duplicate is reported
     * rather than refused: the two hierarchies may legitimately hold the same name, and a
     * model with two bones called {@code head} still renders perfectly — it just cannot say
     * which one a helmet binds to. The first wins.
     */
    private static Map<String, Integer> indexNames(BoneNode[] bones) {
        Map<String, Integer> byName = new HashMap<>(bones.length * 2);
        for (int i = 0; i < bones.length; i++) {
            Integer existing = byName.putIfAbsent(bones[i].name(), i);
            if (existing != null) {
                LOG.warn("Bone name '{}' appears twice ({} and {}); "
                                + "attachments and clips targeting it will bind to the first",
                        bones[i].name(), bones[existing].kind(), bones[i].kind());
            }
        }
        return byName;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * Whether one bone is the other, or hangs anywhere beneath it.
     *
     * <p>Walks parents rather than children because that is the direction the
     * flattened array stores, and it terminates: {@link #validate} has already
     * refused a cycle and guaranteed parents come before children.
     *
     * @param bone     the bone to test.
     * @param ancestor the bone to test against; a negative value matches nothing.
     * @return {@code true} when {@code bone} is in {@code ancestor}'s subtree.
     */
    public boolean isDescendantOf(int bone, int ancestor) {
        if (ancestor < 0) {
            return false;
        }
        for (int at = bone; at >= 0; at = bones[at].parentIndex()) {
            if (at == ancestor) {
                return true;
            }
        }
        return false;
    }

    /** How many bones this skeleton holds, of both kinds. */
    public int size() {
        return bones.length;
    }

    public BoneNode bone(int index) {
        return bones[index];
    }

    /** Every bone, parents before children. */
    public List<BoneNode> bones() {
        return List.of(bones);
    }

    /**
     * Hashes this skeleton's ordered bone names — the value an animation file carries so a
     * clip meeting a skeleton it was not authored against is refused rather than left
     * rotating the wrong limbs.
     *
     * <p>FNV-1a, and deliberately four lines long in both Java and JavaScript: <b>the
     * exporter has to reach the same number</b>, and a hash the two sides computed
     * differently would refuse every clip ever exported.
     */
    public int fingerprint() {
        int hash = 0x811c9dc5;
        for (BoneNode bone : bones) {
            for (byte b : bone.name().getBytes(StandardCharsets.UTF_8)) {
                hash = (hash ^ (b & 0xFF)) * 0x01000193;
            }
            /* A NUL between names, so ["arm", "rest"] cannot collide with ["armrest"]. */
            hash = (hash ^ 0) * 0x01000193;
        }
        return hash;
    }

    /**
     * Resolves a bone by name — how attachments and animation channels target one — or
     * {@code -1} when this skeleton has no such bone.
     */
    public int indexOf(String name) {
        return byName.getOrDefault(name, -1);
    }

    /**
     * Resolves a bone index as written in a mesh's skin data, local to the armature it is
     * bound to, into an index into this skeleton.
     *
     * @throws EntityModelFormatException if either index is out of range.
     */
    public int armatureBone(int armatureIndex, int localIndex) {
        if (armatureIndex < 0 || armatureIndex >= armatureBase.length) {
            throw new EntityModelFormatException("a mesh names armature " + armatureIndex
                    + ", but the model has " + armatureBase.length);
        }
        int global = armatureBase[armatureIndex] + localIndex;
        int end = armatureIndex + 1 < armatureBase.length
                ? armatureBase[armatureIndex + 1]
                : bones.length;
        if (localIndex < 0 || global >= end) {
            throw new EntityModelFormatException("a vertex is weighted to bone " + localIndex
                    + " of armature " + armatureIndex + ", which does not have that many bones");
        }
        return global;
    }

    // ===============================================================
    // Posing
    // ===============================================================

    /** Every bone's world matrix at the model's rest pose, indexed as this skeleton is. */
    public Matrix4f[] restWorldMatrices() {
        Matrix4f[] out = allocate();
        pose(null, out);
        return out;
    }

    /**
     * Computes world matrices for a pose, as one forward walk.
     *
     * <p><b>Every channel is added to what the model was authored with, never replacing
     * it</b>, so a clip that says nothing about a bone leaves it where Blockbench put it.
     * Replacing the rest transform would make every clip restate the whole rig, and a bone
     * one forgot would snap to zero. Blockbench composes its own layers the same way.
     *
     * <p>The local transform is
     *
     * <pre>
     *   L(b) = T(pivot) &middot; T(translation) &middot; R(rotation) &middot; S(scale) &middot; T(-pivot)
     * </pre>
     *
     * <p>the {@code T&middot;R&middot;S} Blockbench composes about a bone's origin, with a
     * trailing {@code T(-pivot)} carrying geometry authored in absolute model space into
     * bone-local space. Each of the three is skipped when it says nothing.
     *
     * <p><b>An armature bone omits that trailing translation</b>, because its head is an
     * offset from its parent rather than a model-space point; see this class's
     * documentation. Its geometry comes out of bind pose through the inverse bind
     * instead, which is why {@link #inverseBindMatrices()} exists and why nothing should
     * use a raw world matrix to carry an authored vertex.
     *
     * @param channels {@link #CHANNELS_PER_BONE} floats per bone in bone order, laid out
     *                 {@link #ROTATION}, {@link #TRANSLATION}, {@link #SCALE}; or
     *                 {@code null} for the rest pose.
     * @param out      receives one world matrix per bone, reused across frames.
     */
    public void pose(float[] channels, Matrix4f[] out) {
        if (out.length < bones.length) {
            throw new IllegalArgumentException("Pose output holds " + out.length
                    + " matrices for a skeleton of " + bones.length + " bones");
        }
        if (channels != null && channels.length < bones.length * CHANNELS_PER_BONE) {
            throw new IllegalArgumentException("Pose input holds " + channels.length
                    + " floats for a skeleton of " + bones.length + " bones (needs "
                    + bones.length * CHANNELS_PER_BONE + ")");
        }

        for (int i = 0; i < bones.length; i++) {
            BoneNode bone = bones[i];
            Matrix4f world = out[i];

            if (bone.isRoot()) {
                world.identity();
            } else {
                world.set(out[bone.parentIndex()]);
            }

            float rx = restRadians[i * 3];
            float ry = restRadians[i * 3 + 1];
            float rz = restRadians[i * 3 + 2];
            float tx = 0.0f;
            float ty = 0.0f;
            float tz = 0.0f;
            float sx = 1.0f;
            float sy = 1.0f;
            float sz = 1.0f;

            if (channels != null) {
                int c = i * CHANNELS_PER_BONE;
                rx += channels[c + ROTATION];
                ry += channels[c + ROTATION + 1];
                rz += channels[c + ROTATION + 2];
                tx = channels[c + TRANSLATION];
                ty = channels[c + TRANSLATION + 1];
                tz = channels[c + TRANSLATION + 2];
                sx += channels[c + SCALE];
                sy += channels[c + SCALE + 1];
                sz += channels[c + SCALE + 2];
            }

            /*
             * A sequence of JOML calls rather than a composed matrix: JOML applies each
             * right-to-left onto the accumulated parent, which is the order the maths above
             * reads left to right.
             */
            Vec3f pivot = bone.pivot();
            world.translate(pivot.getX(), pivot.getY(), pivot.getZ());
            if (tx != 0.0f || ty != 0.0f || tz != 0.0f) {
                world.translate(tx, ty, tz);
            }
            if (rx != 0.0f || ry != 0.0f || rz != 0.0f) {
                world.rotateZYX(rz, ry, rx);
            }
            if (sx != 1.0f || sy != 1.0f || sz != 1.0f) {
                world.scale(sx, sy, sz);
            }
            if (bone.kind() != BoneNode.Kind.ARMATURE) {
                world.translate(-pivot.getX(), -pivot.getY(), -pivot.getZ());
            }
        }
    }

    /**
     * One inverse bind matrix per bone: identity for a group bone, the inverse of the rest
     * world matrix for an armature bone, for the reason set out in this class's
     * documentation. Computed once at bake, since it is constant for the life of the model.
     */
    public Matrix4f[] inverseBindMatrices() {
        Matrix4f[] rest = restWorldMatrices();
        Matrix4f[] out = allocate();
        for (int i = 0; i < bones.length; i++) {
            if (bones[i].kind() == BoneNode.Kind.ARMATURE) {
                rest[i].invert(out[i]);
            } else {
                out[i].identity();
            }
        }
        return out;
    }

    /** A matrix array sized for this skeleton, for {@link #pose}. */
    public Matrix4f[] allocate() {
        Matrix4f[] out = new Matrix4f[bones.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = new Matrix4f();
        }
        return out;
    }
}
