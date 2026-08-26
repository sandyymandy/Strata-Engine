package engine.strata.common.world.block.behaviour;

import engine.strata.api.event.EventResult;
import engine.strata.common.entity.Entity;
import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.util.BlockPos;

// ===============================================================
// BlockBehaviour
// ===============================================================

/**
 * What a block <em>does</em>, attached to the block <strong>type</strong>.
 *
 * <p>This is the deliberate departure from a block-entity design. A block entity
 * bundles behaviour, per-placement data, and tick registration into one heap
 * object per placed block; behaviour is the part that has no business being
 * per-instance, because a million chests share one implementation. Attaching it to
 * the type instead means a conveyor belt or a workbench costs nothing per
 * placement &mdash; no object, no map entry, no allocation.
 *
 * <p>The other two concerns are handled separately: enumerable state (facing,
 * open, powered) lives in the block's {@code BlockState} and is already carried by
 * chunk storage, and genuinely unbounded per-placement data (inventory contents,
 * sign text) belongs in a block data channel. Many blocks that look like they need
 * a block entity turn out to need neither &mdash; a conveyor is one property plus
 * this interface.
 *
 * <p><strong>Implementations must be stateless and thread-safe.</strong> One
 * instance serves every placement of the block, so a field here is shared by every
 * conveyor in the world. Everything mutable belongs in state or a data channel.
 *
 * <h2>Hook lifecycle</h2>
 * <table>
 *   <caption>When each hook fires</caption>
 *   <tr><th>Hook</th><th>Fired from</th><th>Cancellable</th></tr>
 *   <tr><td>{@link #canPlaceAt}</td><td>placement, before the write</td><td>returns false to refuse</td></tr>
 *   <tr><td>{@link #onPlaced}</td><td>after any block write</td><td>no</td></tr>
 *   <tr><td>{@link #onInteract}</td><td>interact key on the targeted block</td><td>yes</td></tr>
 *   <tr><td>{@link #onBreak}</td><td>player break attempt, before the write</td><td>yes</td></tr>
 *   <tr><td>{@link #onBroken}</td><td>before any removal, from any cause</td><td>no</td></tr>
 *   <tr><td>{@link #onEntityInside}</td><td>per tick, entity in this block's cell</td><td>no</td></tr>
 *   <tr><td>{@link #onEntityStandingOn}</td><td>per tick, entity supported by this block</td><td>no</td></tr>
 *   <tr><td>{@link #onNeighbourChanged}</td><td>an adjacent block changed</td><td>no</td></tr>
 * </table>
 *
 * <p>Hooks receive a {@link BlockContext} that is a reused cursor &mdash; see that
 * class for the retention rules.
 *
 * <p>Every hook runs <strong>server-side</strong>. A client may run them for
 * prediction, but a rule enforced only on the client is not enforced at all, so
 * anything authoritative belongs here and nowhere else.
 */
public interface BlockBehaviour {

    /**
     * A behaviour that does nothing.
     *
     * <p>Every block has a behaviour so no dispatch site needs a null check;
     * blocks that declare none get this. Dispatchers still test
     * {@code block.hasBehaviour()} first to skip the call entirely on hot paths.
     */
    BlockBehaviour NONE = new BlockBehaviour() {
        @Override
        public String toString() {
            return "BlockBehaviour.NONE";
        }
    };

    // ===============================================================
    // Placement
    // ===============================================================

    /**
     * Decides whether this block may occupy the given position.
     *
     * <p>Checked before the write, so the position does <em>not</em> yet contain
     * this block &mdash; {@code ctx.state()} is the state that <em>would</em> be
     * placed, and reading the world through {@code ctx.world()} sees whatever is
     * still there. This is how a torch demands a solid neighbour or a flower demands
     * soil beneath, without every placement site growing a special case.
     *
     * @param ctx the prospective position and state.
     * @return {@code false} to refuse the placement.
     */
    default boolean canPlaceAt(BlockContext ctx) {
        return true;
    }

    /**
     * Called after this block has been written into the world, whatever wrote it
     * &mdash; a player, another behaviour, or engine code.
     *
     * @param ctx the newly placed block.
     */
    default void onPlaced(BlockContext ctx) {
    }

    // ===============================================================
    // Interaction
    // ===============================================================

    /**
     * Called when a player presses interact while targeting this block.
     *
     * <p>The canonical case for a chest or workbench. Returning
     * {@link EventResult#DENY} or {@link EventResult#ALLOW} consumes the
     * interaction; {@link EventResult#PASS} lets the engine's default handling
     * continue, so a behaviour can react without taking over.
     *
     * @param ctx    the block being interacted with.
     * @param player the interacting player.
     * @return whether the interaction was consumed.
     */
    default EventResult onInteract(BlockContext ctx, PlayerEntity player) {
        return EventResult.PASS;
    }

    /**
     * Called when a player attempts to break this block, before anything is removed.
     *
     * <p>Distinct from {@link #onBroken}: this is a <em>player intent</em> that can
     * be refused, which is what an unbreakable block or a protected region needs.
     * {@link EventResult#DENY} cancels the break entirely &mdash; the block stays and
     * nothing drops.
     *
     * @param ctx    the block being broken.
     * @param player the breaking player.
     * @return {@link EventResult#DENY} to cancel.
     */
    default EventResult onBreak(BlockContext ctx, PlayerEntity player) {
        return EventResult.PASS;
    }

    /**
     * Called immediately before this block is removed, while its state and any
     * channel data are still readable &mdash; the point at which a container drops
     * its contents.
     *
     * <p>Unlike {@link #onBreak} this is not cancellable and fires for every cause
     * of removal, so it is the right place for cleanup that must not be skipped.
     *
     * @param ctx the block about to be removed.
     */
    default void onBroken(BlockContext ctx) {
    }

    // ===============================================================
    // Entity contact
    // ===============================================================

    /**
     * Called once per tick for each entity inside this block's own cell.
     *
     * <p>For blocks an entity moves <em>through</em>: a fluid, a cobweb, a damage
     * field. Fires before the physics step, so a velocity change made here is
     * picked up by the same tick's simulation.
     *
     * @param ctx    this block.
     * @param entity the entity inside it.
     */
    default void onEntityInside(BlockContext ctx, Entity entity) {
    }

    /**
     * Called once per tick for each entity this block supports from below.
     *
     * <p>The conveyor-belt hook, and the reason {@link BlockContext} is a reused
     * cursor: this is one of the two hooks whose call rate scales with entity count.
     * Separate from {@link #onEntityInside} because standing on a belt and standing
     * inside one are different situations, and a block that only cares about being
     * walked on should not have to work out which case it is in.
     *
     * @param ctx    this block.
     * @param entity the entity standing on it.
     */
    default void onEntityStandingOn(BlockContext ctx, Entity entity) {
    }

    // ===============================================================
    // World updates
    // ===============================================================

    /**
     * Called when a block adjacent to this one changes.
     *
     * <p>What a fence uses to reshape against a new neighbour, a redstone component
     * to re-evaluate, or unsupported sand to start falling. Only fires for blocks
     * that declare behaviour, so a plain stone neighbour costs nothing.
     *
     * @param ctx  this block.
     * @param from the direction the change came from, as seen from this block.
     */
    default void onNeighbourChanged(BlockContext ctx, BlockPos.Direction from) {
    }
}
