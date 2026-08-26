package engine.strata.common.interaction;

import engine.helios.physics.dynamic.DynamicBody;
import engine.helios.physics.dynamic.PlayerManipulator;
import engine.strata.common.item.ItemStack;
import engine.strata.common.item.items.BlockItem;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.registries.ItemRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.math.AABB;
import engine.strata.common.util.math.BlockRaycast;
import engine.strata.common.world.block.Block;
import org.apache.logging.log4j.Logger;

import java.util.List;

// ===============================================================
// InteractionManager
// ===============================================================

/**
 * The single source of truth for all player interaction with the world.
 *
 * <p>Previously block breaking, item pickup, and object grabbing were
 * scattered across three separate private methods in {@link
 * engine.strata.common.entity.entities.PlayerEntity}, with no clear priority
 * ordering. This class consolidates them into one explicit state machine with
 * two mutually exclusive modes:
 *
 * <p><b>IDLE mode</b> (nothing held):
 * <ul>
 *   <li>Grab key — crosshair-raycast for dynamic bodies within reach and
 *       physically picks one up. Purely physical manipulation; never invokes
 *       {@link engine.helios.physics.dynamic.Interactable}.</li>
 *   <li>Interact key — crosshair-raycast for dynamic bodies within reach;
 *       if the target has a registered {@link engine.helios.physics.dynamic.Interactable},
 *       calls {@link engine.helios.physics.dynamic.Interactable#onInteract}.
 *       Never picks the body up — that is strictly the grab key's job.</li>
 *   <li>Place button — places the selected block.</li>
 *   <li>Break button — breaks the targeted block and drops its item.</li>
 * </ul>
 *
 * <p><b>HOLDING mode</b> (body grabbed):
 * <ul>
 *   <li>Grab key OR Place button — drops the held object.</li>
 *   <li>Break button — throws the held object.</li>
 *   <li>Block interactions — <strong>disabled</strong>.</li>
 * </ul>
 *
 * <p>The hold constraint is driven by {@link PlayerManipulator#tick} which
 * correctly uses the camera's full 3-D look direction (pitch + yaw).
 */
public final class InteractionManager {

    private static final Logger LOG = CoreLogger.get(InteractionManager.class);

    // ═══════════════════════════════════════════════════════════════════════
    // Constants
    // ═══════════════════════════════════════════════════════════════════════

    /** Maximum reach for crosshair-based dynamic body interaction. */
    private static final double INTERACT_REACH   = 5.0;

    /** Maximum block break/place reach. */
    private static final double BLOCK_REACH      = 10.0;

    /** Default throw speed in blocks/s. */
    private static final double THROW_SPEED      = 20.0;

    /** Sphere radius used to widen the dynamic-body raycast for ease of use. */
    private static final double BODY_HIT_RADIUS  = 0.4;

    // ═══════════════════════════════════════════════════════════════════════
    // Owner
    // ═══════════════════════════════════════════════════════════════════════

    private final engine.strata.common.entity.entities.PlayerEntity player;

    // ═══════════════════════════════════════════════════════════════════════
    // Block picker state
    // ═══════════════════════════════════════════════════════════════════════

    private List<Block> pickerBlocks = null;

    /** Reused cursor for the block interact hook; see {@code BlockContext}. */
    private final engine.strata.common.world.block.behaviour.BlockContext blockInteractContext =
            new engine.strata.common.world.block.behaviour.BlockContext();
    private int pickerIndex = 0;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public InteractionManager(engine.strata.common.entity.entities.PlayerEntity player) {
        this.player = player;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Tick entry point
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Called once per game tick from {@link
     * engine.strata.common.entity.entities.PlayerEntity#tick()}.
     * Routes all interaction inputs based on the current holding state.
     */
    public void tick(InteractionInput input) {
        ensurePickerBlocks();
        handleScrollPicker(input.scroll());

        PlayerManipulator manip = player.getWorld().getPhysicsManager().getManipulator();

        if (manip.isHolding()) {
            tickHolding(manip, input);
        } else {
            tickIdle(manip, input);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // HOLDING mode
    // ═══════════════════════════════════════════════════════════════════════

    private void tickHolding(PlayerManipulator manip, InteractionInput input) {
        // Drive the spring toward the camera hold point every tick
        double[] eye  = getEye();
        double[] look = player.getLookDirection3D();
        boolean stillHeld = manip.tick(eye[0], eye[1], eye[2], look[0], look[1], look[2]);

        if (!stillHeld) {
            // Distance-disconnect already called release() internally
            return;
        }

        // ── Grab key OR Place button → drop ────────────────────────────────
        if (input.grab() || input.place()) {
            manip.release();
            LOG.debug("Drop via grab/place key");
            return;
        }

        // ── Break button → throw ────────────────────────────────────────────
        if (input.remove()) {
            manip.throwHeld(look[0], look[1], look[2], THROW_SPEED);
            LOG.debug("via break key");
        }

        // Block interactions are strictly disabled while holding — do nothing else.
    }

    // ═══════════════════════════════════════════════════════════════════════
    // IDLE mode
    // ═══════════════════════════════════════════════════════════════════════

    private void tickIdle(PlayerManipulator manip, InteractionInput input) {
        // ── Grab key → pure physical manipulation, crosshair raycast ────────
        if (input.grab()) {
            DynamicBody target = raycastDynamicBody();
            if (target != null && manip.grab(target)) {
                LOG.info("Grab {}", target.getId());
            }
            return;
        }

        // ── Interact key → crosshair raycast, custom logic ONLY ─────────────
        if (input.interact()) {
            DynamicBody target = raycastDynamicBody();
            if (target != null) {
                engine.helios.physics.dynamic.Interactable interactable = target.getInteractable();
                if (interactable != null) {
                    interactable.onInteract(target);
                }
                // No custom Interactable registered → no default pickup here.
                // Physical pickup is strictly the grab key's responsibility.
                return;
            }

            /*
             * Nothing physical under the crosshair, so try the block instead. Dynamic
             * bodies win when both are present: a prop resting against a chest is
             * nearer and the more specific target.
             */
            if (tryInteractWithBlock()) {
                return;
            }
        }

        // ── Place button → place block ───────────────────────────────────────
        if (input.place()) {
            BlockRaycast.RaycastResult hit = player.getTargetedBlock();
            if (hit.isHit() && hit.getAdjacentPos() != null) {
                tryPlaceBlock(hit.getAdjacentPos(), selectedBlockId());
            }
        }

        // ── Debug place key ──────────────────────────────────────────────────
        if (input.holdPlace()) {
            tryPlaceBlock(new BlockPos(player.getPosition()), selectedBlockId());
        }

        // ── Break button → break block and drop item ─────────────────────────
        if (input.remove()) {
            BlockRaycast.RaycastResult hit = player.getTargetedBlock();
            if (hit.isHit()) {
                tryBreakBlock(hit.getBlockPos());
            }
        }
    }

    /**
     * Places a block, first asking its behaviour whether the position is legal.
     *
     * <p>Routing both placement sites through here means a block that demands
     * support &mdash; a torch on a wall, a flower on soil &mdash; enforces that
     * itself rather than every call site growing a special case.
     *
     * @param pos     the position to place into.
     * @param blockId the block to place.
     * @return {@code true} if the block was placed.
     */
    private boolean tryPlaceBlock(BlockPos pos, short blockId) {
        Block block = BlockRegistry.getByNumericId(blockId);
        if (block == null) {
            return false;
        }

        if (block.hasBehaviour()) {
            blockInteractContext.bind(player.getWorld(), pos, player.getWorld().getState(pos));
            try {
                if (!block.getBehaviour().canPlaceAt(blockInteractContext)) {
                    return false;
                }
            } finally {
                blockInteractContext.unbind();
            }
        }

        player.getWorld().setBlock(pos, blockId);
        return true;
    }

    /**
     * Breaks a block, first asking its behaviour whether the break is allowed.
     *
     * <p>A refused break leaves the block in place and drops nothing, which is what
     * an unbreakable block or a protected region needs.
     *
     * @param pos the position to break.
     * @return {@code true} if the block was broken.
     */
    private boolean tryBreakBlock(BlockPos pos) {
        Block block = player.getWorld().getBlock(pos);

        if (block != null && block.hasBehaviour()) {
            blockInteractContext.bind(player.getWorld(), pos, player.getWorld().getState(pos));
            try {
                if (block.getBehaviour().onBreak(blockInteractContext, player).isDenied()) {
                    return false;
                }
            } finally {
                blockInteractContext.unbind();
            }
        }

        dropBlockItem(pos);
        player.getWorld().setBlock(pos, BlockRegistry.AIR.getNumericId());
        return true;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block interaction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Runs the targeted block's {@link engine.strata.common.world.block.behaviour.BlockBehaviour}
     * interact hook, if it has one.
     *
     * <p>Until now the interact key only ever considered dynamic bodies, so a chest
     * or workbench had no way to respond at all. This routes the same block raycast
     * that already drives break and place into the behaviour attached to the block
     * type &mdash; no per-placement object is consulted, because behaviour lives on
     * the type.
     *
     * @return {@code true} if a behaviour consumed the interaction.
     */
    private boolean tryInteractWithBlock() {
        BlockRaycast.RaycastResult hit = player.getTargetedBlock();
        if (!hit.isHit()) {
            return false;
        }

        BlockPos pos = hit.getBlockPos();
        Block block = player.getWorld().getBlock(pos);
        if (block == null || !block.hasBehaviour()) {
            return false;
        }

        blockInteractContext.bind(player.getWorld(), pos, player.getWorld().getState(pos));
        try {
            engine.strata.api.event.EventResult result =
                    block.getBehaviour().onInteract(blockInteractContext, player);
            return result.isDecisive();
        } finally {
            blockInteractContext.unbind();
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Dynamic body crosshair raycast
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Casts a ray from the player's eye along the full 3-D look direction.
     * Returns the first {@link DynamicBody} whose AABB (expanded by
     * {@link #BODY_HIT_RADIUS}) the ray enters within {@link #INTERACT_REACH},
     * or {@code null} if nothing is hit.
     */
    private DynamicBody raycastDynamicBody() {
        double[] eye  = getEye();
        double[] look = player.getLookDirection3D();

        double eyeX = eye[0], eyeY = eye[1], eyeZ = eye[2];
        double lx = look[0], ly = look[1], lz = look[2];

        DynamicBody closest = null;
        double bestT = INTERACT_REACH;

        List<DynamicBody> candidates = player.getWorld().getPhysicsManager()
                .getDynamicBodies()
                .getInRegion(eyeX - INTERACT_REACH, eyeY - INTERACT_REACH, eyeZ - INTERACT_REACH,
                             eyeX + INTERACT_REACH, eyeY + INTERACT_REACH, eyeZ + INTERACT_REACH);

        for (DynamicBody body : candidates) {
            AABB worldAABB = body.getWorldAABB();
            double r = BODY_HIT_RADIUS;
            double t = rayAABB(eyeX, eyeY, eyeZ, lx, ly, lz,
                    worldAABB.getMin().getX() - r, worldAABB.getMin().getY() - r, worldAABB.getMin().getZ() - r,
                    worldAABB.getMax().getX() + r, worldAABB.getMax().getY() + r, worldAABB.getMax().getZ() + r);
            if (t >= 0 && t < bestT) {
                bestT   = t;
                closest = body;
            }
        }
        return closest;
    }

    /**
     * Slab AABB ray intersection. Returns the entry time {@code t ≥ 0} along
     * the ray, or {@code -1} if the ray misses.
     */
    private static double rayAABB(double ox, double oy, double oz,
                                   double dx, double dy, double dz,
                                   double minX, double minY, double minZ,
                                   double maxX, double maxY, double maxZ) {
        double tMinX = (dx != 0) ? ((dx > 0 ? minX : maxX) - ox) / dx : Double.NEGATIVE_INFINITY;
        double tMaxX = (dx != 0) ? ((dx > 0 ? maxX : minX) - ox) / dx : Double.POSITIVE_INFINITY;
        double tMinY = (dy != 0) ? ((dy > 0 ? minY : maxY) - oy) / dy : Double.NEGATIVE_INFINITY;
        double tMaxY = (dy != 0) ? ((dy > 0 ? maxY : minY) - oy) / dy : Double.POSITIVE_INFINITY;
        double tMinZ = (dz != 0) ? ((dz > 0 ? minZ : maxZ) - oz) / dz : Double.NEGATIVE_INFINITY;
        double tMaxZ = (dz != 0) ? ((dz > 0 ? maxZ : minZ) - oz) / dz : Double.POSITIVE_INFINITY;

        double tEntry = Math.max(Math.max(tMinX, tMinY), tMinZ);
        double tExit  = Math.min(Math.min(tMaxX, tMaxY), tMaxZ);

        return (tExit >= 0 && tEntry <= tExit) ? Math.max(0, tEntry) : -1;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block picker
    // ═══════════════════════════════════════════════════════════════════════

    private void ensurePickerBlocks() {
        if (pickerBlocks != null) return;
        pickerBlocks = new java.util.ArrayList<>();
        for (Block block : BlockRegistry.getAll()) {
            if (block.getNumericId() == 0) continue;
            pickerBlocks.add(block);
        }
        if (!pickerBlocks.isEmpty()) {
            LOG.info("BlockPicker {} blocks loaded. Scroll to cycle.",
                    pickerBlocks.size());
        }
    }

    private void handleScrollPicker(int delta) {
        if (delta != 0 && pickerBlocks != null && !pickerBlocks.isEmpty()) {
            pickerIndex = Math.floorMod(pickerIndex - delta, pickerBlocks.size());
            LOG.info("BlockPicker [{}/{}] {}",
                    pickerIndex + 1, pickerBlocks.size(),
                    pickerBlocks.get(pickerIndex).getId().getPath());
        }
    }

    private short selectedBlockId() {
        if (pickerBlocks == null || pickerBlocks.isEmpty()) return 1;
        return pickerBlocks.get(pickerIndex).getNumericId();
    }

    /** @return the block currently selected in the picker. */
    public Block getSelectedBlock() {
        if (pickerBlocks == null || pickerBlocks.isEmpty()) return null;
        return pickerBlocks.get(pickerIndex);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block dropping
    // ═══════════════════════════════════════════════════════════════════════

    private void dropBlockItem(BlockPos pos) {
        short id = player.getWorld().getBlockId(pos);
        if (id == 0) return;
        Block block = BlockRegistry.getByNumericId(id);
        if (block == null) return;
        BlockItem item = ItemRegistry.getForBlock(block);
        if (item == null) return;
        player.getWorld().getPhysicsManager().dropItem(
                new ItemStack(item, 1),
                pos.getX() + 0.5, pos.getY() + 0.8, pos.getZ() + 0.5);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════════════

    private double[] getEye() {
        return new double[]{
                player.getPosition().getX(),
                player.getPosition().getY() + player.eyeHeight,
                player.getPosition().getZ()
        };
    }
}
