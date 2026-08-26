package engine.strata.common.util;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ServerTickTest
// ===============================================================

/**
 * The shared clock, which is arithmetic and a correction rule and nothing else.
 *
 * <p>Its own phase, and this is why: a clock debugged at the same time as the state
 * machine that depends on it is a clock that gets blamed for the state machine's
 * bugs. Everything here runs with no network, no server and no window, so when
 * §7's graph starts asking what tick it is, this question is already answered.
 */
final class ServerTickTest {

    private static final double TOLERANCE = 0.0001;

    /** One tick's worth of elapsed time, which is how the client advances it. */
    private static final double ONE_TICK = ServerTick.SECONDS_PER_TICK;

    // ===============================================================
    // Before it knows the time
    // ===============================================================

    @Test
    void anUnstartedClockDoesNotCount() {
        /*
         * A clock counting up from zero because nobody has told it the time is worse
         * than one that admits it does not know: everything downstream would treat the
         * count as meaningful and be wrong by however long the server had been up.
         */
        ServerTick clock = new ServerTick();

        assertFalse(clock.isStarted());
        clock.advance(1.0);
        assertEquals(0, clock.tick());
    }

    @Test
    void theFirstObservationStartsItOutright() {
        ServerTick clock = new ServerTick();
        clock.observeUncompensated(50_000);

        assertTrue(clock.isStarted());
        assertEquals(50_000, clock.tick(), "it takes the value rather than easing toward it");
    }

    // ===============================================================
    // Counting
    // ===============================================================

    @Test
    void anUndisturbedClockCountsAtTheFixedRate() {
        ServerTick clock = new ServerTick();
        clock.set(1_000);

        clock.advance(1.0);

        assertEquals(1_000 + ServerTick.TICKS_PER_SECOND, clock.tick(), 0.5,
                "a second of wall clock is a second of ticks");
    }

    @Test
    void itKeepsTheFractionSoSomethingCanInterpolateWithIt() {
        ServerTick clock = new ServerTick();
        clock.set(10);

        clock.advance(ONE_TICK / 2.0);

        assertEquals(10, clock.tick(), "still within tick ten");
        assertEquals(0.5, clock.partial(), 0.01, "and halfway through it");
    }

    // ===============================================================
    // Correcting
    // ===============================================================

    @Test
    void anObservationIsEasedInRatherThanSnappedTo() {
        /*
         * The whole rule. A snap jumps every playing animation and every running
         * cutscene at once, which is a far worse artefact than the drift it corrects.
         */
        ServerTick clock = new ServerTick();
        clock.set(1_000);
        clock.observeUncompensated(1_010);

        assertEquals(1_000, clock.tick(), "observing alone moves nothing");
        assertEquals(10.0, clock.pendingCorrection(), TOLERANCE);

        clock.advance(ONE_TICK);
        assertTrue(clock.pendingCorrection() < 10.0, "and the next step works some of it off");
        assertTrue(clock.pendingCorrection() > 9.0, "a little of it, not all of it");
    }

    @Test
    void aClockThatIsBehindCatchesUpWithoutEverJumping() {
        ServerTick clock = new ServerTick();
        clock.set(1_000);
        clock.observeUncompensated(1_020);

        long previous = clock.tick();
        for (int step = 0; step < 2_000; step++) {
            clock.advance(ONE_TICK);
            long now = clock.tick();
            assertTrue(now - previous <= 2,
                    "a single step moved " + (now - previous) + " ticks, which is a jump");
            previous = now;
        }

        assertEquals(0.0, clock.pendingCorrection(), 0.5, "and it did get there");
    }

    @Test
    void aClockThatIsAheadSlowsDownRatherThanRunningBackwards() {
        /*
         * The failure the rate adjustment exists to prevent. Correcting by adding a
         * signed offset would step the clock backwards whenever the estimate was ahead,
         * and a backwards clock steps every animation backwards with it.
         */
        ServerTick clock = new ServerTick();
        clock.set(1_000);
        clock.observeUncompensated(980);

        double previous = clock.fractionalTick();
        for (int step = 0; step < 500; step++) {
            clock.advance(ONE_TICK);
            double now = clock.fractionalTick();
            assertTrue(now >= previous,
                    "the clock went backwards, from " + previous + " to " + now);
            previous = now;
        }
    }

    @Test
    void correctionsReplaceRatherThanAccumulate() {
        /*
         * Successive observations describe the same drift, not several. Adding them
         * would chase one error repeatedly and overshoot past it.
         */
        ServerTick clock = new ServerTick();
        clock.set(1_000);

        clock.observeUncompensated(1_005);
        clock.observeUncompensated(1_005);
        clock.observeUncompensated(1_005);

        assertEquals(5.0, clock.pendingCorrection(), TOLERANCE);
    }

    @Test
    void aGrossDiscrepancyResetsRatherThanEasingForever() {
        /*
         * A suspended laptop, a stalled link, or a server that restarted underneath this
         * one. Easing across four minutes at ten percent would take forty, spent visibly
         * wrong; a reset is honest and says so in the log.
         */
        ServerTick clock = new ServerTick();
        clock.set(1_000);

        clock.observeUncompensated(1_000 + (long) (ServerTick.TICKS_PER_SECOND * 60));

        assertEquals(1_000 + (long) (ServerTick.TICKS_PER_SECOND * 60), clock.tick());
        assertEquals(0.0, clock.pendingCorrection(), TOLERANCE,
                "a reset leaves nothing outstanding to ease");
    }

    @Test
    void driftInsideTheThresholdIsEasedAndNotReset() {
        ServerTick clock = new ServerTick();
        clock.set(1_000);

        clock.observeUncompensated(1_000 + (long) (ServerTick.RESET_THRESHOLD_TICKS - 2));

        assertEquals(1_000, clock.tick(), "still where it was; the correction is pending");
        assertTrue(clock.pendingCorrection() > 0.0);
    }

    @Test
    void travelTimeIsAddedWhenACallerHasMeasuredIt() {
        /*
         * An observation is the tick the server held when it *sent* the packet. Nothing
         * measures the trip yet, which is why the uncompensated form is named as it is -
         * but the arithmetic is here for section 9, which needs a round trip anyway.
         */
        ServerTick uncompensated = new ServerTick();
        uncompensated.observeUncompensated(1_000);

        ServerTick compensated = new ServerTick();
        compensated.observe(1_000, 0.100);

        assertEquals(8, compensated.tick() - uncompensated.tick(),
                "a hundred milliseconds at eighty ticks a second is eight ticks");
    }

    // ===============================================================
    // Two clients, one server
    // ===============================================================

    @Test
    void twoClientsOnLaggyLinksAgreeWithinTheirLatencyDifference() {
        /*
         * The question section 10 exists to answer. Two clients step their own copies at
         * the fixed rate and correct against stamps that reach them late and out of
         * order; they must stay together well enough that a cutscene playing on both
         * does not visibly drift apart.
         *
         * The bound includes the one-way lag, because an estimate that tracks
         * observations faithfully sits behind by however long the packet took. That is
         * a known and deliberately unpaid cost - see section 20 - and this asserts its
         * size rather than pretending it is not there.
         */
        Random random = new Random(20260823L);

        ServerTick near = new ServerTick();
        ServerTick far = new ServerTick();

        long serverTick = 100_000;
        near.set(serverTick);
        far.set(serverTick);

        double nearLatency = 0.030;
        double farLatency = 0.120;

        double worstGap = 0.0;

        /* Ten seconds of simulated play at the fixed rate. */
        for (int step = 0; step < (int) ServerTick.TICKS_PER_SECOND * 10; step++) {
            serverTick++;
            near.advance(ONE_TICK);
            far.advance(ONE_TICK);

            /*
             * Each client hears from the server a few times a second, with jitter on top
             * of its base latency. The stamp is the tick the server held when it sent.
             */
            if (step % 8 == 0) {
                double jitter = random.nextDouble() * 0.020;
                near.observeUncompensated(
                        serverTick - (long) ((nearLatency + jitter) * ServerTick.TICKS_PER_SECOND));
            }
            if (step % 11 == 0) {
                double jitter = random.nextDouble() * 0.040;
                far.observeUncompensated(
                        serverTick - (long) ((farLatency + jitter) * ServerTick.TICKS_PER_SECOND));
            }

            worstGap = Math.max(worstGap, Math.abs(near.fractionalTick() - far.fractionalTick()));
        }

        double latencyDifferenceTicks =
                (farLatency - nearLatency) * ServerTick.TICKS_PER_SECOND;

        assertTrue(worstGap < latencyDifferenceTicks + 8.0,
                "the two drifted " + worstGap + " ticks apart, past the "
                        + latencyDifferenceTicks + " their latencies explain");
        assertTrue(near.tick() < serverTick,
                "and both sit behind the server, because an observation is already stale");
    }

    @Test
    void aClientKeepsCountingThroughASilentStretch() {
        /*
         * Nothing arrives for two seconds. The estimate has to keep counting on its own
         * rather than freezing, because the server certainly did.
         */
        ServerTick clock = new ServerTick();
        clock.set(500);

        for (int step = 0; step < (int) ServerTick.TICKS_PER_SECOND * 2; step++) {
            clock.advance(ONE_TICK);
        }

        assertEquals(500 + ServerTick.TICKS_PER_SECOND * 2, clock.tick(), 1.0);
    }

    // ===============================================================
    // Conversions
    // ===============================================================

    @Test
    void ticksAndSecondsConvertBothWays() {
        assertEquals(1.0, ServerTick.toSeconds(ServerTick.TICKS_PER_SECOND), TOLERANCE);
        assertEquals(ServerTick.TICKS_PER_SECOND, ServerTick.toTicks(1.0), TOLERANCE);
    }
}
