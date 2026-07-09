package engine.helios.physics.jolt;

// ===============================================================
// PhysicsLayers
// ===============================================================

/**
 * The fixed collision-layer scheme shared by the whole physics world.
 *
 * <p>Jolt separates collision filtering into two spaces. <em>Object layers</em>
 * are the fine-grained buckets the narrow phase uses to decide whether two
 * specific bodies may collide; <em>broad-phase layers</em> are the coarse
 * buckets the broad phase uses to prune whole groups cheaply. StrataEngine uses
 * the smallest scheme that expresses "static terrain never needs to be tested
 * against other static terrain": two object layers mapped onto two broad-phase
 * layers.
 *
 * <p>The constants here are the single source of truth consumed by
 * {@link JoltBootstrap} when it builds the layer-filter tables and by
 * {@link BlockBodyFactory} and {@link CharacterController} when they assign a
 * layer to each body they create. Because the counts are compile-time constants,
 * a mismatch between the tables and the bodies is impossible to introduce
 * silently.
 */
public final class PhysicsLayers {

    private PhysicsLayers() {
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Object Layers
    // ═══════════════════════════════════════════════════════════════════════

    /** Static, immovable terrain: block bodies. Never collides with itself. */
    public static final int OBJECT_STATIC = 0;

    /** Everything that moves: entity characters and their inner bodies. */
    public static final int OBJECT_MOVING = 1;

    /** The total number of object layers; must match the values above. */
    public static final int OBJECT_LAYER_COUNT = 2;

    // ═══════════════════════════════════════════════════════════════════════
    // Broad-phase Layers
    // ═══════════════════════════════════════════════════════════════════════

    /** Broad-phase bucket backing {@link #OBJECT_STATIC}. */
    public static final int BROAD_PHASE_STATIC = 0;

    /** Broad-phase bucket backing {@link #OBJECT_MOVING}. */
    public static final int BROAD_PHASE_MOVING = 1;

    /** The total number of broad-phase layers; must match the values above. */
    public static final int BROAD_PHASE_LAYER_COUNT = 2;
}
