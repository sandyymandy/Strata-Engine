package engine.strata.client.render.entity;

import engine.helios.rendering.rendering.mesh.SkinnedVertexLayout;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawArmature;
import engine.strata.client.render.entity.format.RawModel.RawBone;
import engine.strata.client.render.entity.format.RawModel.RawFace;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.format.RawModel.RawInfluence;
import engine.strata.client.render.entity.format.RawModel.RawMesh;
import engine.strata.client.render.entity.format.RawModel.RawTexture;
import engine.strata.client.render.entity.model.EntityModel;
import engine.strata.client.render.entity.model.ModelBaker;
import engine.strata.client.render.entity.model.ModelPart;
import engine.strata.common.util.Vec3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// EntityGeometryTest
// ===============================================================

/**
 * What reaches the GPU for one part.
 *
 * <p>The upload itself needs a device, but the bytes handed to it do not, and
 * they are where the interesting mistake lives: a weighted part used to be
 * uploaded with its rest pose applied, because nothing could re-pose it. Now
 * that the shader can, an authored position that arrives already moved is
 * deformed twice, and the model bends about the wrong place at rest &mdash;
 * which is easy to mistake for a rigging fault.
 */
final class EntityGeometryTest {

    private static final float TOLERANCE = 0.0001f;

    /** One block, in authored units. */
    private static final float BLOCK = 32.0f;

    @Test
    void aWeightedPartKeepsItsAuthoredPositions() {
        EntityModel model = ModelBaker.bake(skinnedMeshModel(), "test");
        ModelPart part = weightedPart(model);
        EntityGeometry.Gathered gathered = EntityGeometry.gather(model, part);

        ByteBuffer vertices = EntityGeometry.interleave(model, gathered, 0.0f, false);
        try {
            for (int v = 0; v < gathered.vertexCount(); v++) {
                int source = gathered.sourceOf()[v];
                int at = v * SkinnedVertexLayout.STRIDE_BYTES;
                for (int axis = 0; axis < 3; axis++) {
                    assertEquals(model.positions()[source * 3 + axis],
                            vertices.getFloat(at + axis * Float.BYTES), TOLERANCE,
                            "vertex " + v + " axis " + axis);
                }
            }
        } finally {
            MemoryUtil.memFree(vertices);
        }
    }

    @Test
    void theOldRestBakeWouldHaveMovedThem() {
        /*
         * The control for the assertion above, which would otherwise pass on a rig whose
         * rest matrices are all the identity — and they are, unless a bone carries a rest
         * rotation, because a local transform is T(pivot) . R . T(-pivot). The fixture
         * rotates its tip bone for exactly this reason, and that is also the only shape of
         * rig on which the missing inverse bind was ever visible.
         */
        EntityModel model = ModelBaker.bake(skinnedMeshModel(), "test");
        Matrix4f[] rest = model.skeleton().restWorldMatrices();
        Matrix4f[] inverseBind = model.skeleton().inverseBindMatrices();

        boolean anyMoved = false;
        for (int v = 0; v < model.vertexCount(); v++) {
            int bone = model.boneIndices()[v * 4];
            Vector3f authored = new Vector3f(model.positions()[v * 3],
                    model.positions()[v * 3 + 1], model.positions()[v * 3 + 2]);

            Vector3f restBaked = rest[bone].transformPosition(new Vector3f(authored));
            Vector3f skinned = rest[bone].mul(inverseBind[bone], new Matrix4f())
                    .transformPosition(new Vector3f(authored));

            assertEquals(0.0f, skinned.distance(authored), TOLERANCE,
                    "the shader's product leaves a vertex where it was authored, at rest");
            if (restBaked.distance(authored) > TOLERANCE) {
                anyMoved = true;
            }
        }
        assertTrue(anyMoved, "the fixture's rest matrices are not all the identity");
    }

    @Test
    void aWeightedVertexCarriesTheInfluencesTheBakeProduced() {
        EntityModel model = ModelBaker.bake(skinnedMeshModel(), "test");
        ModelPart part = weightedPart(model);
        EntityGeometry.Gathered gathered = EntityGeometry.gather(model, part);

        ByteBuffer vertices = EntityGeometry.interleave(model, gathered, 0.0f, false);
        try {
            boolean sawSplitVertex = false;
            for (int v = 0; v < gathered.vertexCount(); v++) {
                int source = gathered.sourceOf()[v];
                int at = v * SkinnedVertexLayout.STRIDE_BYTES;
                int indices = vertices.getInt(at + SkinnedVertexLayout.OFFSET_BONE_INDICES);
                int weights = vertices.getInt(at + SkinnedVertexLayout.OFFSET_BONE_WEIGHTS);

                for (int i = 0; i < EntityModel.INFLUENCES_PER_VERTEX; i++) {
                    assertEquals(model.boneIndices()[source * 4 + i],
                            SkinnedVertexLayout.unpackIndex(indices, i));
                    assertEquals(model.boneWeights()[source * 4 + i],
                            SkinnedVertexLayout.unpackWeight(weights, i), 1.0f / 255.0f);
                }
                if (SkinnedVertexLayout.unpackWeight(weights, 1) > 0.4f) {
                    sawSplitVertex = true;
                }
            }
            assertTrue(sawSplitVertex, "the fixture splits one vertex across both bones");
        } finally {
            MemoryUtil.memFree(vertices);
        }
    }

    @Test
    void aRigidPartStaysInTheNarrowerLayout() {
        EntityModel model = ModelBaker.bake(skinnedMeshModel(), "test");
        ModelPart part = weightedPart(model);
        EntityGeometry.Gathered gathered = EntityGeometry.gather(model, part);

        ByteBuffer rigid = EntityGeometry.interleave(model, gathered, 3.0f, true);
        try {
            assertEquals(gathered.vertexCount() * VertexLayout.STRIDE_BYTES, rigid.remaining());
            assertEquals(3.0f, rigid.getFloat(VertexLayout.OFFSET_MATERIAL), TOLERANCE);
        } finally {
            MemoryUtil.memFree(rigid);
        }
    }

    private static ModelPart weightedPart(EntityModel model) {
        for (ModelPart part : model.parts()) {
            if (!part.isRigid()) {
                return part;
            }
        }
        throw new IllegalStateException("the fixture has a weighted part");
    }

    /**
     * A quad weighted across a two-bone armature, one vertex split evenly. The tip
     * bone carries a rest rotation about a pivot no vertex sits on, which is what makes
     * the rest matrices distinguishable from the identity.
     */
    private static RawModel skinnedMeshModel() {
        return new RawModel(400, "strata:test", null, zero(), zero(), List.of(),
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("head", -1, zero(), zero(), false, List.of())),
                List.of(new RawMesh("hair", 0, zero(), zero(), false, false, 0,
                        new float[] {0, 0, 0, BLOCK, 0, 0, BLOCK, BLOCK, 0, 0, BLOCK, 0},
                        List.of(new RawFace(new int[] {0, 1, 2, 3},
                                new float[] {0, 0, 16, 0, 16, 16, 0, 16})),
                        List.of(
                                List.of(new RawInfluence(0, 1.0f)),
                                List.of(new RawInfluence(0, 1.0f)),
                                List.of(new RawInfluence(0, 0.5f), new RawInfluence(1, 0.5f)),
                                List.of(new RawInfluence(1, 1.0f))))),
                List.of(),
                List.of(new RawArmature("rig", zero(), 0, false, List.of(
                        new RawBone("root", -1, zero(), zero(), 8, false),
                        new RawBone("tip", 0, new Vec3f(0, BLOCK / 2, 0), new Vec3f(0, 0, 30), 8, false)))));
    }

    private static Vec3f zero() {
        return new Vec3f(0, 0, 0);
    }
}
