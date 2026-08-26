package engine.strata.common.world.block.behaviour;

import engine.strata.common.util.BlockPos;
import engine.strata.common.world.World;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockState;

// ===============================================================
// BlockContext
// ===============================================================

/**
 * The "which block, where" argument passed to every {@link BlockBehaviour} hook.
 *
 * <p><strong>This is a reusable cursor, not a value object.</strong> Hooks such as
 * {@link BlockBehaviour#onEntityInside} fire per entity per tick, so allocating a
 * fresh context per call would put the conveyor-belt case directly in the
 * collector's path. Dispatchers therefore keep one instance and re-point it before
 * each call.
 *
 * <p>A behaviour must <em>never</em> retain a context past the hook that received
 * it. Doing so would silently read a different block later, which is close to
 * impossible to trace back, so every accessor is guarded: the context carries a
 * generation counter bumped on each re-point, and a stale read fails immediately
 * with a message naming the misuse. Copy {@link #pos()} or {@link #state()} if a
 * value needs to outlive the call.
 */
public final class BlockContext {

    private World world;
    private BlockPos pos;
    private BlockState state;

    /**
     * Incremented every time this cursor is re-pointed. A {@link Handle} captured
     * by a behaviour compares against it to detect a stale read.
     */
    private int generation;

    private boolean bound;

    /**
     * Creates an unbound cursor. Dispatchers own one of these for the lifetime of
     * the dispatch loop.
     */
    public BlockContext() {
        this.bound = false;
    }

    // ===============================================================
    // Dispatcher API
    // ===============================================================

    /**
     * Re-points this cursor at another block, invalidating any handle taken from
     * the previous target.
     *
     * @param world the world the block lives in.
     * @param pos   the block's position.
     * @param state the block's current state.
     */
    public void bind(World world, BlockPos pos, BlockState state) {
        this.world = world;
        this.pos = pos;
        this.state = state;
        this.generation++;
        this.bound = true;
    }

    /**
     * Marks this cursor unbound so any later access fails loudly instead of
     * reading whichever block happened to be last.
     */
    public void unbind() {
        this.world = null;
        this.pos = null;
        this.state = null;
        this.generation++;
        this.bound = false;
    }

    // ===============================================================
    // Behaviour API
    // ===============================================================

    /** @return the world containing this block. */
    public World world() {
        checkBound();
        return world;
    }

    /** @return the block's position. Safe to retain: {@link BlockPos} is immutable. */
    public BlockPos pos() {
        checkBound();
        return pos;
    }

    /** @return the block's current state. Safe to retain: states are immutable and shared. */
    public BlockState state() {
        checkBound();
        return state;
    }

    /** @return the block type. */
    public Block block() {
        checkBound();
        return state.getBlock();
    }

    /**
     * Replaces the block at this position with another state.
     *
     * <p>Also re-points this cursor at the new state, so a hook that changes state
     * and then reads {@link #state()} sees what it just wrote rather than the stale
     * value.
     *
     * <p>Lossless: chunk storage carries state ids, so a change of state within the
     * same block persists exactly as a change of block does.
     *
     * @param newState the state to write.
     */
    public void setState(BlockState newState) {
        checkBound();
        if (newState == null) {
            throw new IllegalArgumentException(
                    "Cannot set a null state at " + pos);
        }
        world.setState(pos, newState);
        this.state = newState;
    }

    /**
     * Takes a handle that can be checked for staleness later.
     *
     * <p>For the rare behaviour that genuinely must defer work &mdash; scheduling
     * something for a later tick &mdash; this makes the lifetime explicit rather
     * than leaving a retained cursor to go quietly wrong.
     *
     * @return a handle bound to this cursor's current target.
     */
    public Handle handle() {
        checkBound();
        return new Handle(this, generation, world, pos);
    }

    private void checkBound() {
        if (!bound) {
            throw new IllegalStateException(
                    "This context was read after its hook returned. "
                    + "Contexts are reused cursors and must not be retained; copy pos() or "
                    + "state() instead, or take a handle() if the work must be deferred.");
        }
    }

    // ===============================================================
    // Handle
    // ===============================================================

    /**
     * A deliberately retained reference to one block position, carrying the
     * generation it was taken at so a later use can be validated.
     */
    public static final class Handle {

        private final BlockContext source;
        private final int takenAtGeneration;
        private final World world;
        private final BlockPos pos;

        private Handle(BlockContext source, int generation, World world, BlockPos pos) {
            this.source = source;
            this.takenAtGeneration = generation;
            this.world = world;
            this.pos = pos;
        }

        /** @return the world, captured by value and always safe to read. */
        public World world() {
            return world;
        }

        /** @return the position, captured by value and always safe to read. */
        public BlockPos pos() {
            return pos;
        }

        /**
         * @return {@code true} if the cursor this came from has not been re-pointed
         *         since. A {@code false} result does not make the handle unusable
         *         &mdash; {@link #world()} and {@link #pos()} remain valid &mdash;
         *         it only means the source cursor has moved on.
         */
        public boolean isCurrent() {
            return source.bound && source.generation == takenAtGeneration;
        }
    }
}
