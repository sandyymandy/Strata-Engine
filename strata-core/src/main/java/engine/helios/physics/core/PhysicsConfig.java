package engine.helios.physics.core;

// ===============================================================
// PhysicsConfig
// ===============================================================

/**
 * All tuning constants for the custom physics engine in one place.
 *
 * <p>Keeping constants here instead of scattered through solvers means a single
 * file controls the feel of the entire simulation. Modify freely between
 * iterations to tune the game feel without touching solver logic.
 */
public final class PhysicsConfig {

    private PhysicsConfig() {}

    // ═══════════════════════════════════════════════════════════════════════
    // Simulation fundamentals
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Authoritative fixed simulation tick rate in ticks/second.
     *
     * <p>This is the single knob for the whole engine's logic rate: the game
     * loop clock ({@code EngineClock}) reads it, and {@link #FIXED_DT} is
     * derived from it. Because the physics is force-based (all accelerations,
     * friction, and drag are expressed per second and integrated against
     * {@link #FIXED_DT}), changing this rate keeps the simulation's real-time
     * behaviour identical — a higher rate just integrates more finely.
     */
    public static final float TICKS_PER_SECOND = 80.0f;

    /** Fixed timestep in seconds, derived from {@link #TICKS_PER_SECOND}. */
    public static final float FIXED_DT = 1.0f / TICKS_PER_SECOND;

    /** Gravitational acceleration in blocks/s². Applied per tick to Y velocity. */
    public static final float GRAVITY = 30.0f;

    /** Terminal fall speed in blocks/s (prevents infinite fall acceleration). */
    public static final float MAX_FALL_SPEED = 80.0f;

    // ═══════════════════════════════════════════════════════════════════════
    // Character movement (force-based momentum)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Ground acceleration in blocks/s² the entity can apply toward its input
     * "wish" direction while grounded.
     *
     * <p>The character no longer has its velocity assigned directly. Each tick
     * the solver integrates real momentum: it accelerates the stored velocity
     * toward the wish velocity by at most {@code accel · dt}, capped so input
     * alone never pushes the entity past its wish speed. Momentum below that
     * cap persists across ticks and is decayed only by friction and drag —
     * this is what produces starting/stopping inertia instead of instant
     * snapping.
     */
    public static final float PLAYER_GROUND_ACCEL = 60.0f;

    /**
     * Air acceleration in blocks/s² — much lower than ground acceleration so
     * the entity has limited air control and cannot freely redirect momentum
     * while airborne.
     */
    public static final float PLAYER_AIR_ACCEL = 12.0f;

    /**
     * Linear air-drag coefficient (per second) applied to an airborne
     * entity's horizontal velocity: {@code v *= 1 − ENTITY_AIR_DRAG · dt}.
     * Models aerodynamic resistance so horizontal air momentum bleeds off
     * gradually rather than being preserved forever.
     */
    public static final float ENTITY_AIR_DRAG = 0.8f;

    /**
     * Default entity mass in kg, used for contact impulse resolution against
     * dynamic bodies. Deliberately heavy relative to a 1 kg prop so a light
     * object cannot shove the player around, while a heavy body still can.
     */
    public static final float ENTITY_MASS = 70.0f;

    /**
     * Minimum downward impact speed (blocks/s) required for a landing to
     * bounce on a {@code BOUNCY} surface. Below this the body simply comes to
     * rest so it does not jitter with tiny residual bounces.
     */
    public static final float BOUNCE_MIN_SPEED = 2.0f;

    // ═══════════════════════════════════════════════════════════════════════
    // Entity character solver
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Maximum ledge height an entity auto-steps without jumping, in blocks.
     * The entity smoothly climbs obstacles shorter than this.
     */
    public static final float STEP_HEIGHT = 0.55f;

    /**
     * Small gap maintained between the entity's collision shape and block
     * surfaces to prevent numerical embedding. In blocks.
     */
    public static final float SKIN_WIDTH = 0.001f;

    /**
     * Distance of the downward ground probe cast after each sweep step.
     * If the probe hits a surface, the entity is considered grounded.
     */
    public static final float GROUND_PROBE_DIST = 0.05f;

    // ═══════════════════════════════════════════════════════════════════════
    // Block shape cache streaming
    // ═══════════════════════════════════════════════════════════════════════

    /** Horizontal radius of the block shape cache window around each body. */
    public static final int CACHE_RADIUS_H = 32;

    /** Vertical radius of the block shape cache window around each body. */
    public static final int CACHE_RADIUS_V = 32;

    // ═══════════════════════════════════════════════════════════════════════
    // Surface material — Coulomb friction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Global scale on Coulomb friction deceleration.
     *
     * <p>Kinetic friction decelerates a body at {@code μ · g · FRICTION_SCALE}
     * blocks/s², where {@code μ} is the surface
     * {@link engine.helios.physics.material.PhysicsMaterialType#friction()}
     * coefficient in {@code [0, 1]} and {@code g} is {@link #GRAVITY}. The
     * deceleration is constant (speed- and mass-independent), exactly as real
     * Coulomb friction — a body slides to a stop at a fixed rate rather than
     * losing a fixed fraction of speed each tick.
     *
     * <p><b>Coefficient mapping.</b> {@code μ = 1} is maximum grip: the body
     * stops almost immediately. {@code μ = 0} is frictionless: the body keeps
     * its momentum and slides for a very long time (ice sits near the bottom
     * of the range, rough near the top). This scale sets how grippy the whole
     * simulation feels; it is chosen so that at {@code μ = 1} the stopping
     * deceleration roughly matches the player's ground acceleration, so full
     * grip halts the player fast without preventing them from moving.
     */
    public static final float FRICTION_SCALE = 2.0f;

    // ═══════════════════════════════════════════════════════════════════════
    // Dynamic bodies
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Speed below which a DynamicBody's velocity is treated as zero for sleep
     * purposes (in blocks/s).
     */
    public static final float SLEEP_VELOCITY_THRESHOLD = 0.05f;

    /**
     * Number of consecutive ticks a DynamicBody must remain below
     * {@link #SLEEP_VELOCITY_THRESHOLD} before it is put to sleep. Derived from
     * a fixed 1.5 s dwell so the sleep delay stays constant in real time
     * regardless of {@link #TICKS_PER_SECOND}.
     */
    public static final int SLEEP_TICKS_REQUIRED = Math.round(1.5f * TICKS_PER_SECOND);

    /**
     * Linear air-drag coefficient per second for DynamicBodies, applied as
     * {@code v *= 1 − AIR_DRAG · dt}. Expressed per second (not per tick) so it
     * is independent of {@link #TICKS_PER_SECOND}.
     */
    public static final float AIR_DRAG = 0.8f;

    // ═══════════════════════════════════════════════════════════════════════
    // Player manipulator (Bethesda-style grab)
    // ═══════════════════════════════════════════════════════════════════════

    /** Spring stiffness for the hold spring-damper, in N/block. */
    public static final float MANIPULATION_SPRING_K = 200.0f;

    /** Damper coefficient for the hold spring-damper. */
    public static final float MANIPULATION_DAMPER_C = 30.0f;

    /** Hold point distance in front of the player's eye, in blocks. */
    public static final float HOLD_DISTANCE = 2.5f;

    // ═══════════════════════════════════════════════════════════════════════
    // Constraint solver
    // ═══════════════════════════════════════════════════════════════════════

    /** Sequential impulse iterations per tick for the constraint solver. */
    public static final int SOLVER_ITERATIONS = 4;

    /** Baumgarte stabilisation factor — fraction of penetration corrected per tick. */
    public static final float BAUMGARTE = 0.2f;
}
