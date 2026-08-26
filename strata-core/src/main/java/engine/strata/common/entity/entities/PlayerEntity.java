package engine.strata.common.entity.entities;

import engine.helios.physics.core.PhysicsConfig;
import engine.helios.physics.entity.CharacterSolver;
import engine.strata.common.entity.Entity;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.interaction.InteractionInput;
import engine.strata.common.registries.Registries;
import engine.strata.common.util.Vec3d;
import engine.strata.common.util.math.BlockRaycast;
import engine.strata.common.world.World;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// PlayerEntity
// ===============================================================

/**
 * What every player is: an {@link Entity} moved by the intent it is given, never by a
 * keyboard it reads for itself.
 *
 * <p>That distinction is what makes a player possible on a server at all. What
 * arrives through {@link #applyInput} is what the player <em>asked</em> for &mdash;
 * axes, held modifiers, look angles &mdash; and whoever is authoritative decides what
 * that produces. Where those keys were pressed, or whether a keyboard was involved at
 * all, is not this class's business.
 *
 * <p>This class holds what both sides share and does neither side's job. It stores
 * intent, knows how to turn it into movement, and raycasts what the player is looking
 * at &mdash; a client needs that for the outline, a server to judge what an action
 * was aimed at. What it does <em>not</em> do is decide when to move: a
 * {@code ServerPlayer} moves because it is authoritative, and an
 * {@code AbstractClientPlayer} does not because the position it should hold is the
 * one the server sends.
 */
public class PlayerEntity extends Entity {


    private static final org.apache.logging.log4j.Logger LOG =
            engine.strata.common.util.CoreLogger.get(PlayerEntity.class);

    /** Max distance (in blocks) at which the player can interact with blocks. */
    private static final float REACH = 10;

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

    /** Free-fly (noclip) speed multiplier over the ground speed. */
    private static final double NOCLIP_SPEED_MULTIPLIER = 10.0;
    private float jumpStrength = 15.0f; // Upward velocity for jumping

    @Override
    public void tick() {
        super.tick();

        /*
         * What both sides do. Moving is not on the list: a subclass moves this player
         * only if it is entitled to decide where the player ends up.
         */
        updateTargetedBlock();
    }

    /**
     * Always true for a player. On the server the step count follows the inputs
     * consumed; on a client it follows the inputs predicted, or nothing at all for a
     * player this side is merely told about. In none of those cases may the world's
     * every-body step also move them.
     */
    @Override
    public boolean isSelfStepped() {
        return true;
    }

    /**
     * Turns this tick's intent into movement.
     *
     * <p>Called once per input by whoever owns this player's input stream, and the
     * caller steps the body afterwards. A side that called it without stepping would
     * only be setting a wish nothing integrates.
     */
    protected void applyMovement() {
        handleMovement();
    }

    /**
     * Applies the morph keys, which change what this player looks like.
     *
     * <p>Presentation, so a client may run it for itself: nothing about the world
     * depends on the answer.
     */
    protected void applyMorph() {
        handleMorph();
    }

    // ── Intent ────────────────────────────────────────────────────────────────

    /** Jump is held. */
    public static final int FLAG_JUMP = 1;

    /** Crouch is held. */
    public static final int FLAG_CROUCH = 1 << 1;

    /** Sprint is held. */
    public static final int FLAG_SPRINT = 1 << 2;

    /** Free-fly was toggled this tick. */
    public static final int FLAG_TOGGLE_FLY = 1 << 3;

    /** Cycle the morph forward. */
    public static final int FLAG_MORPH_NEXT = 1 << 4;

    /** Cycle the morph backward. */
    public static final int FLAG_MORPH_PREV = 1 << 5;

    private float inputForward;
    private float inputStrafe;
    private float inputVertical;
    private int inputFlags;
    private InteractionInput interactionInput = InteractionInput.NONE;

    /**
     * Applies one tick of intent.
     *
     * <p>Called on the server from an arriving input packet, and on the client with
     * the same values it sent, so what the player looks like keeps up with what they
     * pressed. Nothing here moves anything: the values are held and consumed by the
     * next {@link #tick()}, so a tick with no input applied is one where the player
     * asked for nothing rather than one where the player is undefined.
     *
     * @param forward     the forward axis, in {@code [-1, 1]}.
     * @param strafe      the strafe axis, in {@code [-1, 1]}.
     * @param vertical    the vertical axis, in {@code [-1, 1]}.
     * @param flags       held modifiers, as {@link #FLAG_JUMP} and friends.
     * @param interaction what was pressed, as far as interaction is concerned.
     */
    public void applyInput(float forward, float strafe, float vertical, int flags,
                           InteractionInput interaction) {
        this.inputForward = forward;
        this.inputStrafe = strafe;
        this.inputVertical = vertical;
        this.inputFlags = flags;
        this.interactionInput = interaction == null ? InteractionInput.NONE : interaction;

        if ((flags & FLAG_TOGGLE_FLY) != 0) {
            setNoClip(!isNoClip());
        }
    }

    private boolean held(int flag) {
        return (inputFlags & flag) != 0;
    }

    /** @return what was pressed this tick, as far as interaction is concerned. */
    protected InteractionInput interactionInput() {
        return interactionInput;
    }

    // ── Movement ──────────────────────────────────────────────────────────────

    private void handleMovement() {
        float vertical = inputVertical;
        /*
         * In fly mode, jump and crouch also ascend and descend, matching the usual
         * creative-fly scheme alongside the dedicated vertical axis.
         */
        if (noClip) {
            if (held(FLAG_JUMP)) vertical += 1;
            if (held(FLAG_CROUCH)) vertical -= 1;
        }

        float speed = groundSpeed;
        if (held(FLAG_SPRINT)) {
            speed = 12.0f;
        } else if (held(FLAG_CROUCH)) {
            speed = 4.0f;
        }

        if (noClip) {
            handleFlyMovement(inputForward, inputStrafe, vertical, speed);
        } else {
            handleWalkMovement(inputForward, inputStrafe, speed);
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

        // Free-fly moves at twice the ground speed so traversing the world for
        // inspection/debugging is quick.
        double step = speed * NOCLIP_SPEED_MULTIPLIER * PhysicsConfig.FIXED_DT; // blocks per tick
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

        if (held(FLAG_JUMP)) {
            jump(jumpStrength);
        }
    }

    // ── Block targeting ───────────────────────────────────────────────────────

    private void updateTargetedBlock() {
        targetedBlock = BlockRaycast.raycastFromEntity(world, this, REACH);
    }



    // ── Entity morphing ───────────────────────────────────────────────────────

    private void handleMorph() {
        if (held(FLAG_MORPH_NEXT)) {
            cycleMorph(+1);
        }
        if (held(FLAG_MORPH_PREV)) {
            cycleMorph(-1);
        }
    }

    private void cycleMorph(int direction) {
        // Built lazily so it reflects every entity type registered by the time
        // the player first morphs, rather than only what existed at construction.
        if (morphList == null) {
            morphList = new ArrayList<>(Registries.ENTITY_KEY.values());
        }
        if (morphList.isEmpty()) {
            return;
        }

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