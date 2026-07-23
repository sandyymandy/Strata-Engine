package engine.helios.rendering.rendering.frame;

import engine.helios.rendering.rendering.mesh.ArenaMesh;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.pbr.PbrMaterial;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// DrawList
// ===============================================================

/**
 * Mutable accumulator of renderables submitted during a frame's geometry pass.
 *
 * <p>Strata Core fills a {@code DrawList} inside its {@link GeometrySubmitter}
 * callback. Each entry pairs an uploaded {@link GpuMesh} with a
 * {@link PbrMaterial} and a world transform. Helios sorts and records the
 * corresponding draw calls into the G-buffer.
 *
 * <p>The list is owned and reset by the render engine each frame, so submission
 * is allocation-light: existing entry slots are reused across frames.
 */
public final class DrawList {

    private final List<DrawItem> items = new ArrayList<>();
    private int size = 0;

    /**
     * Chunk geometry submitted for the shared-arena indirect path. These entries
     * carry no per-draw transform or material: their vertices are world-space in
     * the shared arena and their material is selected per vertex through the
     * bindless system, so the whole list draws with one indexed indirect call.
     */
    private final List<ArenaMesh> batched = new ArrayList<>();
    private int batchedSize = 0;

    // ===============================================================
    // Submission
    // ===============================================================

    /**
     * Submits a mesh to be drawn this frame with the given material and transform.
     *
     * <p>The transform matrix is copied defensively so the caller may reuse its
     * own matrix instance across many submissions without aliasing.
     *
     * @param mesh      the uploaded geometry to draw.
     * @param material  the PBR material to shade it with.
     * @param transform the model-to-world transform.
     */
    public void draw(GpuMesh mesh, PbrMaterial material, Matrix4f transform) {
        if (mesh == null || !mesh.isAlive()) {
            return;
        }
        DrawItem item;
        if (size < items.size()) {
            item = items.get(size);
        } else {
            item = new DrawItem();
            items.add(item);
        }
        item.mesh = mesh;
        item.material = material;
        item.transform.set(transform);
        size++;
    }

    /**
     * Submits chunk geometry to be drawn this frame through the shared-arena
     * indirect path. No transform or material is needed (see {@link #batched}).
     *
     * @param mesh the arena-resident geometry to draw.
     */
    public void drawBatched(ArenaMesh mesh) {
        if (mesh == null || !mesh.isAlive()) {
            return;
        }
        if (batchedSize < batched.size()) {
            batched.set(batchedSize, mesh);
        } else {
            batched.add(mesh);
        }
        batchedSize++;
    }

    // ===============================================================
    // Consumption (engine-internal)
    // ===============================================================

    /**
     * @return the number of active draw items this frame.
     */
    public int size() {
        return size;
    }

    /**
     * @return the number of arena-batched chunk draws this frame.
     */
    public int batchedSize() {
        return batchedSize;
    }

    /**
     * Returns the batched arena mesh at {@code index}, for the engine's indirect
     * command builder. Indices in {@code [0, batchedSize())} are valid.
     *
     * @param index the batched item index.
     * @return the arena mesh.
     */
    public ArenaMesh batched(int index) {
        if (index < 0 || index >= batchedSize) {
            throw new IndexOutOfBoundsException("Batched item " + index + " of " + batchedSize);
        }
        return batched.get(index);
    }

    /**
     * Returns the draw item at {@code index}. Intended for the render engine's
     * pass recorder; indices in {@code [0, size())} are valid.
     *
     * @param index the item index.
     * @return the live draw item.
     */
    public DrawItem get(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("Draw item " + index + " of " + size);
        }
        return items.get(index);
    }

    /**
     * Resets the list for a new frame without releasing backing capacity.
     */
    public void reset() {
        this.size = 0;
        this.batchedSize = 0;
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A single submitted renderable. Fields are mutable and reused across frames
     * by the pooling scheme in {@link DrawList}; treat instances as read-only
     * once obtained via {@link #get(int)}.
     */
    public static final class DrawItem {
        private GpuMesh mesh;
        private PbrMaterial material;
        private final Matrix4f transform = new Matrix4f();

        /** @return the geometry to draw. */
        public GpuMesh mesh() {
            return mesh;
        }

        /** @return the PBR material. */
        public PbrMaterial material() {
            return material;
        }

        /** @return the model-to-world transform (do not mutate). */
        public Matrix4f transform() {
            return transform;
        }
    }
}
