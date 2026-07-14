package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.StaticCompoundShapeSettings;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.readonly.ConstShape;
import engine.strata.core.util.math.AABB;

import java.util.List;

// ===============================================================
// ChunkCollisionShape
// ===============================================================

/**
 * The baked collision shape for one chunk section: one Jolt
 * {@link ShapeRefC} compound containing both greedy-merged full-cube boxes
 * and individual per-AABB sub-shapes for non-full-cube blocks (stairs, slabs,
 * fences, etc.), plus a parallel material array for the contact listener.
 *
 * <p>Sub-shapes are added in list order. The sub-shape index decoded from a
 * Jolt contact manifold ({@code index = (-subShapeId) - 1}) indexes directly
 * into {@code materials[]} for O(1) material lookup without any hash tables.
 */
public final class ChunkCollisionShape implements AutoCloseable {

    private static final float HALF_CELL = 0.5f;

    private final ShapeRefC shape;
    private final PhysicsMaterialType[] materials;
    private boolean closed;

    private ChunkCollisionShape(ShapeRefC shape, PhysicsMaterialType[] materials) {
        this.shape = shape;
        this.materials = materials;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Baking
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Convenience overload for the no-individual, no-offset case.
     */
    public static ChunkCollisionShape bake(List<GreedyBoxMesher.Box> boxes) {
        return bake(boxes, 0, List.of());
    }

    /**
     * Bakes a compound collision shape from greedy-merged boxes plus optional
     * individual non-full-cube block sub-shapes.
     *
     * <p>The {@code gridOffset} accounts for the ghost-block expansion: boxes
     * from the greedy mesher are positioned in expanded-grid-local space (origin
     * at {@code (sectionMin - SECTION_EXPAND)}). Subtracting {@code gridOffset}
     * converts them to section-local space so block geometry aligns with the
     * body origin placed at the section minimum corner.
     *
     * <p>Individual sub-shapes are already in section-local space (computed
     * during sampling; see {@link ChunkCollisionManager.IndividualSubShape}) and
     * require no offset correction.
     *
     * @param mergedBoxes greedy-merged boxes in expanded-grid-local coordinates.
     * @param gridOffset  number of ghost-block rows prepended ({@code SECTION_EXPAND}).
     * @param individuals non-full-cube blocks to add as exact AABB sub-shapes.
     * @return the baked shape; {@link #isEmpty()} when no collidable geometry exists.
     */
    public static ChunkCollisionShape bake(List<GreedyBoxMesher.Box> mergedBoxes,
                                           int gridOffset,
                                           List<ChunkCollisionManager.IndividualSubShape> individuals) {
        int totalBoxes = mergedBoxes.size();
        for (ChunkCollisionManager.IndividualSubShape sub : individuals) {
            totalBoxes += sub.boxes().size();
        }

        if (totalBoxes == 0) {
            return new ChunkCollisionShape(null, new PhysicsMaterialType[0]);
        }

        StaticCompoundShapeSettings settings = new StaticCompoundShapeSettings();
        PhysicsMaterialType[] materials = new PhysicsMaterialType[totalBoxes];
        int idx = 0;

        /*
         * Add greedy-merged full-cube boxes. The gridOffset subtraction converts
         * expanded-grid-local centres to section-local so ghost-block sub-shapes
         * land at negative local positions (overlapping the adjacent body).
         */
        for (GreedyBoxMesher.Box box : mergedBoxes) {
            float halfX = box.sizeX() * HALF_CELL;
            float halfY = box.sizeY() * HALF_CELL;
            float halfZ = box.sizeZ() * HALF_CELL;
            float centerX = box.minX() + halfX - gridOffset;
            float centerY = box.minY() + halfY - gridOffset;
            float centerZ = box.minZ() + halfZ - gridOffset;

            BoxShape boxShape = new BoxShape(new Vec3(halfX, halfY, halfZ));
            settings.addShape(centerX, centerY, centerZ, (ConstShape) boxShape);
            boxShape.close();
            materials[idx++] = box.material();
        }

        /*
         * Add individual non-full-cube blocks. Each AABB is in block-local space
         * [0, 1]; we translate it to section-local space using the block's
         * section-local position (which may be negative for ghost blocks).
         */
        for (ChunkCollisionManager.IndividualSubShape sub : individuals) {
            for (AABB aabb : sub.boxes()) {
                float halfX = (float) ((aabb.getMaxX() - aabb.getMinX()) * 0.5);
                float halfY = (float) ((aabb.getMaxY() - aabb.getMinY()) * 0.5);
                float halfZ = (float) ((aabb.getMaxZ() - aabb.getMinZ()) * 0.5);
                float centerX = sub.sectionLocalX() + (float) aabb.getMinX() + halfX;
                float centerY = sub.sectionLocalY() + (float) aabb.getMinY() + halfY;
                float centerZ = sub.sectionLocalZ() + (float) aabb.getMinZ() + halfZ;

                BoxShape boxShape = new BoxShape(new Vec3(halfX, halfY, halfZ));
                settings.addShape(centerX, centerY, centerZ, (ConstShape) boxShape);
                boxShape.close();
                materials[idx++] = sub.material();
            }
        }

        com.github.stephengold.joltjni.ShapeResult result = settings.create();
        if (result.hasError()) {
            String error = result.getError();
            settings.close();
            throw new PhysicsInitException(
                    "[ChunkCollisionShape] - Error - Compound build failed: " + error);
        }
        ShapeRefC built = result.get();
        settings.close();
        return new ChunkCollisionShape(built, materials);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Access
    // ═══════════════════════════════════════════════════════════════════════

    public boolean isEmpty() { return shape == null; }
    public ShapeRefC shape() { return shape; }

    public PhysicsMaterialType materialForSubShape(int subShapeIndex) {
        if (subShapeIndex < 0 || subShapeIndex >= materials.length) return null;
        return materials[subShapeIndex];
    }

    public int subShapeCount() { return materials.length; }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (shape != null) shape.close();
    }
}
