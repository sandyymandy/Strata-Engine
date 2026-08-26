package engine.strata.client.network;

import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.registries.EntityRegistry;
import engine.strata.common.testsupport.TestRegistries;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.ClientWorld;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

// ===============================================================
// ClientPredictionTest
// ===============================================================

/**
 * Covers what reconciliation does with an arriving answer.
 *
 * <p>Nothing here predicts: no chunk has arrived in a bare mirror, so prediction is
 * held and every answer takes the applied-outright path. That is the path the tests
 * below are about &mdash; it is the one a repeated sequence was wrongly falling into.
 */
final class ClientPredictionTest {

    @BeforeAll
    static void installRegistries() {
        TestRegistries.install();
    }

    // ===============================================================
    // An answer already dealt with
    // ===============================================================

    @Test
    void aRepeatedSequenceDoesNotMoveThePlayerAgain() {
        Fixture fixture = new Fixture();

        fixture.answer(10, 100, 64, 100);
        fixture.answer(10, 999, 999, 999);

        fixture.assertAt(100, 64, 100,
                "the server publishes a position every tick, so a tick that consumed "
                        + "no new input repeats its sequence; acting on the repeat "
                        + "yanks a correctly predicted player back an answer");
    }

    @Test
    void anAnswerOvertakenByANewerOneIsStale() {
        Fixture fixture = new Fixture();

        fixture.answer(10, 100, 64, 100);
        fixture.answer(9, 999, 999, 999);

        fixture.assertAt(100, 64, 100,
                "a jittering link delivers out of order, and an answer older than one "
                        + "already acted on has nothing to say");
    }

    @Test
    void aNewerSequenceIsActedOn() {
        Fixture fixture = new Fixture();

        fixture.answer(10, 100, 64, 100);
        fixture.answer(11, 7, 8, 9);

        fixture.assertAt(7, 8, 9, "a sequence past the last one settled is news");
    }

    @Test
    void theVeryFirstAnswerIsNews() {
        Fixture fixture = new Fixture();

        /* The server's sequence is 0 until it has applied an input. */
        fixture.answer(0, 1, 2, 3);

        fixture.assertAt(1, 2, 3,
                "a client is placed at a guess and told where it really is; the first "
                        + "answer is the one that fixes it");
    }

    @Test
    void aRepeatedSequenceIsStillIgnoredAtZero() {
        Fixture fixture = new Fixture();

        fixture.answer(0, 1, 2, 3);
        fixture.answer(0, 50, 50, 50);

        fixture.assertAt(1, 2, 3,
                "boot is where repeats are most common, since the server has no input "
                        + "to consume until the first one crosses");
    }

    // ===============================================================
    // The acknowledgement that rides along
    // ===============================================================

    @Test
    void anActedOnAnswerRecordsHowFarTheServerHasGot() {
        Fixture fixture = new Fixture();

        fixture.answer(42, 0, 0, 0);

        assertEquals(42, fixture.player.acknowledgedSequence());
    }

    @Test
    void nothingIsCorrectedWhenNothingWasPredicted() {
        Fixture fixture = new Fixture();

        fixture.answer(1, 0, 0, 0);
        fixture.answer(2, 500, 500, 500);

        assertEquals(0, fixture.prediction.corrections(),
                "being told outright is not a correction; there was no prediction to "
                        + "correct, and counting it would hide the ones that matter");
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** A mirror, a local player in it, and prediction over the pair. */
    private static final class Fixture {

        private final ClientWorld world = new ClientWorld("test", 1L);
        private final ClientPlayerEntity player =
                new ClientPlayerEntity(EntityRegistry.PLAYER, world);
        private final ClientPrediction prediction;

        private Fixture() {
            world.addEntity(player);
            world.setPredictedPlayer(player);
            this.prediction = new ClientPrediction(player, world);
        }

        private void answer(int sequence, double x, double y, double z) {
            prediction.onServerPosition(new PlayerPositionCBPacket(
                    x, y, z, 0f, 0f, 0, 0, 0, true, sequence, 0L));
        }

        /**
         * Asserts the player's position component-wise.
         *
         * <p>{@link Vec3d} does not define equality, so comparing two of them compares
         * identity and passes nothing useful.
         */
        private void assertAt(double x, double y, double z, String because) {
            Vec3d at = player.getPosition();
            assertEquals(x, at.getX(), because);
            assertEquals(y, at.getY(), because);
            assertEquals(z, at.getZ(), because);
        }
    }
}
