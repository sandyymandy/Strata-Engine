package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.BodyFilter;
import com.github.stephengold.joltjni.BroadPhaseLayerFilter;
import com.github.stephengold.joltjni.CapsuleShape;
import com.github.stephengold.joltjni.CharacterVirtual;
import com.github.stephengold.joltjni.CharacterVirtualSettings;
import com.github.stephengold.joltjni.ExtendedUpdateSettings;
import com.github.stephengold.joltjni.ObjectLayerFilter;
import com.github.stephengold.joltjni.Plane;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.RotatedTranslatedShapeSettings;
import com.github.stephengold.joltjni.ShapeFilter;
import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.enumerate.EBackFaceMode;
import com.github.stephengold.joltjni.enumerate.EGroundState;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CharacterController
// ===============================================================

/**
 * A Jolt {@link CharacterVirtual} wrapper that turns per-tick movement intent
 * into collision-correct motion for one entity.
 *
 * <p>Entities are characters rather than free rigid bodies: they should walk,
 * slide, and step up terrain without tumbling or spinning. {@code CharacterVirtual}
 * provides exactly that &mdash; a capsule that resolves collisions, climbs small
 * steps, and sticks to slopes &mdash; while still reacting to per-block surface
 * materials through its ground contact.
 *
 * <p>Each tick the owning system supplies a desired horizontal velocity (from
 * input or AI) and a jump request. The controller composes the final velocity in
 * the standard character pattern: keep vertical velocity for gravity and jumps,
 * apply the requested horizontal velocity, blend in ground friction, and let the
 * supporting block's {@link PhysicsMaterialType} shape the result. On ice the
 * horizontal velocity is retained across ticks so the character glides; in honey
 * a speed cap and heavy damping slow it to a wade; on a bouncy block an upward
 * impulse is injected on landing.
 *
 * <p>The character is stepped with {@code extendedUpdate}, which folds stair
 * stepping and floor sticking into the move. Movement runs against the same
 * fixed {@link PhysicsWorld#FIXED_TIME_STEP} as the rest of the simulation.
 */
public final class CharacterController {

    private static final Logger LOG = CoreLogger.get(CharacterController.class);

    // ═══════════════════════════════════════════════════════════════════════
    // Shape tuning
    // ═══════════════════════════════════════════════════════════════════════

    private static final float MAX_SLOPE_ANGLE_RADIANS = (float) Math.toRadians(46.0);
    private static final float CHARACTER_PADDING = 0.02f;
    private static final float PENETRATION_RECOVERY_SPEED = 1.0f;
    private static final float PREDICTIVE_CONTACT_DISTANCE = 0.1f;

    /**
     * How far down the character snaps to stay glued to the floor each step.
     * Without this, walking over the seams between per-block collision boxes lets
     * the capsule momentarily leave the ground and drop back, producing the
     * "bumpy road" bobbing on flat terrain.
     */
    private static final float STICK_TO_FLOOR_STEP_DOWN = 0.3f;

    /** Maximum height the character steps up without jumping (one block plus slack). */
    private static final float WALK_STAIRS_STEP_UP = 0.4f;

    /** Baseline horizontal damping applied each tick when not overridden by a material. */
    private static final float DEFAULT_GROUND_DAMPING = 0.80f;

    /** Restitution threshold above which a ground material bounces the character. */
    private static final float BOUNCE_RESTITUTION_THRESHOLD = 0.5f;

    /** Downward speed (blocks/s) below which a landing on a bouncy block triggers a rebound. */
    private static final float BOUNCE_TRIGGER_SPEED = 3.0f;

    private final PhysicsWorld physics;
    private final CharacterVirtual character;
    private final float radius;
    private final float height;

    /*
     * Reusable default filters — the character collides with everything the
     * layer scheme already permits, so no extra filtering is needed here.
     */
    private final BroadPhaseLayerFilter bpFilter = new BroadPhaseLayerFilter();
    private final ObjectLayerFilter objFilter = new ObjectLayerFilter();
    private final BodyFilter bodyFilter = new BodyFilter();
    private final ShapeFilter shapeFilter = new ShapeFilter();
    private final ExtendedUpdateSettings updateSettings = new ExtendedUpdateSettings();

    private boolean active = true;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Builds a capsule character of the given dimensions at a start position.
     *
     * @param physics the physics world the character belongs to.
     * @param radius  the capsule radius in blocks.
     * @param height  the total capsule height in blocks (must exceed
     *                {@code 2 * radius}).
     * @param startX  initial world X of the character's feet.
     * @param startY  initial world Y of the character's feet.
     * @param startZ  initial world Z of the character's feet.
     */
    public CharacterController(PhysicsWorld physics, float radius, float height,
                               double startX, double startY, double startZ) {
        this.physics = physics;
        this.radius = radius;
        this.height = height;

        float cylinderHalfHeight = Math.max(0.01f, (height - 2.0f * radius) * 0.5f);

        /*
         * Build a capsule whose origin sits at the character's feet: offset the
         * capsule up by radius + half the cylinder so the feet touch y = 0 in
         * local space. This keeps getPosition() aligned with the entity's
         * feet-based world position.
         */
        CapsuleShape capsule = new CapsuleShape(cylinderHalfHeight, radius);
        RotatedTranslatedShapeSettings shapeSettings = new RotatedTranslatedShapeSettings(
                new Vec3(0.0f, radius + cylinderHalfHeight, 0.0f), Quat.sIdentity(), capsule);
        ShapeRefC shape = shapeSettings.create().get();

        CharacterVirtualSettings settings = new CharacterVirtualSettings();
        settings.setShape(shape);
        settings.setMaxSlopeAngle(MAX_SLOPE_ANGLE_RADIANS);
        settings.setBackFaceMode(EBackFaceMode.CollideWithBackFaces);
        settings.setCharacterPadding(CHARACTER_PADDING);
        settings.setPenetrationRecoverySpeed(PENETRATION_RECOVERY_SPEED);
        settings.setPredictiveContactDistance(PREDICTIVE_CONTACT_DISTANCE);
        /*
         * Enhanced internal edge removal is the key fix for the "bumpy road"
         * bobbing: it stops the capsule from catching on the shared edges between
         * adjacent per-block collision boxes, so a flat floor made of many unit
         * cubes behaves like one smooth surface.
         */
        settings.setEnhancedInternalEdgeRemoval(true);
        /*
         * Give the character an inner rigid body so it has presence in the world:
         * ray casts and other bodies can see it, and fast movers won't tunnel
         * through it in a single step.
         */
        settings.setInnerBodyShape(shape);
        settings.setInnerBodyLayer(PhysicsLayers.OBJECT_MOVING);
        // Accept contacts on the lower sphere of the capsule as "ground".
        settings.setSupportingVolume(new Plane(new Vec3(0.0f, 1.0f, 0.0f), -radius));

        this.character = new CharacterVirtual(
                settings, new RVec3(startX, startY, startZ), Quat.sIdentity(), 0L, physics.system());

        /*
         * Configure the extended update so the character sticks to the floor on
         * the way down and steps up small ledges without a jump. The step-down
         * vector points along -up; the step-up vector along +up.
         */
        updateSettings.setStickToFloorStepDown(new Vec3(0.0f, -STICK_TO_FLOOR_STEP_DOWN, 0.0f));
        updateSettings.setWalkStairsStepUp(new Vec3(0.0f, WALK_STAIRS_STEP_UP, 0.0f));

        settings.close();
        shapeSettings.close();
        capsule.close();

        LOG.debug("[CharacterController] - Init - Character created (r={}, h={})", radius, height);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Per-tick movement
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances the character by one fixed step given the frame's movement intent.
     *
     * <p>The final velocity is composed as: retain vertical velocity for gravity
     * and jumps; drive horizontal velocity toward the request, damped by ground
     * friction and shaped by the supporting block's material; then apply gravity
     * for the step and run the collision-aware extended update.
     *
     * @param desiredVelX horizontal target velocity X in blocks/s.
     * @param desiredVelZ horizontal target velocity Z in blocks/s.
     * @param jump        {@code true} to jump this tick if grounded.
     * @param jumpSpeed   upward launch speed in blocks/s applied on a jump.
     * @param groundMaterial the material of the block the character stands on, or
     *                    {@code null} when airborne or over an unknown block.
     */
    public void move(double desiredVelX, double desiredVelZ, boolean jump, float jumpSpeed,
                     PhysicsMaterialType groundMaterial) {
        requireActive();

        float dt = PhysicsWorld.FIXED_TIME_STEP;
        Vec3 current = character.getLinearVelocity();

        boolean grounded = character.getGroundState() == EGroundState.OnGround;

        // Horizontal velocity handling depends on whether the surface is slippery.
        float damping = DEFAULT_GROUND_DAMPING;
        float speedMul = 1.0f;
        boolean slippery = groundMaterial == PhysicsMaterialType.ICE;
        if (groundMaterial != null && groundMaterial.overridesDamping()) {
            /*
             * Convert a per-second damping figure into a per-tick retention
             * factor. Higher material damping -> more velocity bled off each
             * tick, giving honey its heavy, sticky feel.
             */
            damping = (float) Math.max(0.0, 1.0 - groundMaterial.linearDamping() * dt);
        }
        if (groundMaterial != null) {
            speedMul = groundMaterial.speedMultiplier();
        }

        double targetVelX = desiredVelX * speedMul;
        double targetVelZ = desiredVelZ * speedMul;

        float newVelX;
        float newVelZ;
        if (grounded && slippery && targetVelX == 0.0 && targetVelZ == 0.0) {
            /*
             * On ice with no input, bleed off only a tiny fraction of momentum
             * each tick (proportional to the material's low friction) so the
             * character keeps gliding rather than stopping dead.
             */
            float retain = 1.0f - groundMaterial.friction();
            newVelX = current.getX() * retain;
            newVelZ = current.getZ() * retain;
        } else if (grounded) {
            // Blend current toward target under material-aware damping.
            newVelX = (float) (current.getX() + (targetVelX - current.getX()) * (1.0f - damping));
            newVelZ = (float) (current.getZ() + (targetVelZ - current.getZ()) * (1.0f - damping));
        } else {
            // Airborne: limited air control, mostly preserve momentum.
            final float airControl = 0.10f;
            newVelX = (float) (current.getX() + (targetVelX - current.getX()) * airControl);
            newVelZ = (float) (current.getZ() + (targetVelZ - current.getZ()) * airControl);
        }

        float newVelY = current.getY();

        if (grounded) {
            /*
             * Cancel residual downward velocity so gravity does not accumulate
             * while resting on the ground.
             */
            if (newVelY < 0.0f) {
                newVelY = 0.0f;
            }
            // Bouncy surfaces rebound a fast landing.
            if (groundMaterial != null
                    && groundMaterial.restitution() >= BOUNCE_RESTITUTION_THRESHOLD
                    && current.getY() <= -BOUNCE_TRIGGER_SPEED) {
                newVelY = -current.getY() * groundMaterial.restitution();
            }
            if (jump) {
                newVelY = jumpSpeed;
            }
        }

        // Apply gravity for this step.
        Vec3 gravity = physics.gravity();
        newVelY += gravity.getY() * dt;

        character.setLinearVelocity(new Vec3(newVelX, newVelY, newVelZ));

        character.extendedUpdate(dt, gravity, updateSettings,
                bpFilter, objFilter, bodyFilter, shapeFilter, physics.tempAllocator());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // State access
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the character's feet position world X. */
    public double positionX() {
        return character.getPosition().xx();
    }

    /** @return the character's feet position world Y. */
    public double positionY() {
        return character.getPosition().yy();
    }

    /** @return the character's feet position world Z. */
    public double positionZ() {
        return character.getPosition().zz();
    }

    /** @return {@code true} if the character is currently standing on ground. */
    public boolean isOnGround() {
        return character.getGroundState() == EGroundState.OnGround;
    }

    /**
     * Teleports the character to a world position, bypassing collision. Use for
     * spawn, respawn, or editor moves &mdash; not for normal movement.
     *
     * @param x world X of the feet.
     * @param y world Y of the feet.
     * @param z world Z of the feet.
     */
    public void teleport(double x, double y, double z) {
        requireActive();
        character.setPosition(new RVec3(x, y, z));
        character.setLinearVelocity(new Vec3(0.0f, 0.0f, 0.0f));
    }

    /** @return the capsule radius in blocks. */
    public float radius() {
        return radius;
    }

    /** @return the total capsule height in blocks. */
    public float height() {
        return height;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown
    // ═══════════════════════════════════════════════════════════════════════

    /** Releases the character's native resources. Idempotent. */
    public void destroy() {
        if (!active) {
            return;
        }
        active = false;
        character.close();
        updateSettings.close();
        shapeFilter.close();
        bodyFilter.close();
        objFilter.close();
        bpFilter.close();
    }

    private void requireActive() {
        if (!active) {
            throw new IllegalStateException(
                    "[CharacterController] - Error - Use of a destroyed character controller");
        }
    }
}
