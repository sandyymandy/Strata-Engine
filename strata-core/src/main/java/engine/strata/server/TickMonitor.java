package engine.strata.server;

// ===============================================================
// TickMonitor
// ===============================================================

/**
 * What a tick costs, over a window rather than at an instant.
 *
 * <p>The warning this feeds used to fire on accumulated debt, which is the symptom after
 * the fact: it says a server fell behind, not what it costs, and cannot tell one sitting
 * comfortably at 90% of its budget from one at 30% with a single pathological tick a
 * minute. Those want opposite responses, so both numbers are kept &mdash; the mean for
 * whether it is sustainable, the worst for whether something occasional is going wrong.
 *
 * <p>Written on the tick thread and read from any, which is why the window is a plain
 * array of longs and the readers tolerate a torn view: a report that catches the ring
 * mid-write is off by one tick's cost, and nobody is making a decision on that.
 */
public final class TickMonitor {

    /** Ticks kept. Long enough that one slow tick does not dominate the mean. */
    private final int window;

    private final long budgetNanos;
    private final long[] durations;

    private int next;
    private int recorded;

    /**
     * @param budgetNanos what one tick has to fit in.
     * @param window      how many ticks the mean and the worst are taken over.
     */
    public TickMonitor(long budgetNanos, int window) {
        if (budgetNanos <= 0 || window <= 0) {
            throw new IllegalArgumentException(
                    "A budget and a window are both required");
        }
        this.budgetNanos = budgetNanos;
        this.window = window;
        this.durations = new long[window];
    }

    /** Called once per tick, on the tick thread, with what that tick took. */
    public void record(long nanos) {
        durations[next] = nanos;
        next = (next + 1) % window;
        if (recorded < window) {
            recorded++;
        }
    }

    // ===============================================================
    // Reading
    // ===============================================================

    public double meanMillis() {
        int held = recorded;
        if (held == 0) {
            return 0.0;
        }
        long total = 0;
        for (int i = 0; i < held; i++) {
            total += durations[i];
        }
        return total / (double) held / 1_000_000.0;
    }

    public double worstMillis() {
        long worst = 0;
        for (int i = 0; i < recorded; i++) {
            worst = Math.max(worst, durations[i]);
        }
        return worst / 1_000_000.0;
    }

    public double budgetMillis() {
        return budgetNanos / 1_000_000.0;
    }

    /**
     * @return ticks per second the server is actually managing.
     *
     *         <p>Capped at the target rather than computed from the mean alone: a server
     *         inside its budget sleeps out the remainder, so a tick that costs a tenth of
     *         the budget still runs at the configured rate rather than at ten times it.
     */
    public double ticksPerSecond() {
        double mean = meanMillis();
        double target = 1000.0 / budgetMillis();
        if (mean <= 0.0) {
            return target;
        }
        return Math.min(target, 1000.0 / mean);
    }

    /** @return whether the average tick no longer fits, which is the sustainable question. */
    public boolean isOverBudget() {
        return recorded > 0 && meanMillis() > budgetMillis();
    }

    /** @return how many ticks the window currently holds, which is zero on a fresh server. */
    public int sampled() {
        return recorded;
    }
}
