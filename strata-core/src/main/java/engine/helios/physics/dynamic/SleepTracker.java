package engine.helios.physics.dynamic;

import engine.helios.physics.core.PhysicsConfig;

// ===============================================================
// SleepTracker
// ===============================================================

/**
 * Tracks whether a {@link DynamicBody} qualifies for sleep (dormancy).
 *
 * <p>A body is put to sleep when its total speed stays below
 * {@link PhysicsConfig#SLEEP_VELOCITY_THRESHOLD} for
 * {@link PhysicsConfig#SLEEP_TICKS_REQUIRED} consecutive ticks. While asleep,
 * the body's integration loop is skipped entirely, saving integration and
 * collision work for bodies that have come to rest.
 *
 * <p>Any external impulse, neighbouring body activation, or block change that
 * could affect the body must call {@link #wake()} to re-enter the active
 * integration path.
 */
public final class SleepTracker {

    // ═══════════════════════════════════════════════════════════════════════
    // State
    // ═══════════════════════════════════════════════════════════════════════

    /** Consecutive ticks the body has been below the sleep threshold. */
    private int sleepyTicks = 0;

    /** Whether the body is currently sleeping (integration skipped). */
    private boolean sleeping = false;

    // ═══════════════════════════════════════════════════════════════════════
    // Tick
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Updates the sleep state using the body's current speed this tick.
     *
     * <p>Call once per integration step with the body's total speed in
     * blocks/s. If the speed exceeds the threshold, the sleep counter resets
     * and the body stays awake. If it falls below the threshold for enough
     * consecutive ticks, the body transitions to sleep.
     *
     * @param speed the body's total speed (magnitude of linear velocity) in
     *              blocks/s this tick.
     */
    public void update(double speed) {
        if (speed < PhysicsConfig.SLEEP_VELOCITY_THRESHOLD) {
            sleepyTicks++;
            if (sleepyTicks >= PhysicsConfig.SLEEP_TICKS_REQUIRED) {
                sleeping = true;
            }
        } else {
            sleepyTicks = 0;
            sleeping    = false;
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // External activation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Forces the body awake, resetting the sleep counter. Call whenever an
     * external force, block change, or neighbouring body contact makes the
     * current sleep state invalid.
     */
    public void wake() {
        sleepyTicks = 0;
        sleeping    = false;
    }

    /** @return {@code true} if the body is sleeping and should skip integration. */
    public boolean isSleeping() {
        return sleeping;
    }
}
