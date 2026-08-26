package engine.strata.common.network.transport;

import engine.strata.common.network.transport.NetworkLatency;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// NetworkLatencyTest
// ===============================================================

final class NetworkLatencyTest {

    @Test
    void noneIsNone() {
        assertTrue(NetworkLatency.NONE.isNone());
    }

    @Test
    void anythingWithBaseOrJitterIsNotNone() {
        assertFalse(new NetworkLatency(1, 0).isNone());
        assertFalse(new NetworkLatency(0, 1).isNone());
    }

    @Test
    void aNegativeBaseIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new NetworkLatency(-1, 0));
    }

    @Test
    void aNegativeJitterIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new NetworkLatency(0, -1));
    }

    @Test
    void zeroJitterSamplesExactlyTheBase() {
        NetworkLatency latency = new NetworkLatency(75, 0);
        for (int i = 0; i < 20; i++) {
            assertEquals(75, latency.sample());
        }
    }

    @Test
    void jitterSamplesWithinItsRange() {
        NetworkLatency latency = new NetworkLatency(50, 30);
        for (int i = 0; i < 200; i++) {
            long sampled = latency.sample();
            assertTrue(sampled >= 50 && sampled <= 80,
                    "sampled " + sampled + ", expected [50, 80]");
        }
    }
}
