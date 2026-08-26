package engine.strata.common.world.block.model;

import engine.strata.api.registry.Identifier;
import engine.strata.api.content.Content;
import engine.strata.common.resource.CoreResourceBootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Reading {@code .strprop} through the shared schema rather than field by field.
 *
 * <p>The version key is the interesting part. Every other authored format has always
 * written {@code format_version}; this one alone wrote {@code strata_format_version}, so
 * the shared reader had exactly one format to make an exception for. The toolkit writes
 * the standard spelling now, and the old one is still read, because files carrying it
 * exist and re-exporting them is not something an engine gets to demand.
 */
final class BlockModelSchemaTest {

    @BeforeAll
    static void installTheResourceSystem() {
        /*
         * Content reads through the resource manager, and the manager is what reaches the
         * engine's own assets on the classpath. Installing it here is the same call the
         * base plugin makes at pre-launch, so the test reads files the way the game does
         * rather than through a path that only exists in tests.
         */
        CoreResourceBootstrap.install();
        Content.clear();
    }

    private static BlockModel load(String name) {
        return new BlockModelLoader().loadModel(Identifier.of("stratatest:" + name));
    }

    @Test
    void aModelWithTheStandardVersionKeyLoads() {
        assertEquals(1, load("standard_version_key").getElements().size());
    }

    @Test
    void aModelWithTheOldVersionKeyStillLoads() {
        assertEquals(1, load("legacy_version_key").getElements().size(),
                "files already exported carry strata_format_version and must keep working");
    }

    @Test
    void aModelFromANewerToolkitIsNotParsedAsThoughItWereCurrent() {
        /*
         * A refusal shows up as the missing-texture model rather than as a throw: one
         * unreadable block model costs that block its appearance, not the session. The
         * file declares a material, so drawing the missing texture is proof the file was
         * refused rather than read.
         */
        BlockModel.FaceData face = load("from_the_future").getElements().getFirst()
                .getFaces().get(BlockModel.Face.UP);

        assertEquals(Identifier.ofEngine("textures/blocks/missing"),
                face.getMaterial().albedo(),
                "a model this build cannot read must not be read as though it were current");
    }

    @Test
    void decimalsAndWholeNumbersBothSurviveTheTripThroughAContainer() {
        /*
         * Geometry is authored with both - [0, 0, 0] and [32, 16.5, 32] in one file - and
         * a container holds one type per list, so this is the case that would break if a
         * numeric list were judged by its first element alone.
         */
        BlockModel.Element element = load("rotated").getElements().getFirst();

        assertEquals(0.0f, element.getFrom().x);
        assertEquals(16.5f, element.getTo().y);
        assertEquals(32.0f, element.getTo().x);
    }

    @Test
    void aFaceKeepsItsUvAndRotation() {
        BlockModel.FaceData face = load("rotated").getElements().getFirst()
                .getFaces().get(BlockModel.Face.UP);

        assertEquals(90, face.getRotation());
        assertFalse(face.getUv() == null, "the uv array was dropped");
        assertEquals(8.0f, face.getUv()[1]);
    }
}
