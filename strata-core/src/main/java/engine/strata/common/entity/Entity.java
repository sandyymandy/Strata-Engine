package engine.strata.common.entity;

import engine.helios.physics.RigidBody;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.PersistentDataHolder;
import engine.strata.api.registry.Identifier;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.util.Gender;
import engine.strata.common.util.Transform;
import engine.strata.common.util.ServerTick;
import engine.strata.common.util.Vec3d;
import engine.strata.common.util.math.Random;
import engine.strata.common.world.World;
import org.joml.Quaternionf;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static engine.strata.common.util.math.Math.toRadians;

/**
 * The base of every world object: a positioned, orientable thing that ticks. It carries a
 * double-precision world position, a velocity, head and body angles, collision dimensions
 * from its {@link EntityKey}, a stable {@link UUID}, and the previous-tick state rendering
 * interpolates against.
 *
 * <p>Simulation advances on the fixed tick through {@link #tick()}; rendering interpolates
 * between ticks, so motion is smooth regardless of framerate.
 */
public abstract class Entity extends RigidBody
        implements PersistentDataHolder {

    /**
     * Addon data attached to this entity, or {@code null} until something asks for
     * it. Null rather than an empty container because most entities never carry any.
     */
    private DataContainer persistentData;

    /**
     * The addon data attached to this entity, allocated on first use.
     *
     * <p><b>Held in memory only.</b> Entities are not yet written to disk: that needs the
     * surrounding lifecycle — despawn on chunk unload, respawn on load, physics body
     * registration — which belongs to the entity system rather than the data format.
     */
    @Override
    public DataContainer persistentData() {
        if (persistentData == null) {
            persistentData = DataContainer.create();
        }
        return persistentData;
    }

    @Override
    public boolean hasPersistentData() {
        return persistentData != null && !persistentData.isEmpty();
    }

    private static final AtomicInteger CURRENT_ID = new AtomicInteger();

    protected final EntityKey<?> key;
    protected final World world;

    // ══════════════════════════════════════════════════════════════════════════
    // Head and body rotation
    // ══════════════════════════════════════════════════════════════════════════

    private float headYaw;
    private float headPitch;
    private float bodyYaw;

    /**
     * How far the body may turn towards its direction of travel in a second.
     *
     * <p>A full turn in half a second: fast enough that walking into a corner does not
     * leave the torso trailing, slow enough to read as a turn rather than a snap.
     */
    private static final float BODY_TURN_DEGREES_PER_SECOND = 720.0f;

    /**
     * How far an entity must move in a tick to count as travelling, squared.
     *
     * <p>A hundredth of a block, which is under a fifth of a walking step at this tick
     * rate and far above the drift a body resting on a slope produces. Without a floor,
     * an entity standing still would take its heading from whichever way the solver
     * nudged it last.
     */
    private static final double MOVING_THRESHOLD_SQUARED = 1.0e-4;

    /**
     * How far the head may turn before the body has to come with it. Inside this angle the
     * head moves alone, which is what makes a character read as glancing rather than
     * pivoting; past it the body is dragged round so the lead never exceeds it.
     */
    private static final float MAX_HEAD_ROTATION = 60.0f;

    // ══════════════════════════════════════════════════════════════════════════
    // Model transform and interpolation state
    // ══════════════════════════════════════════════════════════════════════════

    /** Position, rotation and scale offset applied to the model from the entity origin. */
    protected final Transform modelTransform = new Transform();

    /** Last tick's state, which rendering interpolates from towards the current one. */
    public double prevX, prevY, prevZ;
    public float prevHeadYaw, prevHeadPitch, prevBodyYaw;
    public Quaternionf prevRotationQuat = new Quaternionf();

    // ══════════════════════════════════════════════════════════════════════════
    // Identity
    // ══════════════════════════════════════════════════════════════════════════

    public float eyeHeight = 1.62f;
    protected UUID uuid = UUID.randomUUID();
    private final int id = CURRENT_ID.incrementAndGet();
    protected final Random random = new Random(System.currentTimeMillis() + id);
    private final Identifier entityId;

    // ══════════════════════════════════════════════════════════════════════════
    // Model variants
    // ══════════════════════════════════════════════════════════════════════════

    /** Selects which mesh groups are visible; {@code UNKNOWN} leaves the model's own default. */
    private Gender gender = Gender.UNKNOWN;

    /*
     * Capability flags read from the EntityKey, describing what the model has rather than
     * what is switched on. A preference below can only take effect where the matching
     * capability is present.
     */
    private final boolean supportsGenders;
    private final boolean supportsNSFW;

    private boolean nudeMode = true;

    public Entity(EntityKey<?> key, World world) {
        this.key = key;
        this.world = world;
        this.transform.getPosition().set(Vec3d.ZERO);
        this.entityId = key.getEntityId();

        this.supportsGenders = key.supportsGenders();
        this.supportsNSFW = key.supportsNSFW();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Tick
    // ══════════════════════════════════════════════════════════════════════════

    @Override
    public void tick() {
        /*
         * Measured before prevX and prevZ are overwritten, because they are about to
         * become this tick's position and the step just taken would be lost with them.
         */
        double stepX = this.getPosition().getX() - this.prevX;
        double stepZ = this.getPosition().getZ() - this.prevZ;

        this.prevX = this.getPosition().getX();
        this.prevY = this.getPosition().getY();
        this.prevZ = this.getPosition().getZ();
        this.prevHeadYaw = this.headYaw;
        this.prevHeadPitch = this.headPitch;
        this.prevBodyYaw = this.bodyYaw;
        this.prevRotationQuat.set(this.getRotation());

        turnBodyTowardsTravel(stepX, stepZ);
        updateBodyRotation();
        this.getRotation().rotationY((float) Math.toRadians(-this.bodyYaw));

        super.tick();
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Model variants
    // ══════════════════════════════════════════════════════════════════════════

    public Gender getGender() {
        return gender;
    }

    /** Ignored unless {@link #supportsGenders()}. */
    public void setGender(Gender gender) {
        if (gender != null && this.gender != gender) {
            this.gender = gender;
        }
    }

    /** Whether the model has gender-specific mesh groups — a capability, not a toggle. */
    public boolean supportsGenders() {
        return supportsGenders;
    }

    /** Whether the model has the corresponding bones — a capability, not a toggle. */
    public boolean supportsNSFW() {
        return supportsNSFW;
    }

    public boolean isNudeMode() {
        return nudeMode;
    }

    /** Ignored unless {@link #supportsNSFW()}. */
    public void setNudeMode(boolean nudeMode) {
        this.nudeMode = nudeMode;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Head tracking
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Turns the body only once the head has run out of neck: inside
     * {@link #MAX_HEAD_ROTATION} it does not move at all, and past it the body is placed so
     * the head leads by exactly that much.
     *
     * <p><b>The body must wait rather than follow.</b> Every degree of head turn a viewer
     * sees is a degree the body did not take, so a body that eased towards the head would
     * collapse the gap within a few ticks and leave a head bone driven from it barely
     * rotating — a character pivoting from the waist for the smallest glance.
     *
     * <p>No easing on the way round either. The head cannot exceed the limit, so the body
     * must move exactly as far as the head went past it, or the neck stretches while it
     * catches up.
     */
    /**
     * Turns the body towards the way it is actually travelling, while it is travelling.
     *
     * <p>Standing still, the body waits for the neck to run out &mdash; see
     * {@link #updateBodyRotation()}. Walking, it should not: a character who strafes
     * across a room while their torso stays pointed at where they were looking a moment
     * ago reads as broken long before anybody works out why.
     *
     * <p><b>Travel rather than look.</b> Facing the head would be simpler and would be
     * wrong the moment somebody walks sideways: the body would face the wall while the
     * legs carried it along it. Facing the direction of travel puts the body where the
     * feet are going and leaves the head leading it, which is what the neck limit then
     * caps.
     *
     * <p>Turned at a rate rather than snapped. A body that reached its target in one tick
     * would flick between headings on any path that curves, and at eighty ticks a second
     * that reads as a jitter rather than as a turn.
     *
     * @param stepX how far it moved along X last tick, in blocks.
     * @param stepZ how far it moved along Z last tick, in blocks.
     */
    private void turnBodyTowardsTravel(double stepX, double stepZ) {
        double distanceSquared = stepX * stepX + stepZ * stepZ;
        if (distanceSquared < MOVING_THRESHOLD_SQUARED) {
            return;
        }

        /*
         * The yaw that faces a direction, in the convention getLookDirection3D uses:
         * +x at yaw 90, -z at yaw zero.
         */
        float travelYaw = (float) Math.toDegrees(Math.atan2(stepX, -stepZ));

        float turn = normalizeAngle(travelYaw - bodyYaw);
        float most = (float) (BODY_TURN_DEGREES_PER_SECOND * ServerTick.SECONDS_PER_TICK);
        if (turn > most) {
            turn = most;
        } else if (turn < -most) {
            turn = -most;
        }
        bodyYaw = normalizeAngle(bodyYaw + turn);
    }

    private void updateBodyRotation() {
        float lead = normalizeAngle(headYaw - bodyYaw);
        if (Math.abs(lead) <= MAX_HEAD_ROTATION) {
            return;
        }
        bodyYaw = normalizeAngle(headYaw - Math.signum(lead) * MAX_HEAD_ROTATION);
    }

    /** Normalises to {@code [-180, 180]}. */
    private float normalizeAngle(float angle) {
        angle = angle % 360.0f;
        if (angle > 180.0f) angle -= 360.0f;
        else if (angle < -180.0f) angle += 360.0f;
        return angle;
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Movement
    // ══════════════════════════════════════════════════════════════════════════

    /** Requests an upward impulse, which the solver applies only from the ground. */
    public void jump(double jumpVelocity) {
        if (noClip) {
            return;
        }
        this.jumpRequested = true;
        this.jumpSpeed = (float) jumpVelocity;
    }

    /**
     * Accelerates towards a velocity relative to where the head is facing. {@code forward}
     * and {@code strafe} are each in {@code [-1, 1]}, and the diagonal is normalised, so
     * moving on two axes is no faster than one.
     */
    public void moveRelative(float forward, float strafe, float speed) {
        double yawRad = Math.toRadians(this.getHeadYaw());
        double forwardX = Math.sin(-yawRad);
        double forwardZ = Math.cos(-yawRad);
        double rightX = Math.cos(yawRad);
        double rightZ = Math.sin(yawRad);

        double targetX = (forwardX * forward) + (rightX * strafe);
        double targetZ = (forwardZ * forward) + (rightZ * strafe);

        double len = Math.sqrt(targetX * targetX + targetZ * targetZ);
        if (len > 0.01) {
            targetX = (targetX / len) * speed;
            targetZ = (targetZ / len) * speed;
        }

        /* Less authority in the air than on the ground. */
        double accel = isOnGround() ? 0.25 : 0.1;
        double newX = velocity.getX() + (targetX - velocity.getX()) * accel;
        double newZ = velocity.getZ() + (targetZ - velocity.getZ()) * accel;
        this.velocity = new Vec3d(newX, velocity.getY(), newZ);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Model
    // ══════════════════════════════════════════════════════════════════════════

    /** The identifier a renderer resolves this entity's model from. */
    public Identifier getModelId() {
        return this.entityId;
    }

    public Transform getModelTransform() {
        return modelTransform;
    }

    public void setModelPosition(float x, float y, float z) {
        modelTransform.getPosition().set(x, y, z);
    }

    public void setModelPosition(Vec3d pos) {
        modelTransform.getPosition().set(pos.getX(), pos.getY(), pos.getZ());
    }

    public void setModelRotationDegrees(float yaw, float pitch, float roll) {
        modelTransform.getRotation().rotationZYX(
                toRadians(roll),
                toRadians(pitch),
                toRadians(yaw)
        );
    }

    public void setModelRotation(float pitch, float yaw, float roll) {
        modelTransform.getRotation().rotationZYX(roll, pitch, yaw);
    }

    public void setModelRotation(Quaternionf rotation) {
        modelTransform.getRotation().set(rotation);
    }

    public void setModelScale(float scale) {
        modelTransform.getScale().set(scale, scale, scale);
    }

    public void setModelScale(float x, float y, float z) {
        modelTransform.getScale().set(x, y, z);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Access
    // ══════════════════════════════════════════════════════════════════════════

    public void setHeadYaw(float yaw) {
        this.headYaw = yaw;
    }

    public void setHeadPitch(float pitch) {
        this.headPitch = pitch;
    }

    public float getHeadYaw() {
        return headYaw;
    }

    /**
     * The look direction as a unit-length {@code [x, y, z]}, from head yaw and pitch
     * together. Same convention as the raycaster: {@code +x} at yaw 90, {@code -z} at yaw
     * zero, and {@code y} inverted from pitch.
     */
    public double[] getLookDirection3D() {
        double yawRad   = Math.toRadians(headYaw);
        double pitchRad = Math.toRadians(headPitch);
        double cosPitch = Math.cos(pitchRad);
        return new double[]{
             Math.sin(yawRad)  * cosPitch,
            -Math.sin(pitchRad),
            -Math.cos(yawRad)  * cosPitch
        };
    }

    /** World-space eye position: feet plus eye height. */
    public Vec3d getEyePosition() {
        return getPosition().add(0.0, eyeHeight, 0.0);
    }

    public float getHeadPitch() {
        return headPitch;
    }

    public float getBodyYaw() {
        return bodyYaw;
    }

    public float getMaxHeadRotation() {
        return MAX_HEAD_ROTATION;
    }

    public void setBodyYaw(float yaw) {
        this.bodyYaw = yaw;
        this.getRotation().rotationY((float) Math.toRadians(-yaw));
    }

    public float getEyeHeight() {
        return eyeHeight;
    }

    public void setEyeHeight(float h) {
        this.eyeHeight = h;
    }

    public EntityKey<?> getKey() {
        return key;
    }

    public EntityKey<?> getEntityKey() {
        return key;
    }

    public World getWorld() {
        return world;
    }

    public int getId() {
        return id;
    }

    public UUID getUuid() {
        return uuid;
    }

    public Identifier getEntityId() {
        return entityId;
    }
}