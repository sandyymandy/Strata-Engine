package engine.helios.physics.jolt;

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
 * <p>The character is a capsule whose local origin sits at its feet. A
 * {@link RotatedTranslatedShapeSettings} offset lifts the capsule geometry up
 * by {@code radius + cylinderHalfHeight} so the bottom of the capsule
 * touches Y=0 in local space, keeping {@link #positionY()} aligned with the
 * entity's feet-based world coordinate.
 *
 * <p>{@link CharacterVirtualSettings#setEnhancedInternalEdgeRemoval(boolean)}
 * is enabled so the capsule does not snag on edges shared between the merged
 * sub-shapes inside one chunk section body. Ghost-block expansion
 * ({@link ChunkCollisionManager#SECTION_EXPAND}) ensures adjacent section
 * bodies always overlap at their shared face, so section boundaries are
 * also smooth.
 *
 * <p>Movement uses {@link CharacterVirtual#extendedUpdate}, which folds stair
 * stepping and floor sticking into a single call against the fixed
 * {@link PhysicsWorld#FIXED_TIME_STEP} step.
 */
public final class CharacterController {

    private static final Logger LOG = CoreLogger.get(CharacterController.class);

    // ═══════════════════════════════════════════════════════════════════════
    // Tuning constants
    // ═══════════════════════════════════════════════════════════════════════

    private static final float MAX_SLOPE_ANGLE_RADIANS  = (float) Math.toRadians(46.0);
    private static final float CHARACTER_PADDING         = 0.02f;
    private static final float PENETRATION_RECOVERY      = 1.0f;
    private static final float PREDICTIVE_CONTACT_DIST   = 0.1f;

    /**
     * How far down the character snaps to the floor each step. Large enough to
     * bridge the seam between adjacent merged sub-shapes on a flat surface
     * without pulling the character down steep slopes.
     */
    private static final float STICK_TO_FLOOR_STEP_DOWN = 0.3f;

    /** Maximum ledge height auto-stepped without a jump (just over one block). */
    private static final float WALK_STAIRS_STEP_UP       = 0.4f;

    /** Baseline horizontal velocity damping applied each tick when grounded. */
    private static final float DEFAULT_GROUND_DAMPING    = 0.80f;

    /** Ice friction: retain this fraction of horizontal momentum per tick. */
    private static final float ICE_MOMENTUM_RETAIN       = 0.98f;

    /** Restitution threshold above which a bouncy surface launches the entity. */
    private static final float BOUNCE_RESTITUTION_THRESHOLD = 0.5f;

    /** Minimum downward speed that triggers a bounce on a bouncy surface. */
    private static final float BOUNCE_TRIGGER_SPEED      = 3.0f;

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    private final PhysicsWorld       physics;
    private final CharacterVirtual   character;
    private final ExtendedUpdateSettings updateSettings = new ExtendedUpdateSettings();

    /*
     * Default all-pass filter instances reused every tick to avoid allocation.
     * The character collides with everything the layer scheme permits, so no
     * extra filtering is needed beyond what the broad phase already does.
     */
    private final BroadPhaseLayerFilter bpFilter    = new BroadPhaseLayerFilter();
    private final ObjectLayerFilter     objFilter   = new ObjectLayerFilter();
    private final com.github.stephengold.joltjni.BodyFilter bodyFilter = new com.github.stephengold.joltjni.BodyFilter();
    private final ShapeFilter           shapeFilter = new ShapeFilter();

    private final float radius;
    private final float height;
    private boolean active = true;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Builds a capsule character positioned with its feet at
     * ({@code startX}, {@code startY}, {@code startZ}).
     *
     * @param physics the owning physics world.
     * @param radius  capsule radius in blocks.
     * @param height  total capsule height in blocks (must exceed
     *                {@code 2 * radius}).
     * @param startX  initial feet world X.
     * @param startY  initial feet world Y.
     * @param startZ  initial feet world Z.
     */
    public CharacterController(PhysicsWorld physics, float radius, float height,
                               double startX, double startY, double startZ) {
        this.physics = physics;
        this.radius  = radius;
        this.height  = height;

        float cylHalf = Math.max(0.01f, (height - 2.0f * radius) * 0.5f);

        /*
         * Offset the capsule upward so its bottom hemisphere touches Y=0 in
         * local space. This makes character.getPosition() return the feet
         * position directly.
         */
        CapsuleShape capsule = new CapsuleShape(cylHalf, radius);
        RotatedTranslatedShapeSettings shapeSettings =
                new RotatedTranslatedShapeSettings(
                        new Vec3(0.0f, radius + cylHalf, 0.0f),
                        Quat.sIdentity(), capsule);
        ShapeRefC shape = shapeSettings.create().get();

        CharacterVirtualSettings settings = new CharacterVirtualSettings();
        settings.setShape(shape);
        settings.setMaxSlopeAngle(MAX_SLOPE_ANGLE_RADIANS);
        settings.setBackFaceMode(EBackFaceMode.CollideWithBackFaces);
        settings.setCharacterPadding(CHARACTER_PADDING);
        settings.setPenetrationRecoverySpeed(PENETRATION_RECOVERY);
        settings.setPredictiveContactDistance(PREDICTIVE_CONTACT_DIST);
        /*
         * Prevents the capsule from catching on shared edges between merged
         * sub-shapes inside the same compound body.
         */
        settings.setEnhancedInternalEdgeRemoval(true);
        settings.setInnerBodyShape(shape);
        settings.setInnerBodyLayer(PhysicsLayers.OBJECT_MOVING);
        settings.setSupportingVolume(new Plane(new Vec3(0.0f, 1.0f, 0.0f), -radius));

        this.character = new CharacterVirtual(
                settings, new RVec3(startX, startY, startZ),
                Quat.sIdentity(), 0L, physics.system());

        updateSettings.setStickToFloorStepDown(
                new Vec3(0.0f, -STICK_TO_FLOOR_STEP_DOWN, 0.0f));
        updateSettings.setWalkStairsStepUp(
                new Vec3(0.0f, WALK_STAIRS_STEP_UP, 0.0f));

        settings.close();
        shapeSettings.close();
        capsule.close();

        LOG.debug("[CharacterController] - Init - CharacterVirtual created (r={}, h={})",
                radius, height);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Per-tick movement
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances the character by one fixed step given this tick's movement intent.
     *
     * <p>Horizontal velocity is driven toward the target, blended by ground
     * damping and shaped by the supporting block's material — ice retains
     * momentum so the entity glides, honey damps aggressively, bouncy surfaces
     * inject an upward impulse on landing. Gravity is applied for the step;
     * vertical velocity is only overridden for a jump.
     *
     * @param desiredVelX    horizontal target velocity X in blocks/s.
     * @param desiredVelZ    horizontal target velocity Z in blocks/s.
     * @param jump           {@code true} to jump this tick if grounded.
     * @param jumpSpeed      upward launch speed in blocks/s applied on jump.
     * @param groundMaterial the material of the block under the character, or
     *                       {@code null} when airborne.
     */
    public void move(double desiredVelX, double desiredVelZ,
                     boolean jump, float jumpSpeed,
                     PhysicsMaterialType groundMaterial) {
        requireActive();

        float dt      = PhysicsWorld.FIXED_TIME_STEP;
        Vec3  current = character.getLinearVelocity();
        boolean grounded = isOnGround();

        // ── Horizontal blend ────────────────────────────────────────────────
        float newVelX;
        float newVelZ;

        boolean slippery = (groundMaterial == PhysicsMaterialType.ICE);

        if (grounded && slippery && desiredVelX == 0.0 && desiredVelZ == 0.0) {
            /*
             * On ice with no input: bleed off only a tiny fraction of momentum
             * per tick so the entity keeps gliding rather than stopping dead.
             */
            newVelX = current.getX() * ICE_MOMENTUM_RETAIN;
            newVelZ = current.getZ() * ICE_MOMENTUM_RETAIN;
        } else {
            float damping = DEFAULT_GROUND_DAMPING;
            float speedMul = 1.0f;
            if (groundMaterial != null && groundMaterial.overridesDamping()) {
                damping = (float) Math.max(0.0, 1.0 - groundMaterial.linearDamping() * dt);
            }
            if (groundMaterial != null) {
                speedMul = groundMaterial.speedMultiplier();
            }

            double targetX = desiredVelX * speedMul;
            double targetZ = desiredVelZ * speedMul;

            if (grounded) {
                newVelX = (float) (current.getX() + (targetX - current.getX()) * (1.0f - damping));
                newVelZ = (float) (current.getZ() + (targetZ - current.getZ()) * (1.0f - damping));
            } else {
                final float airControl = 0.10f;
                newVelX = (float) (current.getX() + (targetX - current.getX()) * airControl);
                newVelZ = (float) (current.getZ() + (targetZ - current.getZ()) * airControl);
            }
        }

        // ── Vertical ────────────────────────────────────────────────────────
        float newVelY = current.getY();
        if (grounded) {
            if (newVelY < 0.0f) {
                newVelY = 0.0f;
            }
            /*
             * Bouncy surface: if the entity arrived fast enough, reflect
             * downward velocity upward scaled by the material's restitution.
             */
            if (groundMaterial != null
                    && groundMaterial.restitution() >= BOUNCE_RESTITUTION_THRESHOLD
                    && current.getY() <= -BOUNCE_TRIGGER_SPEED) {
                newVelY = -current.getY() * groundMaterial.restitution();
            }
            if (jump) {
                newVelY = jumpSpeed;
            }
        }

        newVelY += physics.gravity().getY() * dt;

        character.setLinearVelocity(new Vec3(newVelX, newVelY, newVelZ));
        character.extendedUpdate(
                dt, physics.gravity(), updateSettings,
                bpFilter, objFilter, bodyFilter, shapeFilter,
                physics.tempAllocator());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // State access
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the character's feet world X. */
    public double positionX() {
        return character.getPosition().xx();
    }

    /** @return the character's feet world Y. */
    public double positionY() {
        return character.getPosition().yy();
    }

    /** @return the character's feet world Z. */
    public double positionZ() {
        return character.getPosition().zz();
    }

    /** @return {@code true} when the character is standing on ground. */
    public boolean isOnGround() {
        return character.getGroundState() == EGroundState.OnGround;
    }

    /**
     * Teleports the character to a feet position, clearing velocity.
     *
     * @param x world X of feet.
     * @param y world Y of feet.
     * @param z world Z of feet.
     */
    public void teleport(double x, double y, double z) {
        requireActive();
        character.setPosition(new RVec3(x, y, z));
        character.setLinearVelocity(new Vec3(0.0f, 0.0f, 0.0f));
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown
    // ═══════════════════════════════════════════════════════════════════════

    /** Releases the character's native resources. Idempotent. */
    public void destroy() {
        if (!active) return;
        active = false;
        character.close();
        updateSettings.close();
        shapeFilter.close();
        bodyFilter.close();
        objFilter.close();
        bpFilter.close();
        LOG.debug("[CharacterController] - Destroy - Released");
    }

    /** @return the capsule radius in blocks. */
    public float radius() { return radius; }

    /** @return the total capsule height in blocks. */
    public float height() { return height; }

    private void requireActive() {
        if (!active) throw new IllegalStateException(
                "[CharacterController] - Error - Use of a destroyed controller");
    }
}
