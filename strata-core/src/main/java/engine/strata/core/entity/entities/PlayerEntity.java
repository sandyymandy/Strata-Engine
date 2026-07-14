package engine.strata.core.entity.entities;

import engine.strata.core.entity.Entity;
import engine.strata.core.entity.util.EntityKey;
import engine.strata.core.input.InputSystem;
import engine.strata.core.input.Keybinds;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.world.block.Block;
import engine.strata.core.util.BlockPos;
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

    // ── Block picker ──────────────────────────────────────────────────────────

    /**
     * The non-air blocks available in the picker, populated lazily on first use
     * so all blocks registered after this class is loaded are included.
     */
    private List<Block> pickerBlocks = null;

    /**
     * Index into {@link #pickerBlocks} for the block that will be placed on the
     * next right-click. Scrolling the mouse wheel advances or retreats this
     * index, wrapping around at both ends.
     */
    private int pickerIndex = 0;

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

        handleBlockInteraction();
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

        double step = speed * (1.0 / 40.0); // blocks per tick at 40 TPS
        double vClamped = Math.max(-1.0, Math.min(1.0, vertical));
        Vec3d p = getPosition();
        getPosition().set(
                p.getX() + dirX * step,
                p.getY() + vClamped * step,
                p.getZ() + dirZ * step);
    }

    /**
     * Grounded movement: set the horizontal velocity intent the physics
     * character will resolve against terrain this tick, and request a jump when
     * the jump key is held. Vertical motion is left entirely to physics
     * (gravity, jumps, and per-block materials such as ice and honey).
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

        // Horizontal velocity intent; Y is preserved for gravity/jump handling.
        setVelocity(targetX, getVelocity().getY(), targetZ);

        if (Keybinds.JUMP.isPressedTick()) {
            jump(jumpStrength);
        }
    }

    // ── Block targeting ───────────────────────────────────────────────────────

    private void updateTargetedBlock() {
        targetedBlock = BlockRaycast.raycastFromEntity(world, this, REACH);
    }

    // ── Block interaction ─────────────────────────────────────────────────────

    private void handleBlockInteraction() {
        ensurePickerBlocks();

        // Scroll wheel cycles the selected block.
        int scrollDelta = InputSystem.consumeScrollDelta();
        if (scrollDelta != 0 && !pickerBlocks.isEmpty()) {
            pickerIndex = Math.floorMod(pickerIndex - scrollDelta, pickerBlocks.size());
            Block selected = pickerBlocks.get(pickerIndex);
            LOG.info("[Player] - BlockPicker - [{}/{}] {}",
                    pickerIndex + 1, pickerBlocks.size(),
                    selected.getId().getPath());
        }

        short blockId = pickerBlocks.isEmpty() ? 1 : pickerBlocks.get(pickerIndex).getNumericId();

        if (Keybinds.PLACE.isJustPressedTick()) {
            if (targetedBlock != null && targetedBlock.isHit()) {
                BlockPos placePos = targetedBlock.getAdjacentPos();
                if (placePos != null) {
                    this.world.setBlock(placePos, blockId);
                }
            }
        }

        if (Keybinds.DEBUG_PLACE.isPressedTick()) {
            this.world.setBlock(new BlockPos(this.getPosition()), blockId);
        }

        if (Keybinds.REMOVE.isJustPressedTick()) {
            if (targetedBlock != null && targetedBlock.isHit()) {
                this.world.setBlock(targetedBlock.getBlockPos(), (short) 0);
            }
        }
    }

    /**
     * Populates {@link #pickerBlocks} on the first call by collecting every
     * registered block except air (numeric id 0). Done lazily so blocks
     * registered after class-load (e.g. from plugins) are included.
     */
    private void ensurePickerBlocks() {
        if (pickerBlocks != null) {
            return;
        }
        pickerBlocks = new java.util.ArrayList<>();
        for (Block block : BlockRegistry.getAll()) {
            if (block.getNumericId() == 0) {
                continue; // skip air
            }
            pickerBlocks.add(block);
        }
        if (!pickerBlocks.isEmpty()) {
            LOG.info("[Player] - BlockPicker - Loaded {} blocks. Scroll wheel to cycle, right-click to place. Starting with: {}",
                    pickerBlocks.size(),
                    pickerBlocks.get(0).getId().getPath());
        }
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
     * @return the block currently selected in the picker (the one that will be
     *         placed on the next right-click), or {@code null} if the picker
     *         has not been initialised yet.
     */
    public Block getSelectedBlock() {
        if (pickerBlocks == null || pickerBlocks.isEmpty()) return null;
        return pickerBlocks.get(pickerIndex);
    }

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