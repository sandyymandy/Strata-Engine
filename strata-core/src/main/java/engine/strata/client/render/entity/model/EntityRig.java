package engine.strata.client.render.entity.model;

// ===============================================================
// EntityRig
// ===============================================================

/**
 * What a model's bones are <em>for</em>, and how the camera treats them.
 *
 * <p>Declared in code through {@code EntityModelLoader.useRig}, and optional: a
 * model that declares nothing gets {@link #DEFAULT}, which is what every one of
 * these was as a constant. A rig is for the model that wants to differ, not a
 * tax on the ones that do not.
 *
 * <p>One value carrying all of it rather than six constants spread across the
 * poser, the camera and the loader. The point is that the three places that act
 * on these are handed them rather than reaching for them: a second camera, a
 * cutscene rig or a mounted entity is then a different {@code EntityRig} and no
 * new branch anywhere.
 *
 * <p>Bone names are {@code String} rather than {@code Identifier} because they
 * are authored in Blockbench and the engine has no say in the vocabulary. They
 * are resolved to indices once at load; a name the skeleton does not have is
 * reported and falls back, never refused.
 *
 * @param headBone              the bone the model looks with.
 * @param cameraBone            the bone the local player's camera is carried by.
 *                              Its own bone rather than the head: a camera glued
 *                              to the head inherits every twitch a clip puts in
 *                              the neck, and an artist wants to move the eye
 *                              without moving what the neck does.
 * @param firstPersonHiddenBone the root of the subtree not drawn in first person,
 *                              which the camera sits inside.
 * @param maxLookUp             how far the head may turn upwards, in degrees.
 * @param maxLookDown           how far downwards, in degrees. Smaller than
 *                              {@link #maxLookUp} on the default rig because a
 *                              neck bends further back than forward.
 * @param thirdPersonDistance   how far behind the entity the camera sits in third
 *                              person, in blocks, before wall clipping.
 * @param cameraAnchoring       how {@link #cameraBone} places the camera. There is
 *                              deliberately no setting for following its
 *                              <em>rotation</em>: that would turn the player's
 *                              view out from under them.
 */
public record EntityRig(
        String headBone,
        String cameraBone,
        String firstPersonHiddenBone,
        float maxLookUp,
        float maxLookDown,
        float thirdPersonDistance,
        CameraAnchoring cameraAnchoring) {

    /**
     * How a model's camera bone decides where the camera goes.
     *
     * <p>The two useful answers differ in what owns the eye <em>height</em>, and
     * the difference only shows once the bone is moved: under {@link #BONE},
     * moving it in Blockbench moves the camera; under {@link #DISPLACEMENT} it
     * does not, because moving the bone moves its rest position too and the
     * displacement from rest stays what it was.
     */
    public enum CameraAnchoring {

        /** The model says nothing; the camera sits at the entity's eye height. */
        NONE,

        /**
         * The bone <em>is</em> the eye. Where it sits in the model is where the
         * camera sits, and an animation carries it.
         *
         * <p><b>Interaction rays do not follow.</b> {@code BlockRaycast} and
         * {@code World} cast from {@code position + getEyeHeight()}, which is
         * simulation code and cannot see a model bone &mdash; the server casts
         * the same ray to check the client. Put the bone at the eye and the two
         * agree; put it somewhere else and the crosshair stops matching what it
         * breaks.
         */
        BONE,

        /**
         * The bone's movement is added to the entity's eye height, so eye height
         * stays a gameplay number and only the animation moves the camera.
         *
         * <p>Nothing diverges from the interaction ray while the model stands
         * still, which is the trade against {@link #BONE}.
         */
        DISPLACEMENT
    }

    /** The bone a model looks with, when its rig does not say otherwise. */
    public static final String DEFAULT_HEAD_BONE = "head";

    /** The bone the camera rides, when its rig does not say otherwise. */
    public static final String DEFAULT_CAMERA_BONE = "playerCam";

    /**
     * The subtree first person removes, when its rig does not say otherwise.
     *
     * <p>The neck and not the head, because the head is not one part: a rig hangs
     * the face, eyes, lashes and mouth off it as separate parts, and the neck is
     * the one cut that takes all of them.
     */
    public static final String DEFAULT_HIDDEN_BONE = "neck";

    /** Everything the engine assumed before any of it was configurable. */
    public static final EntityRig DEFAULT = new EntityRig(
            DEFAULT_HEAD_BONE, DEFAULT_CAMERA_BONE, DEFAULT_HIDDEN_BONE,
            45.0f, 30.0f, 4.0f, CameraAnchoring.BONE);
}
