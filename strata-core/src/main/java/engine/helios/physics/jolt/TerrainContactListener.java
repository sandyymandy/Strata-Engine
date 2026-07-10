package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.ContactManifold;
import com.github.stephengold.joltjni.ContactSettings;
import com.github.stephengold.joltjni.CustomContactListener;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.ConcurrentHashMap;

// ===============================================================
// TerrainContactListener
// ===============================================================

/**
 * A Jolt {@link CustomContactListener} that gives dynamic rigid bodies the right
 * friction and restitution when they land on terrain of a particular
 * {@link PhysicsMaterialType} — so a crate slides on ice and sticks in
 * honey, not just the player.
 *
 * <p>Jolt combines friction and restitution once per body pair before passing
 * it to this listener. By overriding {@code setCombinedFriction} and
 * {@code setCombinedRestitution} on the {@link ContactSettings} we replace the
 * default geometric-mean result with the terrain block's exact values.
 *
 * <p><strong>Callback signature.</strong> {@link CustomContactListener} exposes
 * its callbacks as raw-{@code long} virtual-address methods. Inside each
 * callback the addresses are wrapped in lightweight, non-owning JVM objects
 * ({@link Body}, {@link ContactManifold}, {@link ContactSettings}) and
 * immediately discarded — no native memory is allocated or freed.
 *
 * <p><strong>Scope.</strong> {@code CharacterVirtual} entities do not report
 * through this listener; their ice/honey feel comes from the per-tick
 * ground-material lookup in {@link CharacterController}. This listener only
 * affects dynamic rigid bodies (dropped items, debris) once they exist.
 *
 * <p><strong>Material source.</strong> Two registration kinds are supported:
 * <ul>
 *   <li>Single-material bodies — one {@link PhysicsMaterialType} per body id.
 *   <li>Compound section bodies — a {@link PhysicsMaterialType} array keyed by
 *       sub-shape index, stored alongside the body id. The sub-shape index is
 *       decoded from the raw sub-shape id using the formula
 *       {@code index = (-subShapeId) - 1}, which matches the observed encoding
 *       in jolt-jni where the first sub-shape of a compound is assigned id
 *       {@code -1}, the second {@code -2}, and so on.
 * </ul>
 *
 * <p><strong>Threading.</strong> Jolt calls the contact callbacks from multiple
 * worker threads concurrently. The material maps are
 * {@link ConcurrentHashMap}s and the callbacks only read them, so no external
 * locking is required. Registration and unregistration happen on the tick thread
 * between steps.
 */
public final class TerrainContactListener extends CustomContactListener {

    private static final Logger LOG = CoreLogger.get(TerrainContactListener.class);

    // ═══════════════════════════════════════════════════════════════════════
    // Material maps
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Terrain body id → its single surface material. Used by bodies that are
     * one uniform material throughout (kept for future use with non-compound
     * terrain bodies; currently all terrain is compound).
     */
    private final ConcurrentHashMap<Integer, PhysicsMaterialType> singleMaterials =
            new ConcurrentHashMap<>();

    /**
     * Terrain body id → the baked compound shape whose sub-shape material array
     * provides per-box friction lookup. The compound's sub-shape index is decoded
     * from the raw sub-shape id using {@code index = (-subShapeId) - 1}.
     */
    private final ConcurrentHashMap<Integer, ChunkCollisionShape> compoundShapes =
            new ConcurrentHashMap<>();

    // ═══════════════════════════════════════════════════════════════════════
    // Registration
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Registers a single-material terrain body so contacts against it use its
     * exact friction and restitution.
     *
     * @param bodyId   the Jolt body id.
     * @param material the surface material; ignored if {@code null}.
     */
    public void registerBody(int bodyId, PhysicsMaterialType material) {
        if (material == null) {
            return;
        }
        singleMaterials.put(bodyId, material);
    }

    /**
     * Registers a chunk-section compound body so contacts against each merged
     * box use that box's exact material, resolved through the sub-shape id.
     *
     * @param bodyId the Jolt body id of the section.
     * @param shape  the baked compound shape; ignored if {@code null} or empty.
     */
    public void registerCompound(int bodyId, ChunkCollisionShape shape) {
        if (shape == null || shape.isEmpty()) {
            return;
        }
        compoundShapes.put(bodyId, shape);
    }

    /**
     * Removes any material registration (single or compound) for a body. Safe
     * to call for an unregistered id.
     *
     * @param bodyId the Jolt body id.
     */
    public void unregisterBody(int bodyId) {
        singleMaterials.remove(bodyId);
        compoundShapes.remove(bodyId);
    }

    /** Drops all registrations. Called on physics teardown. */
    public void clear() {
        singleMaterials.clear();
        compoundShapes.clear();
    }

    /** @return the total number of terrain bodies currently registered. */
    public int registeredCount() {
        return singleMaterials.size() + compoundShapes.size();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Contact callbacks — raw-long overrides
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * {@inheritDoc}
     *
     * <p>Called by a Jolt worker thread when two bodies first touch. Applies
     * the terrain material's friction and restitution to the new contact.
     */
    @Override
    public void onContactAdded(long body1Va, long body2Va,
                               long manifoldVa, long settingsVa) {
        applyMaterial(body1Va, body2Va, manifoldVa, settingsVa);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Called each step while two bodies remain in contact. Re-applies the
     * terrain material so the override persists beyond the first frame.
     */
    @Override
    public void onContactPersisted(long body1Va, long body2Va,
                                   long manifoldVa, long settingsVa) {
        applyMaterial(body1Va, body2Va, manifoldVa, settingsVa);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Resolution
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Resolves the terrain material for whichever of the two bodies is terrain
     * and writes its friction and restitution onto the contact settings. Wraps
     * the raw virtual addresses in lightweight, non-owning JVM objects for the
     * duration of this call only.
     */
    private void applyMaterial(long body1Va, long body2Va,
                               long manifoldVa, long settingsVa) {
        /*
         * Wrap the raw virtual addresses in non-owning JVM objects. These are
         * stack-scoped; they allocate no native memory and free nothing.
         */
        Body body1 = new Body(body1Va);
        Body body2 = new Body(body2Va);
        ContactManifold manifold = new ContactManifold(manifoldVa);

        /*
         * Try body1 as terrain first, using sub-shape 1 from the manifold.
         * If body1 isn't terrain, try body2 with sub-shape 2.
         */
        PhysicsMaterialType material = materialFor(body1.getId(), manifold.getSubShapeId1());
        if (material == null) {
            material = materialFor(body2.getId(), manifold.getSubShapeId2());
        }
        if (material == null) {
            return;
        }

        /*
         * Wrap the settings VA (not owned — Jolt owns it for the duration of
         * the callback) and override the combined friction/restitution.
         */
        ContactSettings settings = new ContactSettings(settingsVa);
        settings.setCombinedFriction(material.friction());
        settings.setCombinedRestitution(material.restitution());
    }

    /**
     * Looks up the surface material for one body, resolving the sub-shape for
     * compound section bodies.
     *
     * <p>For compound sections, Jolt encodes the sub-shape index in the raw
     * id as {@code id = -(index + 1)}, so the inverse is
     * {@code index = (-subShapeId) - 1}. If the decoded index is out of range,
     * no override is applied (returns {@code null}).
     *
     * @param bodyId     the Jolt body id.
     * @param subShapeId the raw sub-shape id from the {@link ContactManifold}.
     * @return the surface material, or {@code null} if the body is not terrain.
     */
    private PhysicsMaterialType materialFor(int bodyId, int subShapeId) {
        ChunkCollisionShape compound = compoundShapes.get(bodyId);
        if (compound != null) {
            /*
             * Decode sub-shape id to an index. Jolt assigns sub-shape ids
             * starting at -1 for the first child in a compound, -2 for the
             * second, etc. (observed behavior in jolt-jni; not formally
             * documented). A non-negative id means this body's shape isn't a
             * compound or the contact is with the compound's bounding shape, so
             * we skip the override rather than risk an out-of-bounds access.
             */
            if (subShapeId >= 0) {
                return null;
            }
            int index = (-subShapeId) - 1;
            return compound.materialForSubShape(index);
        }

        return singleMaterials.get(bodyId);
    }
}
