package engine.strata.common.asset;

import engine.strata.api.content.Content;
import engine.strata.api.registry.Identifier;
import engine.strata.common.resource.CoreResourceBootstrap;
import engine.strata.common.world.block.FaceMaterial;
import engine.strata.common.world.block.model.BlockModel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Asking what the data declares, rather than asking for a file by name.
 *
 * <p>This is the half of the data-driven work that no amount of tidying the readers would
 * have produced. The engine could always load {@code strata:materials/blocks/stone}; it
 * could not say that file existed, because a classloader answers "give me this" and never
 * "what do you have". A material nobody had named in Java was invisible.
 */
final class ContentIndexTest {

    @BeforeAll
    static void installTheResourceSystem() {
        CoreResourceBootstrap.install();
        CoreContent.register();
        Content.clear();
    }

    @Test
    void everyKindTheEngineReadsFromDataIsDeclaredInOnePlace() {
        assertEquals(4, Content.types().size(),
                "materials, block models, blockstates and animation graphs");
    }

    @Test
    void whatTheDataDeclaresCanBeListedWithoutReadingIt() {
        Set<Identifier> materials = Content.ids(CoreContent.MATERIALS);

        assertTrue(materials.contains(Identifier.of("strata:materials/blocks/stone")),
                "the engine ships this material and could not previously say so: " + materials);
        assertTrue(materials.contains(Identifier.of("stratatest:materials/blocks/versioned")),
                "a test fixture nothing in Java names must still be listed");
    }

    @Test
    void aListingReachesTheEnginesOwnAssetsAndNotOnlyMountedPacks() {
        /*
         * Nothing is mounted in a test, exactly as nothing is mounted in a fresh
         * development boot. The engine's own assets are a pack of their own, consulted
         * last, which is what makes them listable at all.
         */
        assertFalse(Content.ids(CoreContent.BLOCK_MODELS).isEmpty(),
                "the shipped block models were not found");
        assertTrue(Content.ids(CoreContent.BLOCK_MODELS)
                        .contains(Identifier.of("strata:stone")),
                "a listing must name entries, not files: strata:stone, not models/blocks/stone.json");
    }

    @Test
    void anEntryIsReadOnceAndRemembered() {
        Identifier id = Identifier.of("strata:materials/blocks/grass");

        Map<String, FaceMaterial> first = Content.get(CoreContent.MATERIALS, id).orElseThrow();
        Map<String, FaceMaterial> again = Content.get(CoreContent.MATERIALS, id).orElseThrow();

        assertEquals(3, first.size(), "grass has a top, a side and a bottom");
        assertSame(first, again, "a second ask re-read the file");
    }

    @Test
    void everythingOfAKindCanBeRead() {
        Map<Identifier, BlockModel> models = Content.entries(CoreContent.BLOCK_MODELS);

        assertTrue(models.size() >= 16,
                "the engine ships sixteen block models; found " + models.size());
        assertTrue(models.containsKey(Identifier.of("strata:stone")));
    }

    @Test
    void anEntryNothingDeclaresIsEmptyRatherThanAFailure() {
        assertTrue(Content.get(CoreContent.MATERIALS,
                Identifier.of("strata:materials/blocks/nothing")).isEmpty());
    }

    @Test
    void anUnreadableFileIsReportedAndSkipped() {
        /*
         * The standing rule for assets: one bad file costs itself. The engine says so
         * once, through the report, rather than each reader inventing its own words for
         * it or the session ending over a material.
         */
        Content.clear();
        assertTrue(Content.get(CoreContent.BLOCK_MODELS,
                Identifier.of("stratatest:from_the_future")).isEmpty());

        assertTrue(Content.failures().stream()
                        .anyMatch(failure -> failure.contains("from_the_future")),
                "the failure was not reported: " + Content.failures());
    }
}
