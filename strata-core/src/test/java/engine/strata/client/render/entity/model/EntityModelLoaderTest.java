package engine.strata.client.render.entity.model;

import engine.strata.api.registry.Identifier;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.common.util.Vec3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

// ===============================================================
// EntityModelLoaderTest
// ===============================================================

/**
 * How a model finds its skin, which is a rule about identifiers rather than a
 * field in a file.
 *
 * <p>The rule replaced a reference the geometry used to carry, and it is worth a
 * test because both of that reference's failure modes were silent-ish: a renamed
 * model asked for a file under its old name and was discarded whole after
 * reading and baking perfectly, and a model could never wear a second skin at
 * all.
 */
final class EntityModelLoaderTest {

    @Test
    void aModelsSkinSitsUnderMaterialsWhereItsGeometrySitsUnderModels() {
        assertEquals(Identifier.of("strata:materials/entities/player"),
                EntityModelLoader.skinFor(Identifier.of("strata:models/entities/player")));
    }

    @Test
    void theNamespaceFollowsTheModel() {
        /* An addon's model wears an addon's skin, not the engine's. */
        assertEquals(Identifier.of("mypack:materials/entities/goblin"),
                EntityModelLoader.skinFor(Identifier.of("mypack:models/entities/goblin")));
    }

    @Test
    void renamingAModelRenamesTheSkinItLooksFor() {
        /*
         * The whole point. The old reference was fixed at export, so renaming the
         * geometry left it asking for the file it used to sit beside.
         */
        assertEquals(Identifier.of("strata:materials/entities/player"),
                EntityModelLoader.skinFor(Identifier.of("strata:models/entities/player")));
        assertEquals(Identifier.of("strata:materials/entities/goblin"),
                EntityModelLoader.skinFor(Identifier.of("strata:models/entities/goblin")));
    }

    @Test
    void aPathNotUnderModelsStillResolvesSomewhere() {
        /*
         * Total rather than leaving a case that quietly resolves to something
         * surprising: anything not under models/ simply gains the materials/ prefix.
         */
        assertEquals(Identifier.of("strata:materials/odd/place/thing"),
                EntityModelLoader.skinFor(Identifier.of("strata:odd/place/thing")));
    }

    @Test
    void onlyTheLeadingModelsSegmentIsExchanged() {
        /* A directory called "models" further down is part of the name, not the prefix. */
        assertEquals(Identifier.of("strata:materials/entities/models/player"),
                EntityModelLoader.skinFor(
                        Identifier.of("strata:models/entities/models/player")));
    }

    // ===============================================================
    // Bone roles
    // ===============================================================

    @Test
    void theDefaultRigIsWhatTheConstantsUsedToSay() {
        /*
         * These were six constants across the poser, the camera and this loader. A
         * default that drifts silently changes how every model in the game behaves, so
         * it is written down once here.
         */
        assertEquals("head", EntityRig.DEFAULT.headBone());
        assertEquals("playerCam", EntityRig.DEFAULT.cameraBone());
        assertEquals("neck", EntityRig.DEFAULT.firstPersonHiddenBone());
        assertEquals(45.0f, EntityRig.DEFAULT.maxLookUp());
        assertEquals(30.0f, EntityRig.DEFAULT.maxLookDown());
        assertEquals(4.0f, EntityRig.DEFAULT.thirdPersonDistance());
        assertEquals(EntityRig.CameraAnchoring.BONE, EntityRig.DEFAULT.cameraAnchoring());
    }

    @Test
    void aRigBoneResolvesToItsIndexWhenTheModelHasIt() {
        Skeleton skeleton = skeletonOf("head", "playerCam");

        assertEquals(skeleton.indexOf("playerCam"),
                EntityModelLoader.boneOr(skeleton, "playerCam", skeleton.indexOf("head"),
                        MODEL, "carry the camera"));
    }

    @Test
    void aMissingRigBoneFallsBackRatherThanFailing() {
        /*
         * Every model shipped today has no playerCam bone, and each has to keep working
         * exactly as it did — which is with the camera on the head.
         */
        Skeleton skeleton = skeletonOf("head");
        int head = skeleton.indexOf("head");

        assertEquals(head, EntityModelLoader.boneOr(skeleton, "playerCam", head,
                MODEL, "carry the camera"));
    }

    @Test
    void aModelWithNeitherBoneResolvesToNothingAtAll() {
        Skeleton skeleton = skeletonOf("body");

        assertEquals(-1, EntityModelLoader.boneOr(skeleton, "playerCam", -1,
                MODEL, "carry the camera"),
                "a crate has no head to fall back to, and draws whole");
    }

    private static final Identifier MODEL = Identifier.of("strata:models/entities/test");

    private static Skeleton skeletonOf(String... boneNames) {
        List<RawGroupBone> bones = new ArrayList<>();
        for (String name : boneNames) {
            bones.add(new RawGroupBone(name, -1, ZERO, ZERO, false, List.of()));
        }
        return Skeleton.from(new RawModel(400, "strata:test", null, ZERO, ZERO,
                List.of(), List.of(), bones, List.of(), List.of(), List.of()),
                "test.strentity");
    }

    private static final Vec3f ZERO = new Vec3f(0, 0, 0);
}
