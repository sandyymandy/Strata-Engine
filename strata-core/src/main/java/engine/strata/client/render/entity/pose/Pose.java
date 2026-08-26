package engine.strata.client.render.entity.pose;

import engine.strata.client.render.entity.model.EntityRig;
import engine.strata.client.render.entity.model.Skeleton;
import org.joml.Matrix4f;

import java.util.Arrays;

// ===============================================================
// Pose
// ===============================================================

/**
 * One entity's skeleton, posed for one frame.
 *
 * <p>Holds an offset per bone for rotation, translation and scale, and the world
 * matrices they produce. Offsets are <em>added</em> to what the model was
 * authored with, so a pose that says nothing about a bone leaves it where
 * Blockbench put it &mdash; which is what lets head tracking write one bone and
 * ignore the other thirty-five.
 *
 * <p>Reused across frames rather than allocated per frame. Posing three hundred
 * entities means three hundred of these, and the arrays are the only thing in
 * the path large enough to matter.
 *
 * <h2>Nine floats a bone, and why zero means all of them</h2>
 *
 * <p>The buffer is {@link Skeleton#CHANNELS_PER_BONE} floats per bone,
 * interleaved, in the units the tree walk wants rather than the units a person
 * reads: <b>radians</b>, <b>blocks</b>, and <b>scale as a delta from one</b>.
 * The conversions happen where a value enters &mdash; at bake for a clip, in
 * {@link #rotate} for the one caller that thinks in degrees &mdash; and never in
 * the walk itself.
 *
 * <p>Holding scale as a delta is what makes zero mean "unchanged" for all nine
 * floats alike, so {@link #reset} is one {@link Arrays#fill} rather than a
 * strided loop that has to know which three lanes are scale. It is also
 * Blockbench's own representation: the editor composes a scale contribution as
 * {@code 1 + (value - 1) * multiplier}.
 *
 * <h2>Where this sits</h2>
 *
 * <p>This is the layer the animation system writes into: clips, blends and
 * procedural corrections all end up as offsets, and the tree walk that turns
 * them into matrices does not care which produced them. &sect;12 fixes the order
 * they arrive in &mdash; clip layers first, then procedural corrections like
 * head-look, then the walk &mdash; and because every contributor adds rather
 * than assigns, that order is the only thing that has to be right.
 */
public final class Pose {

    /**
     * The bone a model turns to look with, by convention.
     *
     * <p>A name rather than an index, because a skeleton is authored in
     * Blockbench and the engine has no say in its shape. A model without one
     * simply does not turn its head, which is the right outcome for a barrel.
     */
    public static final String HEAD_BONE = EntityRig.DEFAULT_HEAD_BONE;

    private final Skeleton skeleton;
    private final float[] channels;
    private final Matrix4f[] world;

    /** Constant for the life of the model, so it is computed once per pose. */
    private final Matrix4f[] inverseBind;

    public Pose(Skeleton skeleton) {
        this.skeleton = skeleton;
        this.channels = new float[skeleton.size() * Skeleton.CHANNELS_PER_BONE];
        this.world = skeleton.allocate();
        this.inverseBind = skeleton.inverseBindMatrices();
    }

    // ===============================================================
    // Building a pose
    // ===============================================================

    /** Clears every offset, returning the skeleton to its authored rest pose. */
    public void reset() {
        Arrays.fill(channels, 0.0f);
    }

    /**
     * Adds three values to one bone's channel, on top of whatever is there.
     *
     * <p>The primitive the other four methods are written in terms of, and the
     * one a clip player calls directly: a baked channel already knows its bone
     * index and its {@code property} offset, and its sampled values are already
     * in this method's units, so playing one channel is one call with no
     * conversion and no branch.
     *
     * <p>Additive so that two contributors &mdash; a clip and a head-look, say
     * &mdash; compose rather than overwrite each other. A bone index outside the
     * skeleton is ignored rather than thrown, because the usual source of one is
     * a model that does not have the bone being asked for.
     *
     * @param bone     the bone index, or negative for none.
     * @param property {@link Skeleton#ROTATION}, {@link Skeleton#TRANSLATION} or
     *                 {@link Skeleton#SCALE}.
     * @param x        the first component, in that channel's units.
     * @param y        the second.
     * @param z        the third.
     */
    public void add(int bone, int property, float x, float y, float z) {
        if (bone < 0 || bone >= skeleton.size()) {
            return;
        }
        int c = bone * Skeleton.CHANNELS_PER_BONE + property;
        channels[c] += x;
        channels[c + 1] += y;
        channels[c + 2] += z;
    }

    /**
     * Adds a rotation to one bone, in degrees.
     *
     * <p>Degrees rather than the radians the buffer holds, because the callers
     * that reach for this one are procedural corrections written by people
     * &mdash; head-look, aim, foot planting &mdash; and each writes a bone or
     * two. Clips do not come through here; they are baked to radians and go
     * through {@link #add}.
     *
     * @param bone  the bone index, or negative for none.
     * @param pitch degrees about X.
     * @param yaw   degrees about Y.
     * @param roll  degrees about Z.
     */
    public void rotate(int bone, float pitch, float yaw, float roll) {
        add(bone, Skeleton.ROTATION,
                (float) Math.toRadians(pitch),
                (float) Math.toRadians(yaw),
                (float) Math.toRadians(roll));
    }

    /**
     * Moves one bone off where it was authored, in blocks.
     *
     * <p>An offset in the parent's space applied at the bone's own pivot, which
     * is what Blockbench's position channel means.
     *
     * @param bone the bone index, or negative for none.
     * @param x    blocks along X.
     * @param y    blocks along Y.
     * @param z    blocks along Z.
     */
    public void translate(int bone, float x, float y, float z) {
        add(bone, Skeleton.TRANSLATION, x, y, z);
    }

    /**
     * Scales one bone, as a factor where {@code 1} leaves it alone.
     *
     * <p>Takes factors and stores deltas, so that a caller writes the number
     * Blockbench shows while the buffer keeps the form that lets a pose clear
     * itself with a zero-fill. Two contributors compose as
     * {@code 1 + (a-1) + (b-1)} rather than {@code a * b}; the two agree exactly
     * for one contributor, which is all there is until the state machine brings
     * masked layers.
     *
     * @param bone the bone index, or negative for none.
     * @param x    the factor along X.
     * @param y    the factor along Y.
     * @param z    the factor along Z.
     */
    public void scale(int bone, float x, float y, float z) {
        add(bone, Skeleton.SCALE, x - 1.0f, y - 1.0f, z - 1.0f);
    }

    /**
     * How far a drawn head may tip back to look up, in degrees.
     *
     * <p>Smaller than the ninety degrees a player may <em>aim</em>, and
     * deliberately so: the two are different questions. A player looking straight
     * up is aiming straight up, but a model whose neck bends to match has its
     * chin through the back of its own skull. The aim is unclamped and the
     * depiction of it is not.
     */
    public static final float MAX_LOOK_UP = 45.0f;

    /** How far a drawn head may tip forward to look down, in degrees. */
    public static final float MAX_LOOK_DOWN = 30.0f;

    /**
     * Points a bone where the entity is looking.
     *
     * <p>Takes the head's lead over the body rather than its absolute yaw,
     * because the body has already been turned by the entity's own transform:
     * the head only has to make up the difference. The simulation caps that lead
     * so a neck never exceeds what a neck can do, which is why yaw needs no clamp
     * here.
     *
     * <p>Pitch does, because nothing else clamps it. The player's aim runs to
     * nearly ninety degrees either way and must, since it is what they are
     * pointing at; the neck drawn for it stops well short.
     *
     * <p>Both angles are negated. The engine measures yaw clockwise from north
     * like a compass and pitch positive when looking down, while a rotation about
     * {@code +Y} or {@code +X} turns the other way in a right-handed, Y-up space.
     * The entity's own transform negates yaw for the same reason.
     *
     * @param bone      the head bone, or negative when the model has none.
     * @param yawLead   how far the head leads the body, in degrees.
     * @param headPitch how far up or down it is looking, in degrees; positive is
     *                  down, following the engine's convention.
     */
    public void look(int bone, float yawLead, float headPitch) {
        look(bone, yawLead, headPitch, MAX_LOOK_UP, MAX_LOOK_DOWN);
    }

    /**
     * Turns a bone to look, against the clamps its model asks for.
     *
     * <p>The clamps are a property of the rig rather than of the engine: a neck
     * that bends further is a modelling decision, and one that bends less is how
     * a stiff thing stays stiff.
     *
     * @param bone      the head bone, or negative when the model has none.
     * @param yawLead   how far the head leads the body, in degrees.
     * @param headPitch how far up or down it is looking, in degrees; positive is
     *                  down, following the engine's convention.
     * @param maxUp     the furthest it may turn upwards, in degrees.
     * @param maxDown   the furthest downwards, in degrees.
     */
    public void look(int bone, float yawLead, float headPitch, float maxUp, float maxDown) {
        float pitch = Math.max(-maxUp, Math.min(maxDown, headPitch));
        rotate(bone, -pitch, -yawLead, 0.0f);
    }

    // ===============================================================
    // Evaluating it
    // ===============================================================

    /**
     * Walks the skeleton, turning the offsets into world matrices.
     *
     * <p>Must be called after the last {@link #rotate} and before the first
     * {@link #matrix}. Split from both so that several contributors can write
     * offsets without each paying for a tree walk.
     */
    public void update() {
        skeleton.pose(channels, world);
    }

    /**
     * The matrix that carries a bone's geometry into model space.
     *
     * <p>This is the bone's world transform and <em>not</em> what an authored
     * vertex is multiplied by; see {@link #skinningMatrix}. They differ for an
     * armature bone and are the same for a group bone.
     *
     * @param bone the bone index.
     * @return its world matrix, valid until the next {@link #update}.
     */
    public Matrix4f matrix(int bone) {
        return world[bone];
    }

    /**
     * The matrix that carries an authored vertex bound to this bone, which is
     * {@code world * inverseBind}.
     *
     * <p>Every consumer wants this one, whether it draws a rigid part through a
     * single bone or blends four of them in a shader. A group bone's inverse
     * bind is the identity, so the two agree there and the distinction only
     * shows on an armature &mdash; which is exactly where getting it wrong is
     * hardest to see, because it agrees at rest and diverges under animation.
     *
     * @param bone the bone index.
     * @param dest receives the product; never the live world matrix.
     * @return {@code dest}.
     */
    public Matrix4f skinningMatrix(int bone, Matrix4f dest) {
        return world[bone].mul(inverseBind[bone], dest);
    }

    /** @return how many bones this pose holds. */
    public int size() {
        return world.length;
    }
}
