package engine.helios.physics.math;

// ===============================================================
// SweepResult
// ===============================================================

/**
 * The result of a swept AABB test against a set of block collision shapes.
 *
 * <p>A sweep casts the entity's AABB along one world axis for a given delta and
 * returns how far it can travel before hitting the first obstacle, and on which
 * face it hit.
 *
 * <p>The hit time {@link #t} is in [0, 1]: 0 means the entity cannot move at
 * all (already touching), 1 means no obstacle was found and the entity can
 * travel the full delta. The caller multiplies its intended delta by
 * {@code t - SKIN_WIDTH} to move to just before the contact surface.
 */
public final class SweepResult {

    // ═══════════════════════════════════════════════════════════════════════
    // Constants
    // ═══════════════════════════════════════════════════════════════════════

    /** Sentinel returned when no collision was found. */
    public static final SweepResult NO_HIT = new SweepResult(1.0, false, 0, 0, 0);

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Normalised entry time in [0, 1]. Multiply the intended motion delta by
     * this value to find the safe position just before contact.
     */
    public final double t;

    /** {@code true} when an obstacle was found before t=1. */
    public final boolean hit;

    /**
     * The collision normal on the axis of the sweep: +1 or -1. For example,
     * an X sweep that hits the left face of a block returns normalX = -1
     * (the block face points in the -X direction).
     */
    public final int normalX;
    public final int normalY;
    public final int normalZ;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public SweepResult(double t, boolean hit, int normalX, int normalY, int normalZ) {
        this.t       = t;
        this.hit     = hit;
        this.normalX = normalX;
        this.normalY = normalY;
        this.normalZ = normalZ;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Factories
    // ═══════════════════════════════════════════════════════════════════════

    public static SweepResult hitX(double t, int normalSign) {
        return new SweepResult(t, true, normalSign, 0, 0);
    }

    public static SweepResult hitY(double t, int normalSign) {
        return new SweepResult(t, true, 0, normalSign, 0);
    }

    public static SweepResult hitZ(double t, int normalSign) {
        return new SweepResult(t, true, 0, 0, normalSign);
    }
}
