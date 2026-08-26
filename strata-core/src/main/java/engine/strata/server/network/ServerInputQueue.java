package engine.strata.server.network;

import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;

import java.util.TreeMap;

// ===============================================================
// ServerInputQueue
// ===============================================================

/**
 * One player's inputs, waiting to be applied, in the order the player sent them.
 *
 * <p>Two rules, and the rest is machinery for them:
 *
 * <ul>
 *   <li><b>One solver step per input consumed.</b> The client predicts one step per
 *       input and replays the same way, so the answers only agree if the server's step
 *       count follows the inputs rather than the clock.</li>
 *   <li><b>In sent order, each at most once.</b> Arrival order is not send order on a
 *       link with jitter, and a FIFO-on-arrival queue simulates a run of inputs the
 *       player never performed.</li>
 * </ul>
 *
 * <p>Not thread-safe, and does not need to be: both ends run on the server tick.
 */
final class ServerInputQueue {

    /** Half a second of inputs. Only a client producing faster than real time reaches it. */
    static final int DEFAULT_CAPACITY = 40;

    /**
     * Inputs kept in hand as slack. Not zero — a queue held empty stutters on the first
     * hiccup either side has — and not more, because depth is input lag the player feels.
     */
    static final int TARGET_DEPTH = 2;

    /** Extra inputs per tick while draining back to {@link #TARGET_DEPTH}. */
    static final int MAX_DRAIN_PER_TICK = 1;

    /**
     * Ticks a missing sequence is waited for before the gap is skipped: the reorder
     * window, and the one number here that is a measurement rather than a decision. Too
     * short treats reordering as loss; too long stalls the player on every lost input.
     */
    static final int MAX_GAP_WAIT_TICKS = 4;

    /** Keyed by sequence, so the head is the earliest sent rather than earliest arrived. */
    private final TreeMap<Integer, PlayerInputSBPacket> waiting = new TreeMap<>();

    private final int capacity;

    /** Highest sequence settled, whether applied, skipped or dropped. */
    private int lastApplied;

    private int allowanceThisTick;
    private int waitedTicks;

    private int dropped;
    private int stale;
    private int skipped;

    ServerInputQueue() {
        this(DEFAULT_CAPACITY);
    }

    ServerInputQueue(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException(
                    "capacity must be positive");
        }
        this.capacity = capacity;
    }

    // ===============================================================
    // Arriving
    // ===============================================================

    /**
     * Takes an input off the connection. One check refuses a duplicate, a straggler whose
     * turn has passed, and a resend alike: applying any of them would apply an input twice
     * or out of order.
     */
    void offer(PlayerInputSBPacket input) {
        if (input == null) {
            return;
        }
        if (input.sequence() <= lastApplied || waiting.containsKey(input.sequence())) {
            stale++;
            return;
        }
        /*
         * An overflow settles what it drops rather than leaving a hole, or the gap logic
         * would wait out the reorder window for an input already thrown away.
         */
        while (waiting.size() >= capacity) {
            int earliest = waiting.pollFirstEntry().getKey();
            lastApplied = Math.max(lastApplied, earliest);
            dropped++;
        }
        waiting.put(input.sequence(), input);
    }

    // ===============================================================
    // Consuming
    // ===============================================================

    /**
     * Opens a tick: sets what it may consume, and ages any gap it is waiting on.
     *
     * <p>A token bucket was the first shape of the allowance and could not drain a
     * backlog that had already formed — every client leaves one at boot, and a strict
     * one-per-tick server then holds that depth forever. Nothing desyncs, so nothing
     * corrects; it is a quarter second of input lag that never goes away.
     */
    void beginTick() {
        if (hasGap()) {
            waitedTicks++;
        } else {
            waitedTicks = 0;
        }

        allowanceThisTick = 1;
        if (contiguousDepth() > TARGET_DEPTH) {
            allowanceThisTick += MAX_DRAIN_PER_TICK;
        }
    }

    /**
     * @return the next input the player sent, or {@code null} if it has not arrived, the
     *         queue is empty, or this tick's allowance is spent. In all three the player
     *         is not stepped again: inventing a step advances them past a point the
     *         client predicted, and repeating one lets a client that stops sending keep
     *         moving.
     */
    PlayerInputSBPacket poll() {
        if (allowanceThisTick <= 0) {
            return null;
        }
        if (hasGap() && waitedTicks > MAX_GAP_WAIT_TICKS) {
            skipGap();
        }

        PlayerInputSBPacket next = waiting.remove(lastApplied + 1);
        if (next == null) {
            return null;
        }
        lastApplied++;
        allowanceThisTick--;
        return next;
    }

    /**
     * Gives up on a missing sequence. Costs the client one correction, which is the right
     * price and why the wait is short: holding out forever would stall the player for good
     * on a single lost input.
     */
    private void skipGap() {
        int earliest = waiting.firstKey();
        skipped += earliest - (lastApplied + 1);
        lastApplied = earliest - 1;
        waitedTicks = 0;
    }

    private boolean hasGap() {
        return !waiting.isEmpty() && !waiting.containsKey(lastApplied + 1);
    }

    /**
     * @return inputs in an unbroken run from the last applied. The drain allowance reads
     *         this rather than {@link #depth()}, so a queue deep because it is waiting on
     *         a gap is never drained past that gap.
     */
    private int contiguousDepth() {
        int run = 0;
        while (waiting.containsKey(lastApplied + 1 + run)) {
            run++;
        }
        return run;
    }

    // ===============================================================
    // Access
    // ===============================================================

    int depth() {
        return waiting.size();
    }

    int lastApplied() {
        return lastApplied;
    }

    int droppedCount() {
        return dropped;
    }

    /** @return arrivals refused as duplicate or too late to apply. */
    int staleCount() {
        return stale;
    }

    /** @return sequences given up on after waiting out the reorder window. */
    int skippedCount() {
        return skipped;
    }
}
