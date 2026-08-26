package engine.strata.client.render.entity;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.mesh.SkinnedVertexLayout;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.strata.client.render.entity.model.EntityAsset;
import engine.strata.client.render.entity.model.EntityModel;
import engine.strata.client.render.entity.model.ModelPart;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// EntityGeometry
// ===============================================================

/**
 * Uploads baked models to the GPU and hands the meshes back.
 *
 * <h2>One mesh per part, and why the pose is not baked in</h2>
 *
 * <p>A model is uploaded as one mesh <em>per part</em> &mdash; one per authored
 * cuboid or mesh &mdash; with vertices left in the model's own authored space,
 * un-posed. Each part is then drawn with its owning bone's matrix, so a bone
 * that moves takes its geometry with it.
 *
 * <p>The obvious alternative is one mesh for the whole model with the rest pose
 * already applied. That is a single draw per entity and cannot be animated at
 * all: a posed vertex buffer cannot be re-posed, so every instance of a model
 * would be frozen in one attitude and no head would ever turn.
 *
 * <p>What this costs is a draw per part &mdash; thirty-seven for the player
 * model &mdash; which is affordable for the handful of entities in a world
 * today, and is exactly what the batched path replaces: the same parts become
 * indirect commands over a shared arena. Parts are the unit of that work too, so
 * splitting here is a step towards it rather than away from it.
 *
 * <h2>Two layouts, chosen per part</h2>
 *
 * <p>A rigid part &mdash; one every vertex of which names a single bone &mdash;
 * is interleaved into the shared {@link VertexLayout} and drawn through that
 * bone's posed matrix. A part whose vertices are blended across several bones
 * has no single matrix, so it is interleaved into {@link SkinnedVertexLayout}
 * with its influences packed alongside and deformed in the vertex shader against
 * the frame's bone palette. Both keep their authored positions; neither is
 * posed here.
 *
 * <h2>Upload discipline</h2>
 *
 * <p>{@link HeliosRenderEngine#uploadMesh} submits its own Vulkan transfer, so
 * it must never be called from inside the frame's command buffer. That is why
 * {@link #upload} and {@link #meshOf} are separate calls rather than one lazy
 * one: the first sight of a model is invariably in the middle of a frame.
 */
public final class EntityGeometry {

    private static final Logger LOG = CoreLogger.get(EntityGeometry.class);

    private final HeliosRenderEngine engine;

    /** One mesh per part, in the order {@link EntityModel#parts()} lists them. */
    private final Map<EntityModel, GpuMesh[]> uploaded = new HashMap<>();

    public EntityGeometry(HeliosRenderEngine engine) {
        this.engine = engine;
    }

    // ===============================================================
    // Uploading
    // ===============================================================

    /**
     * Uploads a model's parts, if they have not been uploaded already.
     *
     * <p>Must be called <em>outside</em> the frame's command buffer.
     *
     * @param asset the loaded model.
     * @return one mesh per part; entries may be {@code null} for empty parts.
     */
    public GpuMesh[] upload(EntityAsset asset) {
        GpuMesh[] existing = uploaded.get(asset.model());
        if (existing != null) {
            return existing;
        }
        GpuMesh[] parts = uploadParts(asset);
        uploaded.put(asset.model(), parts);
        return parts;
    }

    /**
     * Looks up already-uploaded parts, and uploads nothing.
     *
     * <p>Safe to call while recording a frame, which is the only reason it is
     * separate from {@link #upload}.
     *
     * @param asset the loaded model.
     * @return its part meshes, or {@code null} when it has not been uploaded.
     */
    public GpuMesh[] meshOf(EntityAsset asset) {
        return uploaded.get(asset.model());
    }

    private GpuMesh[] uploadParts(EntityAsset asset) {
        EntityModel model = asset.model();
        List<ModelPart> parts = model.parts();
        GpuMesh[] meshes = new GpuMesh[parts.size()];
        int count = 0;
        int skinned = 0;

        for (int p = 0; p < parts.size(); p++) {
            ModelPart part = parts.get(p);
            if (part.indexCount() == 0) {
                continue;
            }
            meshes[p] = uploadPart(asset, part);
            if (meshes[p] != null) {
                count++;
                if (!part.isRigid()) {
                    skinned++;
                }
            }
        }

        LOG.debug("Uploaded {} as {} part mesh(es), {} of them skinned, {} triangles",
                model.modelId(), count, skinned, model.triangleCount());
        return meshes;
    }

    /**
     * Interleaves one part into its layout and uploads it.
     *
     * <p>A part's vertices are gathered and renumbered so its mesh carries only
     * what it draws. That is possible at all because the bake refuses to share a
     * vertex between two textures, so no vertex belongs to two parts and the
     * gather partitions the model rather than duplicating it.
     */
    private GpuMesh uploadPart(EntityAsset asset, ModelPart part) {
        Gathered gathered = gather(asset.model(), part);
        if (gathered == null) {
            return null;
        }

        float material = asset.materialOf(part.textureIndex());
        ByteBuffer vertices = interleave(asset.model(), gathered, material, part.isRigid());
        ByteBuffer indexBuffer = MemoryUtil.memAlloc(gathered.indices.length * Integer.BYTES);
        try {
            for (int index : gathered.indices) {
                indexBuffer.putInt(index);
            }
            indexBuffer.flip();

            return engine.uploadMesh(new MeshData(vertices, indexBuffer,
                    gathered.vertexCount, gathered.indices.length));
        } finally {
            MemoryUtil.memFree(vertices);
            MemoryUtil.memFree(indexBuffer);
        }
    }

    /**
     * The vertices one part draws, renumbered from zero.
     *
     * @param sourceOf    each local vertex's index in the model's arrays.
     * @param indices     the part's triangles, renumbered against {@code sourceOf}.
     * @param vertexCount how many entries of {@code sourceOf} are live.
     */
    record Gathered(int[] sourceOf, int[] indices, int vertexCount) {
    }

    /**
     * Collects the vertices a part references and renumbers its indices onto
     * them.
     *
     * @return the gather, or {@code null} when the part draws nothing.
     */
    static Gathered gather(EntityModel model, ModelPart part) {
        int[] remap = new int[model.vertexCount()];
        Arrays.fill(remap, -1);
        int[] sourceOf = new int[part.indexCount()];
        int[] indices = new int[part.indexCount()];
        int vertexCount = 0;

        for (int i = 0; i < part.indexCount(); i++) {
            int source = model.indices()[part.indexOffset() + i];
            if (remap[source] < 0) {
                remap[source] = vertexCount;
                sourceOf[vertexCount] = source;
                vertexCount++;
            }
            indices[i] = remap[source];
        }
        return vertexCount == 0 ? null : new Gathered(sourceOf, indices, vertexCount);
    }

    /**
     * Writes a gathered part into whichever layout it is drawn through.
     *
     * <p>Positions and normals are the authored ones in both cases. A skinned
     * part additionally carries the influences the bake produced, packed as the
     * shader reads them.
     *
     * @return a native buffer the caller owns and must free.
     */
    static ByteBuffer interleave(EntityModel model, Gathered gathered, float material,
                                 boolean rigid) {
        int stride = rigid ? VertexLayout.STRIDE_BYTES : SkinnedVertexLayout.STRIDE_BYTES;
        ByteBuffer vertices = MemoryUtil.memAlloc(gathered.vertexCount * stride);

        for (int v = 0; v < gathered.vertexCount; v++) {
            int source = gathered.sourceOf[v];
            vertices.putFloat(model.positions()[source * 3])
                    .putFloat(model.positions()[source * 3 + 1])
                    .putFloat(model.positions()[source * 3 + 2]);
            vertices.putFloat(model.normals()[source * 3])
                    .putFloat(model.normals()[source * 3 + 1])
                    .putFloat(model.normals()[source * 3 + 2]);
            vertices.putFloat(model.uvs()[source * 2])
                    .putFloat(model.uvs()[source * 2 + 1]);
            vertices.putFloat(material);

            if (!rigid) {
                int slot = source * EntityModel.INFLUENCES_PER_VERTEX;
                vertices.putInt(SkinnedVertexLayout.packIndices(model.boneIndices(), slot));
                vertices.putInt(SkinnedVertexLayout.packWeights(model.boneWeights(), slot));
            }
        }
        return vertices.flip();
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    /** Releases every uploaded mesh. */
    public void dispose() {
        for (GpuMesh[] parts : uploaded.values()) {
            for (GpuMesh mesh : parts) {
                if (mesh != null) {
                    mesh.dispose();
                }
            }
        }
        uploaded.clear();
    }
}
