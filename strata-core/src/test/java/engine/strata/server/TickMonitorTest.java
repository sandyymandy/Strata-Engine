package engine.strata.server;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// TickMonitorTest
// ===============================================================

/**
 * What the tick cost window reports, and the case it exists to tell apart: a server that
 * cannot keep up from one that stalls occasionally. The old warning could not distinguish
 * them because it watched accumulated debt rather than what a tick costs.
 */
final class TickMonitorTest {

    private static final long BUDGET_NANOS = 10_000_000L;
    private static final int WINDOW = 100;

    private static final double TOLERANCE = 1.0e-6;

    @Test
    void aFreshMonitorHasMeasuredNothing() {
        TickMonitor monitor = monitor();

        assertEquals(0, monitor.sampled());
        assertFalse(monitor.isOverBudget(), "nothing measured is not over budget");
        assertEquals(100.0, monitor.ticksPerSecond(), TOLERANCE,
                "with nothing measured the honest answer is the target rate");
    }

    @Test
    void theMeanIsOverWhatWasRecorded() {
        TickMonitor monitor = monitor();
        monitor.record(millis(2));
        monitor.record(millis(4));

        assertEquals(3.0, monitor.meanMillis(), TOLERANCE);
        assertEquals(4.0, monitor.worstMillis(), TOLERANCE);
        assertEquals(2, monitor.sampled());
    }

    /**
     * A server inside its budget sleeps out the remainder, so cheap ticks do not mean a
     * high rate. Reporting 500 TPS for a 2 ms tick against a 10 ms budget would be a
     * number nobody could act on.
     */
    @Test
    void beingFasterThanTheBudgetDoesNotRaiseTheRate() {
        TickMonitor monitor = monitor();
        for (int i = 0; i < 10; i++) {
            monitor.record(millis(2));
        }

        assertEquals(100.0, monitor.ticksPerSecond(), TOLERANCE);
        assertFalse(monitor.isOverBudget());
    }

    @Test
    void beingSlowerThanTheBudgetLowersTheRate() {
        TickMonitor monitor = monitor();
        for (int i = 0; i < 10; i++) {
            monitor.record(millis(20));
        }

        assertEquals(50.0, monitor.ticksPerSecond(), TOLERANCE);
        assertTrue(monitor.isOverBudget());
    }

    /**
     * The distinction the whole class is for. One bad tick in a hundred is a spike worth
     * seeing in the worst figure and worth <em>not</em> warning about, because the server
     * is keeping up comfortably.
     */
    @Test
    void oneSlowTickShowsInTheWorstWithoutClaimingTheServerCannotKeepUp() {
        TickMonitor monitor = monitor();
        for (int i = 0; i < 99; i++) {
            monitor.record(millis(1));
        }
        monitor.record(millis(80));

        assertEquals(80.0, monitor.worstMillis(), TOLERANCE);
        assertFalse(monitor.isOverBudget(),
                "a single spike must not read as a server that cannot keep up");
        assertTrue(monitor.meanMillis() < monitor.budgetMillis());
    }

    /** The window is what makes the mean recent: what fell out of it stops counting. */
    @Test
    void whatLeavesTheWindowStopsCounting() {
        TickMonitor monitor = monitor();
        monitor.record(millis(500));
        for (int i = 0; i < WINDOW; i++) {
            monitor.record(millis(1));
        }

        assertEquals(1.0, monitor.meanMillis(), TOLERANCE);
        assertEquals(1.0, monitor.worstMillis(), TOLERANCE,
                "the spike should have been overwritten rather than remembered forever");
    }

    private static TickMonitor monitor() {
        return new TickMonitor(BUDGET_NANOS, WINDOW);
    }

    private static long millis(long value) {
        return value * 1_000_000L;
    }
}
