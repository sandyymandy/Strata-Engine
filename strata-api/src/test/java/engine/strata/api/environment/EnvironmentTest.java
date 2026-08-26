package engine.strata.api.environment;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// EnvironmentTest
// ===============================================================

/**
 * Covers the two "which side am I on" questions and, more importantly, that they stay
 * separate.
 *
 * <p>The singleplayer case is the one worth pinning: a client process hosting an
 * integrated server is simultaneously a client environment and an authoritative
 * server, and any design that cannot express that will produce a build which fails to
 * save singleplayer worlds.
 */
final class EnvironmentTest {

    @AfterEach
    void clearEnvironment() {
        Environment.resetForTesting();
    }

    // ===============================================================
    // Environment
    // ===============================================================

    @Test
    void theEnvironmentIsSettledOnceAndThenReadable() {
        assertFalse(Environment.isInstalled());

        Environment.install(Environment.CLIENT);

        assertTrue(Environment.isInstalled());
        assertEquals(Environment.CLIENT, Environment.current());
        assertTrue(Environment.isClient());
        assertFalse(Environment.isServer());
    }

    @Test
    void askingBeforeItIsSettledFailsRatherThanGuessing() {
        /*
         * A default would be silently wrong on one of the two configurations, and the
         * wrong one is the headless server nobody is watching.
         */
        assertThrows(IllegalStateException.class, Environment::current);
        assertThrows(IllegalStateException.class, Environment::isClient);
    }

    @Test
    void installingTheSameEnvironmentTwiceIsHarmless() {
        Environment.install(Environment.SERVER);
        Environment.install(Environment.SERVER);

        assertEquals(Environment.SERVER, Environment.current());
    }

    @Test
    void changingTheEnvironmentIsRefused() {
        /* Code has already branched on the first answer by the time this could happen. */
        Environment.install(Environment.CLIENT);

        assertThrows(IllegalStateException.class,
                () -> Environment.install(Environment.SERVER));
    }

    @Test
    void onlyAClientProcessCanRender() {
        assertTrue(Environment.CLIENT.hasRenderer());
        assertFalse(Environment.SERVER.hasRenderer());
    }

    // ===============================================================
    // Server Kind
    // ===============================================================

    @Test
    void anIntegratedServerLivesInsideAClient() {
        assertTrue(ServerType.INTEGRATED.sharesProcessWithClient());
        assertEquals(Environment.CLIENT, ServerType.INTEGRATED.environment());

        assertFalse(ServerType.DEDICATED.sharesProcessWithClient());
        assertEquals(Environment.SERVER, ServerType.DEDICATED.environment());
    }

    @Test
    void stoppingADedicatedServerEndsItsProcessButAnIntegratedOneDoesNot() {
        assertTrue(ServerType.DEDICATED.ownsProcessLifetime());
        assertFalse(ServerType.INTEGRATED.ownsProcessLifetime(),
                "stopping an integrated server returns the player to a menu");
    }

    @Test
    void onlyAnIntegratedServerPausesWhenNobodyIsPlaying() {
        assertTrue(ServerType.INTEGRATED.pausesWhenEmpty(),
                "the one player opened a menu and expects the world to wait");
        assertFalse(ServerType.DEDICATED.pausesWhenEmpty(),
                "furnaces and crops keep running with nobody connected");
    }

    // ===============================================================
    // The Two Questions Stay Separate
    // ===============================================================

    @Test
    void singleplayerIsAClientProcessHostingAnAuthoritativeServer() {
        /*
         * The configuration that breaks any design conflating the two questions. The
         * environment says CLIENT, and the server hosted inside it is fully
         * authoritative — so a save path gated on "am I a client process" would stop
         * singleplayer saving anything at all.
         */
        Environment.install(Environment.CLIENT);

        ServerType hosted = ServerType.INTEGRATED;

        assertTrue(Environment.isClient(), "the process renders");
        assertEquals(Environment.current(), hosted.environment(),
                "and hosts a real server at the same time");
        assertTrue(hosted.sharesProcessWithClient());
    }
}
