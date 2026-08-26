package engine.strata.common.world.block.model;

import engine.strata.api.registry.Identifier;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.world.block.FaceMaterial;
import engine.strata.api.content.Content;
import engine.strata.common.resource.CoreResourceBootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The version gate on {@code .strmat}, which was the one authored format without one.
 *
 * <p>The interesting case is the middle one. A file from a newer toolkit used to be parsed
 * as though it were current, so whatever it had gained was silently dropped and the block
 * drew with whichever channels this build happened to recognise — a wrong texture rather
 * than an error. Skipping it is what turns that into something a log names.
 */
final class StrmatVersionTest {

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

    private static Map<String, FaceMaterial> load(String name) {
        return new StrmatLoader().load(Identifier.of("stratatest:materials/blocks/" + name));
    }

    @Test
    void aFileAtTheCurrentVersionLoads() {
        assertFalse(load("versioned").isEmpty(),
                "a .strmat stamped with the version this build writes must load");
    }

    @Test
    void aFileFromBeforeTheFieldExistedLoads() {
        /*
         * Every .strmat shipped with the engine predates the field, so a missing version is
         * current by definition. Refusing one would refuse files this build reads perfectly
         * — the same allowance .strskin and .strprop already make.
         */
        assertFalse(load("unversioned").isEmpty(),
                "a .strmat with no version field is current, not unreadable");
    }

    @Test
    void aFileFromANewerToolkitIsSkippedRatherThanMisread() {
        assertTrue(load("from_the_future").isEmpty(),
                "a .strmat this build cannot read must not be parsed as though it were current");
    }

    @Test
    void theEngineDeclaresWhatItWritesAsReadable() {
        assertEquals(1, AssetVersion.BLOCK_MATERIAL.oldestReadable(),
                "the format has exactly one revision so far");
        assertTrue(AssetVersion.BLOCK_MATERIAL.check(
                AssetVersion.BLOCK_MATERIAL.current()).isReadable());
    }
}
