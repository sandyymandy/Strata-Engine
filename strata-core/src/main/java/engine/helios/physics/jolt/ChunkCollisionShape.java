package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.StaticCompoundShapeSettings;
import com.github.stephengold.joltjni.Vec3;

import java.util.List;

// ===============================================================
// ChunkCollisionShape
// ===============================================================

/**
 * The baked collision shape for one chunk section: a single Jolt
 * {@link ShapeRefC} compound of greedy-merged boxes, plus the parallel array
 * mapping each sub-shape index to its {@link PhysicsMaterialType}.
 *
 * <p>This is the immutable product handed from the background rebuild worker to
 * the tick thread. Building the native compound is the expensive part and is
 * done off the tick thread; installing it is a single {@code setShape} call.
 * Because the compound sub-shapes are added in list order, sub-shape index
 * {@code i} corresponds to {@code materials[i]}, which is exactly the lookup the
 * {@link TerrainContactListener} needs to give a dynamic body the right friction
 * for the specific box it touched.
 *
 * <p>The shape holds a native reference and must be released with {@link #close()}
 * once it is no longer installed on any body. A section may be empty (all air);
 * in that case {@link #isEmpty()} is true, {@link #shape()} is {@code null}, and
 * no body should be created.
 */
public final class ChunkCollisionShape implements AutoCloseable {

    /** Half-extent of a single block cell in world units. */
    private static final float HALF_CELL = 0.5f;

    private final ShapeRefC shape;
    private final PhysicsMaterialType[] materials;
    private boolean closed;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    private ChunkCollisionShape(ShapeRefC shape, PhysicsMaterialType[] materials) {
        this.shape = shape;
        this.materials = materials;
    }

    /**
     * Bakes a compound collision shape from a list of merged boxes, positioned in
     * the section's local space (origin at the section's minimum corner).
     *
     * <p>Each box becomes one {@link com.github.stephengold.joltjni.BoxShape}
     * sub-shape, sized to the box's cell extents and translated to the box's
     * centre. The sub-shape index equals the box's position in the list, so the
     * returned shape's {@code materials[i]} is the material of sub-shape {@code i}.
     *
     * <p>Returns an empty, shapeless instance when the box list is empty, so
     * callers can uniformly test {@link #isEmpty()} rather than special-casing
     * air sections.
     *
     * @param boxes the greedy-merged boxes in section-local cell coordinates.
     * @return the baked shape; {@link #isEmpty()} if {@code boxes} is empty.
     */
    public static ChunkCollisionShape bake(List<GreedyBoxMesher.Box> boxes) {
        if (boxes.isEmpty()) {
            return new ChunkCollisionShape(null, new PhysicsMaterialType[0]);
        }

        StaticCompoundShapeSettings settings = new StaticCompoundShapeSettings();
        PhysicsMaterialType[] materials = new PhysicsMaterialType[boxes.size()];

        for (int i = 0; i < boxes.size(); i++) {
            GreedyBoxMesher.Box box = boxes.get(i);
            materials[i] = box.material();

            float halfX = box.sizeX() * HALF_CELL;
            float halfY = box.sizeY() * HALF_CELL;
            float halfZ = box.sizeZ() * HALF_CELL;

            /*
             * The box spans cells [minX, maxX] inclusive, i.e. world span
             * [minX, maxX+1). Its centre is therefore at minX + sizeX/2. The
             * BoxShape is centred on its own origin, so it is translated to that
             * centre inside the compound.
             */
            float centerX = box.minX() + halfX;
            float centerY = box.minY() + halfY;
            float centerZ = box.minZ() + halfZ;

            com.github.stephengold.joltjni.BoxShape boxShape =
                    new com.github.stephengold.joltjni.BoxShape(new Vec3(halfX, halfY, halfZ));
            settings.addShape(centerX, centerY, centerZ,
                    (com.github.stephengold.joltjni.readonly.ConstShape) boxShape);
            boxShape.close();
        }

        com.github.stephengold.joltjni.ShapeResult result = settings.create();
        if (result.hasError()) {
            String error = result.getError();
            settings.close();
            throw new PhysicsInitException(
                    "[ChunkCollisionShape] - Error - Failed to build chunk compound shape: " + error);
        }
        ShapeRefC built = result.get();
        settings.close();

        return new ChunkCollisionShape(built, materials);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Access
    // ═══════════════════════════════════════════════════════════════════════

    /** @return {@code true} if the section had no collidable blocks. */
    public boolean isEmpty() {
        return shape == null;
    }

    /** @return the native compound shape reference, or {@code null} if empty. */
    public ShapeRefC shape() {
        return shape;
    }

    /**
     * Resolves the material of a sub-shape by index.
     *
     * @param subShapeIndex the compound sub-shape index, as reported by Jolt.
     * @return the material, or {@code null} if the index is out of range.
     */
    public PhysicsMaterialType materialForSubShape(int subShapeIndex) {
        if (subShapeIndex < 0 || subShapeIndex >= materials.length) {
            return null;
        }
        return materials[subShapeIndex];
    }

    /** @return the number of sub-shapes (merged boxes) in the compound. */
    public int subShapeCount() {
        return materials.length;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown
    // ═══════════════════════════════════════════════════════════════════════

    /** Releases the native shape reference. Idempotent. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (shape != null) {
            shape.close();
        }
    }
}
