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

    /**
     * Transparent debug overlay geometry (e.g. the frozen-frustum faces): each
     * entry pairs a world-space {@link GpuMesh} with an RGBA colour, drawn by a
     * forward, alpha-blended pass after lighting so it is occluded by solid
     * geometry in front and shows through translucently elsewhere.
     */
    private final List<TransparentItem> transparent = new ArrayList<>();
    private int transparentSize = 0;

    /**
     * Entity geometry deformed by a bone palette: each entry pairs a mesh in the
     * skinned vertex layout with the entity's transform and the run of palette
     * slots its bones occupy this frame. Drawn after the rigid lane, with the
     * skinned pipeline bound once.
     */
    private final List<SkinnedItem> skinned = new ArrayList<>();
    private int skinnedSize = 0;

    /** The frame's bone matrices, which the skinned lane indexes into. */
    private final BonePalette bones = new BonePalette();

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

    /**
     * Submits world-space geometry to be drawn as a translucent overlay this
     * frame, alpha-blended over the lit scene and depth-tested against it.
     *
     * @param mesh the world-space geometry to draw.
     * @param r    red in {@code [0,1]}.
     * @param g    green in {@code [0,1]}.
     * @param b    blue in {@code [0,1]}.
     * @param a    alpha in {@code [0,1]}.
     */
    public void drawTransparent(GpuMesh mesh, float r, float g, float b, float a) {
        if (mesh == null || !mesh.isAlive()) {
            return;
        }
        TransparentItem item;
        if (transparentSize < transparent.size()) {
            item = transparent.get(transparentSize);
        } else {
            item = new TransparentItem();
            transparent.add(item);
        }
        item.mesh = mesh;
        item.r = r;
        item.g = g;
        item.b = b;
        item.a = a;
        transparentSize++;
    }

    /**
     * Submits skinned geometry to be drawn this frame, deformed against a run of
     * palette slots the caller has already reserved and filled through
     * {@link #bones()}.
     *
     * <p>The transform matrix is copied defensively, as {@link #draw} copies its
     * own.
     *
     * @param mesh      geometry in the skinned vertex layout.
     * @param transform the entity's model-to-world transform.
     * @param boneBase  the first palette slot holding this entity's bones.
     * @param boneCount how many slots it holds.
     */
    public void drawSkinned(GpuMesh mesh, Matrix4f transform, int boneBase, int boneCount) {
        if (mesh == null || !mesh.isAlive() || boneBase < 0 || boneCount <= 0) {
            return;
        }
        SkinnedItem item;
        if (skinnedSize < skinned.size()) {
            item = skinned.get(skinnedSize);
        } else {
            item = new SkinnedItem();
            skinned.add(item);
        }
        item.mesh = mesh;
        item.transform.set(transform);
        item.boneBase = boneBase;
        item.boneCount = boneCount;
        skinnedSize++;
    }

    /** @return the frame's bone palette, to reserve and fill before submitting. */
    public BonePalette bones() {
        return bones;
    }

    // ===============================================================
    // Consumption (engine-internal)
    // ===============================================================

    /** @return the number of transparent overlay items this frame. */
    public int transparentSize() {
        return transparentSize;
    }

    /**
     * Returns the transparent overlay item at {@code index}, for the engine's
     * overlay pass. Indices in {@code [0, transparentSize())} are valid.
     *
     * @param index the item index.
     * @return the transparent item.
     */
    public TransparentItem transparent(int index) {
        if (index < 0 || index >= transparentSize) {
            throw new IndexOutOfBoundsException("Transparent item " + index + " of " + transparentSize);
        }
        return transparent.get(index);
    }

    /** @return the number of skinned draws this frame. */
    public int skinnedSize() {
        return skinnedSize;
    }

    /**
     * Returns the skinned item at {@code index}, for the engine's skinned pass.
     * Indices in {@code [0, skinnedSize())} are valid.
     *
     * @param index the item index.
     * @return the skinned item.
     */
    public SkinnedItem skinned(int index) {
        if (index < 0 || index >= skinnedSize) {
            throw new IndexOutOfBoundsException("Skinned item " + index + " of " + skinnedSize);
        }
        return skinned.get(index);
    }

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
        this.transparentSize = 0;
        this.skinnedSize = 0;
        this.bones.reset();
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

    /**
     * One skinned renderable: a mesh in the skinned layout, the entity transform
     * it is drawn with, and the palette run its bones occupy. Mutable and pooled
     * across frames like {@link DrawItem}; treat as read-only once obtained via
     * {@link #skinned(int)}.
     */
    public static final class SkinnedItem {
        private GpuMesh mesh;
        private final Matrix4f transform = new Matrix4f();
        private int boneBase;
        private int boneCount;

        /** @return the geometry to draw. */
        public GpuMesh mesh() {
            return mesh;
        }

        /** @return the entity's model-to-world transform (do not mutate). */
        public Matrix4f transform() {
            return transform;
        }

        /** @return the first palette slot holding this entity's bones. */
        public int boneBase() {
            return boneBase;
        }

        /** @return how many palette slots it holds. */
        public int boneCount() {
            return boneCount;
        }
    }

    /**
     * A translucent overlay renderable: a world-space mesh and its RGBA colour.
     * Mutable and pooled across frames like {@link DrawItem}; treat as read-only
     * once obtained via {@link #transparent(int)}.
     */
    public static final class TransparentItem {
        private GpuMesh mesh;
        private float r;
        private float g;
        private float b;
        private float a;

        /** @return the geometry to draw. */
        public GpuMesh mesh() {
            return mesh;
        }

        public float r() {
            return r;
        }

        public float g() {
            return g;
        }

        public float b() {
            return b;
        }

        public float a() {
            return a;
        }
    }
}
