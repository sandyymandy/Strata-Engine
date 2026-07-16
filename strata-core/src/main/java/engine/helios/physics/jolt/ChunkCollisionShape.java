package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.StaticCompoundShapeSettings;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.readonly.ConstShape;
import engine.strata.core.util.math.AABB;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// ===============================================================
// ChunkCollisionShape
// ===============================================================

/**
 * The baked collision shape for one chunk section: one Jolt {@link ShapeRefC}
 * compound containing both greedy-merged full-cube boxes and individual
 * per-AABB sub-shapes for non-full-cube blocks, plus a parallel material array
 * for the contact listener.
 *
 * <p>A snapshot of the source box geometry is retained in
 * {@link #debugBoxes()} so the debug renderer can draw the collision mesh
 * without going back through Jolt (which would require native decomposition).
 */
public final class ChunkCollisionShape implements AutoCloseable {

    private static final float HALF_CELL = 0.5f;

    private final ShapeRefC shape;
    private final PhysicsMaterialType[] materials;

    /**
     * CPU-side snapshot of all AABB geometry baked into this shape, in
     * section-local space (origin = section minimum corner). Used by the debug
     * renderer; the list is empty when the shape was built with no geometry.
     */
    private final List<AABB> debugBoxes;

    private boolean closed;

    private ChunkCollisionShape(ShapeRefC shape,
                                PhysicsMaterialType[] materials,
                                List<AABB> debugBoxes) {
        this.shape      = shape;
        this.materials  = materials;
        this.debugBoxes = Collections.unmodifiableList(debugBoxes);
    }

    // ===============================================================
    // Baking
    // ===============================================================

    /** Convenience overload — no ghost-offset, no individuals. */
    public static ChunkCollisionShape bake(List<GreedyBoxMesher.Box> boxes) {
        return bake(boxes, 0, List.of());
    }

    /**
     * Bakes a compound collision shape from greedy-merged boxes plus optional
     * individual non-full-cube block sub-shapes.
     *
     * @param mergedBoxes greedy-merged boxes in expanded-grid-local coordinates.
     * @param gridOffset  ghost-block rows prepended ({@code SECTION_EXPAND}).
     * @param individuals non-full-cube blocks as exact AABB sub-shapes.
     * @return the baked shape; {@link #isEmpty()} when no collidable geometry.
     */
    public static ChunkCollisionShape bake(List<GreedyBoxMesher.Box> mergedBoxes,
                                           int gridOffset,
                                           List<ChunkCollisionManager.IndividualSubShape> individuals) {
        int totalBoxes = mergedBoxes.size();
        for (ChunkCollisionManager.IndividualSubShape sub : individuals) {
            totalBoxes += sub.boxes().size();
        }

        if (totalBoxes == 0) {
            return new ChunkCollisionShape(null, new PhysicsMaterialType[0], List.of());
        }

        StaticCompoundShapeSettings settings = new StaticCompoundShapeSettings();
        PhysicsMaterialType[] materials      = new PhysicsMaterialType[totalBoxes];
        List<AABB> debugBoxes                = new ArrayList<>(totalBoxes);
        int idx = 0;

        for (GreedyBoxMesher.Box box : mergedBoxes) {
            float halfX   = box.sizeX() * HALF_CELL;
            float halfY   = box.sizeY() * HALF_CELL;
            float halfZ   = box.sizeZ() * HALF_CELL;
            float centerX = box.minX() + halfX - gridOffset;
            float centerY = box.minY() + halfY - gridOffset;
            float centerZ = box.minZ() + halfZ - gridOffset;

            BoxShape boxShape = new BoxShape(new Vec3(halfX, halfY, halfZ));
            settings.addShape(centerX, centerY, centerZ, (ConstShape) boxShape);
            boxShape.close();
            materials[idx++] = box.material();

            // Snapshot in section-local space for the debug renderer
            debugBoxes.add(new AABB(
                    centerX - halfX, centerY - halfY, centerZ - halfZ,
                    centerX + halfX, centerY + halfY, centerZ + halfZ));
        }

        for (ChunkCollisionManager.IndividualSubShape sub : individuals) {
            for (AABB aabb : sub.boxes()) {
                float halfX   = (float) ((aabb.getMaxX() - aabb.getMinX()) * 0.5);
                float halfY   = (float) ((aabb.getMaxY() - aabb.getMinY()) * 0.5);
                float halfZ   = (float) ((aabb.getMaxZ() - aabb.getMinZ()) * 0.5);
                float centerX = sub.sectionLocalX() + (float) aabb.getMinX() + halfX;
                float centerY = sub.sectionLocalY() + (float) aabb.getMinY() + halfY;
                float centerZ = sub.sectionLocalZ() + (float) aabb.getMinZ() + halfZ;

                BoxShape boxShape = new BoxShape(new Vec3(halfX, halfY, halfZ));
                settings.addShape(centerX, centerY, centerZ, (ConstShape) boxShape);
                boxShape.close();
                materials[idx++] = sub.material();

                debugBoxes.add(new AABB(
                        centerX - halfX, centerY - halfY, centerZ - halfZ,
                        centerX + halfX, centerY + halfY, centerZ + halfZ));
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
        return new ChunkCollisionShape(built, materials, debugBoxes);
    }

    // ===============================================================
    // Access
    // ===============================================================

    public boolean isEmpty()      { return shape == null; }
    public ShapeRefC shape()      { return shape; }

    /**
     * @return CPU-side AABB snapshot in section-local space for debug
     *         rendering. Empty when the shape has no geometry.
     */
    public List<AABB> debugBoxes() { return debugBoxes; }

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
