package engine.strata.client.render.entity.format;

import engine.strata.client.render.entity.format.RawModel.RawArmature;
import engine.strata.client.render.entity.format.RawModel.RawBone;
import engine.strata.client.render.entity.format.RawModel.RawCuboid;
import engine.strata.client.render.entity.format.RawModel.RawFace;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.format.RawModel.RawInfluence;
import engine.strata.client.render.entity.format.RawModel.RawMesh;
import engine.strata.client.render.entity.format.RawModel.RawTexture;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// StrEntityReaderTest
// ===============================================================

/**
 * The {@code .strentity} reader, which is byte arithmetic and nothing else.
 *
 * <p>No GPU, no window and no world: parsing a model is turning bytes into
 * records, so all of it is assertable directly. That is the property worth
 * protecting, because the alternative &mdash; discovering a header off by two
 * bytes by looking at a deformed character on screen &mdash; is the slowest
 * possible way to find it.
 *
 * <p>The four header layouts get most of the attention here. A version-specific
 * field read in the wrong version does not fail; it shifts every subsequent
 * field and produces a model that loads and is quietly wrong, which is the one
 * failure this format can produce that a person would not immediately spot.
 *
 * <p>What these tests cannot do is prove agreement with Blockbench &mdash; see
 * {@link StrEntityFixtures} for why. They prove the reader handles every version
 * it claims to, and refuses everything it cannot trust.
 */
final class StrEntityReaderTest {

    private static final float TOLERANCE = 0.0001f;

    /** Every published binary version, all of which are still in the wild. */
    private static final int[] ALL_VERSIONS = {200, 300, 301, 400, 500, 510, 511};

    // ===============================================================
    // Header layouts
    // ===============================================================

    @Test
    void readsTheSameRigidModelFromEveryVersion() {
        for (int version : ALL_VERSIONS) {
            RawModel model = StrEntityReader.read(
                    StrEntityFixtures.singleCuboid(version), "box.strentity");

            assertEquals(version, model.version(), "version " + version);
            assertEquals("strata:box", model.modelId(), "version " + version);
            assertEquals(1, model.cuboids().size(), "version " + version);
            assertEquals(1, model.groupBones().size(), "version " + version);
            assertEquals(1, model.textures().size(), "version " + version);

            /*
             * The bounds sit immediately after the fields whose offsets move between
             * versions, so they are the first thing a mis-sized header corrupts.
             */
            assertEquals(-4.0f, model.boundsMin().getX(), TOLERANCE, "version " + version);
            assertEquals(16.0f, model.boundsMax().getY(), TOLERANCE, "version " + version);
        }
    }

    @Test
    void readsTheSkinReferenceOnlyFromVersion400() {
        /* v4.0 is the only version that ever wrote one. */
        assertEquals("strata:skins/box",
                StrEntityReader.read(StrEntityFixtures.singleCuboid(400), "v400").skinId());

        /*
         * Every other version has no skin field. Reading one anyway would consume two
         * bytes of the reserved tail and leave the string table two bytes adrift — and
         * v5.0 is the version that gave those bytes back, so it is the one this guards.
         */
        for (int version : new int[] {200, 300, 301, 500, 510}) {
            assertNull(StrEntityReader.read(
                            StrEntityFixtures.singleCuboid(version), "v" + version).skinId(),
                    "version " + version + " carries no skin reference");
        }
    }

    @Test
    void readsArmaturesOnlyFromVersion300() {
        RawModel v200 = StrEntityReader.read(StrEntityFixtures.empty(200), "v200");
        assertFalse(v200.hasArmatures());
        assertTrue(v200.armatures().isEmpty());
    }

    @Test
    void readsTheArmatureParentBoneOnlyFromVersion301() {
        /* v3.0 has no parentGroupBoneIndex, so every armature reads as a root. */
        RawArmature v300 = StrEntityReader.read(
                StrEntityFixtures.skinnedQuad(300), "v300").armatures().get(0);
        assertEquals(-1, v300.parentGroupBoneIndex());

        /* v3.1 added it, and this fixture parents the armature to group bone 0. */
        for (int version : new int[] {301, 400}) {
            RawArmature armature = StrEntityReader.read(
                    StrEntityFixtures.skinnedQuad(version), "v" + version).armatures().get(0);
            assertEquals(0, armature.parentGroupBoneIndex(), "version " + version);
        }
    }

    @Test
    void readsTheUvGridSeparatelyFromThePixelSize() {
        /*
         * A 1024-pixel texture unwrapped on a 512 grid: two image pixels to the UV
         * unit. Normalising by the pixel size halves every coordinate and the model
         * samples a quarter of its own atlas — right-shaped geometry textured from
         * the wrong place, with anything landing in a blank region discarded outright.
         */
        RawModel model = StrEntityReader.read(
                new StrEntityFixtures.Model(510).modelId("strata:m")
                        .texture("atlas", 1024, 1024, 512, 512).build(),
                "v510.strentity");

        RawTexture texture = model.textures().get(0);
        assertEquals(1024, texture.width());
        assertEquals(1024, texture.height());
        assertEquals(512, texture.uvWidth());
        assertEquals(512, texture.uvHeight());
    }

    @Test
    void olderFilesFallBackToThePixelSizeAsTheirUvGrid() {
        /*
         * Before v5.1 the grid was not recorded, so the pixel size is the only answer
         * such a file can give. Correct whenever a texture was unwrapped at its own
         * resolution, which is why the omission went unnoticed.
         */
        for (int version : new int[] {200, 300, 301, 400, 500}) {
            RawTexture texture = StrEntityReader.read(
                    StrEntityFixtures.singleCuboid(version), "v" + version)
                    .textures().get(0);
            assertEquals(texture.width(), texture.uvWidth(), "version " + version);
            assertEquals(texture.height(), texture.uvHeight(), "version " + version);
        }
    }

    // ===============================================================
    // Geometry
    // ===============================================================

    @Test
    void readsACuboidWithItsFacesAndInflation() {
        RawModel model = StrEntityReader.read(
                StrEntityFixtures.singleCuboid(400), "box.strentity");
        RawCuboid cuboid = model.cuboids().get(0);

        assertEquals("body_cuboid_0", cuboid.name());
        assertEquals(0.25f, cuboid.inflate(), TOLERANCE);
        assertFalse(cuboid.hidden());
        assertEquals(-4.0f, cuboid.from().getX(), TOLERANCE);
        assertEquals(16.0f, cuboid.to().getY(), TOLERANCE);

        /* Only the faces that carry a texture are written, so two of six here. */
        assertEquals(2, cuboid.faces().size());
        assertEquals(0, cuboid.faces().get(0).faceId());
        assertEquals(16.0f, cuboid.faces().get(0).u2(), TOLERANCE);
        assertEquals(90, cuboid.faces().get(1).rotation());
    }

    @Test
    void readsAGroupBoneAndWhatHangsFromIt() {
        RawModel model = StrEntityReader.read(
                StrEntityFixtures.singleCuboid(400), "box.strentity");
        RawGroupBone bone = model.groupBones().get(0);

        assertEquals("root", bone.name());
        assertEquals(-1, bone.parentIndex(), "a root bone has no parent");
        assertEquals(1, bone.elements().size());
        assertEquals(RawModel.ELEMENT_CUBOID, bone.elements().get(0).type());
        assertEquals(0, bone.elements().get(0).index());
    }

    @Test
    void readsMeshFacesWithPerCornerUvs() {
        RawModel model = StrEntityReader.read(
                StrEntityFixtures.skinnedQuad(400), "rig.strentity");
        RawMesh mesh = model.meshes().get(0);

        assertEquals(4, mesh.vertexCount());
        assertTrue(mesh.smooth(), "the fixture authors this mesh smooth-shaded");

        RawFace face = mesh.faces().get(0);
        assertEquals(4, face.cornerCount(), "a quad, not triangulated by the reader");
        assertArrayEquals(new int[] {0, 1, 2, 3}, face.vertexIndices());

        /*
         * UVs stay in texture pixels here. Normalising them needs the texture's
         * dimensions, which is the baker's job and a decision this layer does not make.
         */
        assertEquals(16.0f, face.uvs()[2], TOLERANCE);
    }

    @Test
    void readsPerVertexInfluencesAsAuthored() {
        RawModel model = StrEntityReader.read(
                StrEntityFixtures.skinnedQuad(400), "rig.strentity");
        RawMesh mesh = model.meshes().get(0);

        assertTrue(mesh.isSkinned());
        assertEquals(0, mesh.armatureIndex());
        assertEquals(mesh.vertexCount(), mesh.skin().size(),
                "one influence list per vertex, parallel to the positions");

        /* Vertex 2 is the one the fixture splits evenly across both bones. */
        List<RawInfluence> shared = mesh.skin().get(2);
        assertEquals(2, shared.size());
        assertEquals(0, shared.get(0).boneIndex());
        assertEquals(0.5f, shared.get(0).weight(), TOLERANCE);
        assertEquals(1, shared.get(1).boneIndex());

        for (List<RawInfluence> perVertex : mesh.skin()) {
            float total = 0.0f;
            for (RawInfluence influence : perVertex) {
                total += influence.weight();
            }
            assertEquals(1.0f, total, TOLERANCE, "the exporter normalises weights");
            assertTrue(perVertex.size() <= 4, "the exporter caps influences at four");
        }
    }

    @Test
    void anArmatureSaysWhetherTheSolverDrivesItFromVersion511() {
        List<RawArmature> armatures = StrEntityReader.read(
                StrEntityFixtures.taggedArmatures(), "rig.strentity").armatures();

        assertFalse(armatures.get(0).physics(),
                "a neck bends because the animation bends it");
        assertTrue(armatures.get(1).physics(),
                "a tail swings because the solver swings it");

        assertEquals("tail", armatures.get(1).bones().get(0).name(),
                "an armature that is tagged does not have to be named for it");
    }

    @Test
    void aFileOlderThanTheArmatureFlagTakesItFromTheBoneThatCarriedIt() {
        /*
         * Bit 1 of a bone's flags meant "simulated" for five versions, and those files
         * are in the wild. A ph_ chain was always a whole armature, so one bone carrying
         * the bit simulates the armature - reading it as animation-driven would leave
         * every hair and tail rig exported so far being fought over by two systems.
         */
        RawArmature armature = StrEntityReader.read(
                StrEntityFixtures.skinnedQuad(510), "old.strentity").armatures().get(0);

        assertTrue(armature.physics());
    }

    @Test
    void readsArmatureBonesInPreOrderWithTheirOwnFlags() {
        RawModel model = StrEntityReader.read(
                StrEntityFixtures.skinnedQuad(400), "rig.strentity");
        List<RawBone> bones = model.armatures().get(0).bones();

        assertEquals(2, bones.size());
        assertEquals("ph_hair_root", bones.get(0).name());
        assertEquals(-1, bones.get(0).parentIndex());
        assertFalse(bones.get(0).hidden());

        assertEquals(0, bones.get(1).parentIndex(), "parents come before children");
        assertTrue(bones.get(1).hidden(), "flag bit 0");
        assertEquals(15.0f, bones.get(1).rotation().getX(), TOLERANCE);
    }

    @Test
    void unskinnedMeshesReportNoArmature() {
        RawModel model = StrEntityReader.read(
                StrEntityFixtures.singleCuboid(400), "box.strentity");
        assertTrue(model.meshes().isEmpty(), "this fixture is cuboids only");
    }

    // ===============================================================
    // Containers
    // ===============================================================

    @Test
    void readsTheLegacyJsonEnvelopeIdenticallyToRawBinary() {
        byte[] raw = StrEntityFixtures.singleCuboid(400);
        RawModel fromRaw = StrEntityReader.read(raw, "raw.strentity");
        RawModel fromEnvelope = StrEntityReader.read(
                StrEntityFixtures.legacyEnvelope(raw), "legacy.strentity");

        assertEquals(fromRaw.version(), fromEnvelope.version());
        assertEquals(fromRaw.modelId(), fromEnvelope.modelId());
        assertEquals(fromRaw.skinId(), fromEnvelope.skinId());
        assertEquals(fromRaw.cuboids().size(), fromEnvelope.cuboids().size());
        assertEquals(fromRaw.cuboids().get(0).name(), fromEnvelope.cuboids().get(0).name());
    }

    // ===============================================================
    // What it refuses
    // ===============================================================

    @Test
    void refusesAFileThatIsNotAModel() {
        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrEntityReader.read(
                        "<html>not a model</html>".getBytes(StandardCharsets.UTF_8),
                        "page.strentity"));
        assertTrue(thrown.getMessage().contains("page.strentity"),
                "the message must name the file: " + thrown.getMessage());
    }

    @Test
    void refusesAnEmptyFile() {
        assertThrows(EntityModelFormatException.class,
                () -> StrEntityReader.read(new byte[0], "empty.strentity"));
    }

    @Test
    void refusesATruncatedFile() {
        byte[] full = StrEntityFixtures.singleCuboid(400);
        byte[] truncated = Arrays.copyOf(full, full.length - 12);

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrEntityReader.read(truncated, "cut.strentity"));
        assertTrue(thrown.getMessage().contains("cut.strentity"), thrown.getMessage());
    }

    @Test
    void refusesAVersionNewerThanItUnderstands() {
        byte[] future = new StrEntityFixtures.Model(900).modelId("strata:future").build();

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrEntityReader.read(future, "future.strentity"));
        assertTrue(thrown.getMessage().contains("900"),
                "the message must name the version it found: " + thrown.getMessage());
    }

    @Test
    void refusesAVersionOlderThanItCanRead() {
        /*
         * A capability the reader did not have until asset formats were declared. It
         * only ever checked the upper bound, so a file from before the format had a
         * string table passed the version test and failed later, deep in the parse,
         * with a message about running out of bytes.
         */
        byte[] ancient = new StrEntityFixtures.Model(100).modelId("strata:ancient").build();

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrEntityReader.read(ancient, "ancient.strentity"));

        assertTrue(thrown.getMessage().contains("100"),
                "names the version it found: " + thrown.getMessage());
        assertTrue(thrown.getMessage().contains("ancient.strentity"),
                "and the file: " + thrown.getMessage());
        assertTrue(thrown.getMessage().contains("Re-export"),
                "and tells somebody something they can act on: " + thrown.getMessage());
    }

    @Test
    void aVersionRefusalTellsSomebodyToReExportRatherThanToSaveForward() {
        /*
         * The remedy follows the format's scope. You cannot open a .strentity in an
         * older engine and save it forward; that advice belongs to world data, and
         * offering it here would send somebody looking for a menu that does not exist.
         */
        byte[] future = new StrEntityFixtures.Model(900).modelId("strata:future").build();

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrEntityReader.read(future, "future.strentity"));

        assertTrue(thrown.getMessage().contains("re-export"), thrown.getMessage());
        assertFalse(thrown.getMessage().contains("save it forward"), thrown.getMessage());
    }

    @Test
    void refusesAnEnvelopeWithNoPayload() {
        assertThrows(EntityModelFormatException.class, () -> StrEntityReader.read(
                "{\"strentity_version\":\"4.0\"}".getBytes(StandardCharsets.UTF_8),
                "hollow.strentity"));
    }

    /**
     * A corrupt length field is the one input that turns a parse into an
     * out-of-memory kill rather than an error, so it is checked against the bytes
     * that actually remain rather than trusted.
     */
    @Test
    void refusesAnImplausibleCountRatherThanAllocatingForIt() {
        byte[] model = StrEntityFixtures.singleCuboid(400);

        /* Byte 8 is the string count: claim sixty thousand strings in a 200-byte file. */
        model[8] = (byte) 0xFF;
        model[9] = (byte) 0xEF;

        assertThrows(EntityModelFormatException.class,
                () -> StrEntityReader.read(model, "corrupt.strentity"));
    }
}
