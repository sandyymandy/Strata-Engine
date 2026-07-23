package engine.strata.core.entity.entities;

import engine.helios.physics.core.PhysicsConfig;
import engine.helios.physics.entity.CharacterSolver;
import engine.strata.core.entity.Entity;
import engine.strata.core.entity.util.EntityKey;
import engine.strata.core.input.Keybinds;
import engine.strata.core.interaction.InteractionManager;
import engine.strata.core.util.Vec3d;
import engine.strata.core.util.math.BlockRaycast;
import engine.strata.core.world.World;

import java.util.List;

// ===============================================================
// PlayerEntity
// ===============================================================

/**
 * The local player: an {@link Entity} whose per-tick movement is driven by the
 * keybind layer and whose look angles are driven by mouse input.
 *
 * <p>This pass implements free-fly (noclip) movement so the world is walkable
 * end to end while the rigid-body physics and collision systems remain a later
 * addition. The player is the camera's focus, so moving it moves the view, and
 * the world uses the player's position to stream chunks. Block interaction
 * (place/remove raycasting) is likewise deferred with the physics/raycast
 * systems; the movement and look wiring here is what the render and world layers
 * depend on now.
 */
public class PlayerEntity extends Entity {


    private static final org.apache.logging.log4j.Logger LOG =
            engine.strata.core.util.CoreLogger.get(PlayerEntity.class);

    /** Max distance (in blocks) at which the player can interact with blocks. */
    private static final float REACH = 10;

    /** Unified interaction manager — owns holding state, block picker, input routing. */
    private final InteractionManager interactions = new InteractionManager(this);

    /**
     * The block the player is currently looking at.
     * Updated every tick — read by MasterRenderer for the outline.
     * Null when looking at air or beyond reach.
     */
    private volatile BlockRaycast.RaycastResult targetedBlock = null;

    // ── Entity morphing ───────────────────────────────────────────────────────

    /**
     * The EntityKey the player currently appears as.
     * Null = use the player's own renderer (no morph).
     */
    private EntityKey<?> morphTarget = null;

    /** Cached ordered list of all registered entity types for cycling. */
    private List<EntityKey<?>> morphList = null;

    /** Index into morphList for the current morph (−1 = no morph / player). */
    private int morphIndex = -1;

    // ─────────────────────────────────────────────────────────────────────────

    public PlayerEntity(EntityKey<?> key, World world) {
        super(key, world);
        setModelPosition(0, 0, 0.1f);
        /*
         * Start in physics-driven walking. The physics world only streams
         * collision bodies for terrain that has finished generating, so a brief
         * fall at spawn is possible until the ground under the player loads; the
         * player can press the fly key (G) to free-fly at any time.
         */
        setNoClip(false);
    }

    // Movement speeds
    private float groundSpeed = 7f; // blocks per second (similar to Minecraft sprint)
    private float airSpeed = 0.02f; // Air control multiplier
    private float jumpStrength = 15.0f; // Upward velocity for jumping

    @Override
    public void tick() {
        super.tick();

        // Handle movement using rigid body physics
        handleMovement();

        // Update the block the player is looking at (used for both interaction
        // and the outline rendered by MasterRenderer).
        updateTargetedBlock();

        interactions.tick();
        handleMorph();
    }

    // ── Movement ──────────────────────────────────────────────────────────────

    private void handleMovement() {
        // Toggle free-fly (noclip) on/off.
        if (Keybinds.FLY.isJustPressedTick()) {
            setNoClip(!isNoClip());
        }

        float forward = 0;
        float strafe = 0;
        float vertical = 0;

        if (Keybinds.FORWARDS.isPressedTick()) forward -= 1;
        if (Keybinds.BACKWARDS.isPressedTick()) forward += 1;
        if (Keybinds.RIGHT.isPressedTick()) strafe += 1;
        if (Keybinds.LEFT.isPressedTick()) strafe -= 1;
        if (Keybinds.UP.isPressedTick()) vertical += 1;
        if (Keybinds.DOWN.isPressedTick()) vertical -= 1;
        /*
         * In fly mode, also accept the jump key (space) to ascend and the crouch
         * key (shift) to descend, matching the usual creative-fly control scheme
         * alongside the dedicated UP/DOWN keys.
         */
        if (noClip) {
            if (Keybinds.JUMP.isPressedTick()) vertical += 1;
            if (Keybinds.CROUCH.isPressedTick()) vertical -= 1;
        }

        // Speed selection.
        float speed = groundSpeed;
        if (Keybinds.FAST.isPressedTick()) {
            speed = 12.0f;
        } else if (Keybinds.CROUCH.isPressedTick()) {
            speed = 4.0f;
        }

        if (noClip) {
            handleFlyMovement(forward, strafe, vertical, speed);
        } else {
            handleWalkMovement(forward, strafe, speed);
        }
    }

    /**
     * Free-fly movement: the physics manager teleports the character to the
     * position computed here, so we move the transform directly. Direction is
     * taken from the head yaw; vertical is straight up/down.
     */
    private void handleFlyMovement(float forward, float strafe, float vertical, float speed) {
        if (forward == 0 && strafe == 0 && vertical == 0) {
            return;
        }
        double yawRad = Math.toRadians(getHeadYaw());
        double forwardX = Math.sin(-yawRad);
        double forwardZ = Math.cos(-yawRad);
        double rightX = Math.cos(yawRad);
        double rightZ = Math.sin(yawRad);

        double dirX = forwardX * forward + rightX * strafe;
        double dirZ = forwardZ * forward + rightZ * strafe;
        double len = Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (len > 0.01) {
            dirX /= len;
            dirZ /= len;
        }

        double step = speed * PhysicsConfig.FIXED_DT; // blocks per tick
        double vClamped = Math.max(-1.0, Math.min(1.0, vertical));
        Vec3d p = getPosition();
        getPosition().set(
                p.getX() + dirX * step,
                p.getY() + vClamped * step,
                p.getZ() + dirZ * step);
    }

    /**
     * Grounded movement: publishes the player's input "wish" velocity as
     * movement intent and requests a jump when the jump key is held. Vertical
     * motion, and all horizontal momentum integration, is left entirely to the
     * physics {@link CharacterSolver}.
     *
     * <p>This method deliberately does <em>not</em> set or decay the player's
     * actual velocity. The solver accelerates real momentum toward this wish
     * (bounded by {@link PhysicsConfig#PLAYER_GROUND_ACCEL})
     * and decays it with Coulomb friction and drag, so releasing every key
     * lets the player coast to a stop at a rate the ground material dictates —
     * quick on rough ground, a long slide on ice — instead of stopping dead.
     */
    private void handleWalkMovement(float forward, float strafe, float speed) {
        double yawRad = Math.toRadians(getHeadYaw());
        double forwardX = Math.sin(-yawRad);
        double forwardZ = Math.cos(-yawRad);
        double rightX = Math.cos(yawRad);
        double rightZ = Math.sin(yawRad);

        double targetX = forwardX * forward + rightX * strafe;
        double targetZ = forwardZ * forward + rightZ * strafe;
        double len = Math.sqrt(targetX * targetX + targetZ * targetZ);
        if (len > 0.01) {
            targetX = (targetX / len) * speed;
            targetZ = (targetZ / len) * speed;
        } else {
            targetX = 0;
            targetZ = 0;
        }

        // Express the desired (wish) velocity as movement intent only. The
        // CharacterSolver integrates the real horizontal momentum from this
        // wish each tick — acceleration toward it, then friction/drag away
        // from it — so this method must NOT assign or decay actual velocity
        // itself. Y is preserved for the solver's gravity/jump handling.
        setVelocity(targetX, getVelocity().getY(), targetZ);

        if (Keybinds.JUMP.isPressedTick()) {
            jump(jumpStrength);
        }
    }

    // ── Block targeting ───────────────────────────────────────────────────────

    private void updateTargetedBlock() {
        targetedBlock = BlockRaycast.raycastFromEntity(world, this, REACH);
    }



    // ── Entity morphing ───────────────────────────────────────────────────────

    private void handleMorph() {
        // Add MORPH_NEXT / MORPH_PREV to your Keybinds class, e.g.:
        //   public static final Keybind MORPH_NEXT = new Keybind(GLFW.GLFW_KEY_N);
        //   public static final Keybind MORPH_PREV = new Keybind(GLFW.GLFW_KEY_B);

        if (Keybinds.MORPH_NEXT.isJustPressedTick()) {
            cycleMorph(+1);
        }
        if (Keybinds.MORPH_PREV.isJustPressedTick()) {
            cycleMorph(-1);
        }
    }

    private void cycleMorph(int direction) {
        // Build the morph list lazily from the registry
        if (morphList == null) {return;
//            morphList = new ArrayList<>(EntityRegistry.getAllEntityKeys());
        }

        if (morphList.isEmpty()) return;

        morphIndex = (morphIndex + direction + morphList.size()) % morphList.size();
        morphTarget = morphList.get(morphIndex);
    }

    /**
     * Resets the player back to their own appearance.
     */
    public void clearMorph() {
        morphTarget = null;
        morphIndex = -1;
    }

    // ── Accessors ─────────────────────────────────────────────────────────────

    /**
     * Returns the block the player is currently looking at, or a miss result
     * if nothing is in range.  Never null.
     */
    public BlockRaycast.RaycastResult getTargetedBlock() {
        BlockRaycast.RaycastResult r = targetedBlock;
        return r != null ? r : BlockRaycast.RaycastResult.miss();
    }

    /**
     * Returns the EntityKey the player is currently morphed into, or null if
     * the player is using their own renderer.
     */
    public EntityKey<?> getMorphTarget() {
        return morphTarget;
    }

    public boolean isMorphed() {
        return morphTarget != null;
    }
}