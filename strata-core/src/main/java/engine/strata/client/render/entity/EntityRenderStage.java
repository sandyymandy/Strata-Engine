package engine.strata.client.render.entity;

import engine.helios.rendering.rendering.frame.BonePalette;
import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.strata.client.render.entity.anim.AnimationLibrary;
import engine.strata.client.render.entity.anim.GraphBinding;
import engine.strata.client.render.entity.anim.GraphPlayer;
import engine.strata.client.render.entity.anim.MovementParameters;
import engine.strata.client.render.entity.model.EntityRig;
import engine.strata.client.render.entity.model.EntityAsset;
import engine.strata.client.render.entity.model.EntityModel;
import engine.strata.client.render.entity.model.ModelPart;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.client.render.entity.pose.Pose;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.ServerTick;
import engine.strata.common.util.Vec3f;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// ===============================================================
// EntityRenderStage
// ===============================================================

/**
 * The pipeline stage that draws entities.
 *
 * <p>Registered under {@code ENTITIES_OPAQUE}, a phase the pipeline has declared
 * since it was written and which had no stage in it until now. World geometry is
 * submitted before it so depth is already established, and debug overlays after.
 *
 * <p>This class is deliberately thin. Every decision about <em>what</em> is drawn
 * &mdash; which entities, whether the local player is among them, where each one
 * goes &mdash; belongs to {@link EntitySelection}, which is plain arithmetic and
 * is tested without a device. What is left here is the part that genuinely needs
 * a GPU: posing a skeleton, looking up uploaded meshes, and putting them in the
 * draw list.
 */
public final class EntityRenderStage {

    private static final Logger LOG = CoreLogger.get(EntityRenderStage.class);

    private final EntityRenderView view;
    private final EntityGeometry geometry;
    private final EntitySelection.ViewVolume volume;

    /**
     * One reusable pose per model.
     *
     * <p>Safe to share between entities because a pose is built, read and
     * finished within one entity's submission before the next begins. Holding one
     * per entity would allocate a matrix array per character per frame, for a
     * value that never outlives the loop body.
     */
    private final Map<EntityModel, Pose> poses = new HashMap<>();

    /** Rest matrices per model, which the head anchor measures its displacement from. */
    private final Map<EntityModel, Matrix4f[]> rests = new HashMap<>();

    /** Every model's clips and graph, loaded and bound once, shared by everything wearing it. */
    private final AnimationLibrary animations = new AnimationLibrary();

    /**
     * One state machine per entity, which is the one thing here that cannot be
     * shared.
     *
     * <p>A pose is built and consumed inside one entity's submission, so a single
     * one per model does; a playhead has to survive between frames and differ
     * between two characters walking out of step.
     */
    private final Map<Integer, GraphPlayer> players = new HashMap<>();

    /** Locomotion, measured rather than received. See {@link MovementParameters}. */
    private final MovementParameters movement = new MovementParameters();

    /** This client's estimate of the server's clock; what a state machine steps on. */
    private final ServerTick serverTick;

    /** Entity ids seen this frame, so a player whose entity has gone can be dropped. */
    private final Set<Integer> seen = new HashSet<>();

    /** What the local player's model says about the camera, refilled every frame. */
    private final CameraAttachment attachment = new CameraAttachment();

    /** Scratch for the camera bone's pivot and where it lands; written before every read. */
    private final Vector3f bonePivot = new Vector3f();
    private final Vector3f posedPivot = new Vector3f();
    private final Vector3f restPivot = new Vector3f();

    /** Reused across every part of every entity; submission copies defensively. */
    private final Matrix4f entityTransform = new Matrix4f();
    private final Matrix4f partTransform = new Matrix4f();

    /** Reused while filling the palette, which copies each matrix as it is written. */
    private final Matrix4f skinningMatrix = new Matrix4f();

    /** Reported once rather than per frame, as an asset failure is. */
    private boolean paletteOverrun;

    private boolean thirdPerson;
    private int lastEntities;
    private int lastParts;

    /**
     * @param view     where entities and their interpolated positions come from.
     * @param geometry the uploaded meshes.
     * @param volume   the camera's view volume, normally {@code camera::isAabbVisible}.
     * @param serverTick the shared clock every state machine steps on.
     */
    public EntityRenderStage(EntityRenderView view, EntityGeometry geometry,
                             EntitySelection.ViewVolume volume, ServerTick serverTick) {
        this.view = view;
        this.geometry = geometry;
        this.volume = volume;
        this.serverTick = serverTick;
        LOG.info("Entity stage ready");
    }

    // ===============================================================
    // Camera mode
    // ===============================================================

    /**
     * Switches between first and third person.
     *
     * <p>The stage holds this rather than the camera, because it is the one place
     * that has to act on it: in first person the local player is inside its own
     * camera and must not be drawn.
     *
     * @return the new state.
     */
    public boolean toggleThirdPerson() {
        thirdPerson = !thirdPerson;
        return thirdPerson;
    }

    /** @return {@code true} while the camera is behind the local player. */
    public boolean isThirdPerson() {
        return thirdPerson;
    }

    // ===============================================================
    // Submission
    // ===============================================================

    /**
     * Appends every visible entity to the frame's draw list.
     *
     * <p>No uploads happen here: a model whose meshes are not ready is skipped
     * rather than loaded on the spot, because {@code uploadMesh} submits its own
     * transfer and doing that inside the frame's command buffer loses the device.
     *
     * @param draws        the frame draw list.
     * @param partialTicks progress through the current tick, in {@code [0,1]}.
     */
    public void submit(DrawList draws, float partialTicks, float deltaSeconds) {
        List<EntityDrawRequest> requests =
                EntitySelection.select(view, volume, thirdPerson, partialTicks);

        int entities = 0;
        int parts = 0;
        seen.clear();
        attachment.clear();

        for (EntityDrawRequest request : requests) {
            EntityAsset asset = request.asset();
            GpuMesh[] meshes = geometry.meshOf(asset);
            if (meshes == null) {
                continue;
            }
            seen.add(request.entityId());

            Pose pose = poseOf(asset);
            pose.reset();

            /*
             * The order is section 12's and it is the design: the state machine's layers,
             * then the procedural corrections that answer them, then the tree walk. A
             * head-look applied before the clip would be overwritten by the clip's own
             * head channel, which is precisely the bug the order exists to prevent.
             */
            GraphPlayer player = playerOf(request.entityId(), asset);
            if (player != null) {
                movement.measure(request.entityId(), request.x(), request.y(), request.z(),
                        deltaSeconds, player.parameters());
                player.tick(serverTick.tick());
                player.poseInto(pose, (float) serverTick.partial());
            }

            pose.look(asset.headBone(), request.headYawLead(), request.headPitch(),
                    asset.rig().maxLookUp(), asset.rig().maxLookDown());
            pose.update();

            request.transform(entityTransform);
            /*
             * In any camera mode, not only first person: third person orbits the same
             * point, so a bone that moves has to move what the orbit is centred on.
             */
            if (request.localPlayer()) {
                captureAttachment(asset, pose, request.yaw());
            }
            parts += submitParts(draws, asset, meshes, pose,
                    reserveBones(draws, asset, pose), request.firstPerson());
            entities++;
        }

        /*
         * Playheads for entities that are no longer drawn are dropped rather than kept
         * warm. An entity that walks back into view starts its clip again, which is the
         * state machine's problem to solve properly and not worth a growing map now.
         */
        if (players.size() > seen.size()) {
            players.keySet().retainAll(seen);
        }
        movement.retain(seen);

        lastEntities = entities;
        lastParts = parts;
    }

    /**
     * Claims this entity's run of palette slots and fills them with its posed
     * skinning matrices.
     *
     * <p>Done per entity rather than per model, because two characters wearing
     * one rig hold different poses in the same frame.
     *
     * @return the base slot, or {@code -1} when the palette is full or the model
     *         has nothing weighted to deform.
     */
    private int reserveBones(DrawList draws, EntityAsset asset, Pose pose) {
        if (!hasWeightedPart(asset)) {
            return -1;
        }
        BonePalette palette = draws.bones();
        int base = palette.reserve(pose.size());
        if (base < 0) {
            if (!paletteOverrun) {
                paletteOverrun = true;
                LOG.warn("The bone palette is full at {} bones; further entities draw in "
                        + "bind pose this frame", BonePalette.MAX_BONES);
            }
            return -1;
        }

        for (int bone = 0; bone < pose.size(); bone++) {
            palette.set(base + bone, pose.skinningMatrix(bone, skinningMatrix));
        }
        return base;
    }

    /**
     * Draws one entity's parts, each carried by the bone that owns it.
     *
     * <p>In first person the subtree the camera sits in comes off, which is the
     * neck and therefore the head and every part hung off it. A weighted part is
     * never dropped this way: it names no single bone, and the geometry that has
     * to disappear is rigid on every rig in hand.
     *
     * <p>A rigid part is drawn through its bone's skinning matrix, which is what
     * makes a head turn &mdash; and it is the skinning matrix rather than the
     * world matrix because a mesh weighted entirely to one <em>armature</em> bone
     * is rigid too, and those two differ. A genuinely weighted part goes to the
     * skinned lane with the palette run its skeleton occupies. An entity that
     * could not claim a run draws its weighted parts in bind pose rather than not
     * at all.
     */
    private int submitParts(DrawList draws, EntityAsset asset, GpuMesh[] meshes, Pose pose,
                            int boneBase, boolean firstPerson) {
        List<ModelPart> parts = asset.model().parts();
        Skeleton skeleton = asset.model().skeleton();
        int drawn = 0;

        for (int p = 0; p < meshes.length; p++) {
            GpuMesh mesh = meshes[p];
            if (mesh == null) {
                continue;
            }
            ModelPart part = parts.get(p);
            if (part.hidden()) {
                continue;
            }
            if (firstPerson && part.isRigid()
                    && skeleton.isDescendantOf(part.boneIndex(), asset.firstPersonHiddenBone())) {
                continue;
            }

            if (part.isRigid()) {
                partTransform.set(entityTransform)
                        .mul(pose.skinningMatrix(part.boneIndex(), skinningMatrix));
                draws.draw(mesh, null, partTransform);
            } else if (boneBase >= 0) {
                draws.drawSkinned(mesh, entityTransform, boneBase, pose.size());
            } else {
                draws.draw(mesh, null, entityTransform);
            }
            drawn++;
        }
        return drawn;
    }

    private static boolean hasWeightedPart(EntityAsset asset) {
        for (ModelPart part : asset.model().parts()) {
            if (!part.isRigid() && !part.hidden() && part.indexCount() > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Records where the local player's camera bone has put the camera this frame.
     *
     * <p><b>Where the pivot lands, not the matrix's translation column.</b> A bone
     * transform is {@code T(p) &middot; R &middot; T(-p)}, whose translation column
     * is {@code p - R&middot;p} &mdash; a number that grows with the rotation and
     * has nothing to do with where the bone is. {@link Pose#look} turns the head
     * bone by the player's own pitch, so reading that column put the camera a block
     * behind the model as soon as anybody looked down. Transforming the pivot
     * instead is invariant under a bone's rotation about itself, which is precisely
     * what "position, not rotation" has to mean here.
     *
     * <p>Under {@link EntityRig.CameraAnchoring#BONE} that landing point is the eye.
     * Under {@link EntityRig.CameraAnchoring#DISPLACEMENT} only its movement since
     * rest is, and moving the bone in Blockbench changes nothing &mdash; because it
     * moves the rest position with it.
     *
     * <p>Yaw is applied because the offset is model space and an eye set forward of
     * the body has to go the way the body faces &mdash; negated for the reason
     * {@link EntityDrawRequest#transform} negates it.
     */
    private void captureAttachment(EntityAsset asset, Pose pose, float yaw) {
        EntityRig rig = asset.rig();
        int bone = asset.cameraBone();
        if (bone < 0 || rig.cameraAnchoring() == EntityRig.CameraAnchoring.NONE) {
            attachment.set(EntityRig.CameraAnchoring.NONE, 0, 0, 0, rig.thirdPersonDistance());
            return;
        }

        Vec3f pivot = asset.model().skeleton().bone(bone).pivot();
        bonePivot.set(pivot.getX(), pivot.getY(), pivot.getZ());
        pose.matrix(bone).transformPosition(bonePivot, posedPivot);

        if (rig.cameraAnchoring() == EntityRig.CameraAnchoring.DISPLACEMENT) {
            restOf(asset.model())[bone].transformPosition(bonePivot, restPivot);
            posedPivot.sub(restPivot);
        }

        posedPivot.rotateY((float) Math.toRadians(-yaw));
        attachment.set(rig.cameraAnchoring(),
                posedPivot.x, posedPivot.y, posedPivot.z, rig.thirdPersonDistance());
    }

    /**
     * What the local player's model says about the camera this frame.
     *
     * <p>Held here rather than on the camera because the model is what says it,
     * and the stage is the only thing that has one. Reset to
     * {@link EntityRig.CameraAnchoring#NONE} every frame, so a frame in which the
     * local player is not drawn leaves the camera on the entity's own eye height
     * rather than on a stale offset.
     *
     * @return the live attachment; read it, do not keep it.
     */
    public CameraAttachment cameraAttachment() {
        return attachment;
    }

    private Matrix4f[] restOf(EntityModel model) {
        return rests.computeIfAbsent(model, m -> m.skeleton().restWorldMatrices());
    }

    private Pose poseOf(EntityAsset asset) {
        return poses.computeIfAbsent(asset.model(), model -> new Pose(model.skeleton()));
    }

    /**
     * The state machine for one entity, bound the first time it is seen.
     *
     * <p>Nothing here decides what plays. Gameplay &mdash; which for locomotion is
     * {@link MovementParameters} measuring what the client can already see &mdash;
     * sets parameters, and the graph decides states. That inversion is the whole
     * point of §8: it is what lets the same graph run on the server and the client
     * and reach the same answer, and what stops a designer needing a programmer to
     * retime a transition.
     *
     * @return the entity's player, or {@code null} when its model has no graph.
     */
    private GraphPlayer playerOf(int entityId, EntityAsset asset) {
        GraphPlayer player = players.get(entityId);
        if (player != null) {
            return player;
        }

        GraphBinding binding = animations.bindingFor(asset);
        if (binding == null) {
            return null;
        }

        player = new GraphPlayer(binding);
        player.evaluator().reset(serverTick.tick());
        players.put(entityId, player);
        return player;
    }

    /** @return how many entities were submitted last frame, for the debug readout. */
    public int lastDrawn() {
        return lastEntities;
    }

    /** @return how many part draws that cost, which is the number that will not scale. */
    public int lastParts() {
        return lastParts;
    }
}
