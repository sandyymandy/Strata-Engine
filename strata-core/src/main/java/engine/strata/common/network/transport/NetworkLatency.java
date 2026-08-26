package engine.strata.common.network.transport;

import java.util.concurrent.ThreadLocalRandom;

// ===============================================================
// NetworkLatency
// ===============================================================

/**
 * A one-way delay applied before a frame reaches its peer.
 *
 * <p>{@link #NONE} is what every other transport user gets: sending stays synchronous
 * with the peer's pump, exactly as before this existed. A non-zero value exists for one
 * reason &mdash; prediction cannot be exercised over a link with nothing to correct for.
 * A loopback with {@link #NONE} answers a question in the tick it was asked, which is
 * not a condition a real connection ever meets.
 *
 * @param baseMs the minimum delay before a frame is handed to the peer.
 * @param jitterMs the width of the random amount added on top of {@code baseMs}; each
 *                 frame samples its own, so two frames sent back to back do not
 *                 necessarily arrive in that order. That is not a bug to test around:
 *                 it is the one thing about a real link a zero-jitter delay cannot
 *                 stand in for, which is why the protocol carries sequence numbers
 *                 rather than trusting arrival order.
 */
public record NetworkLatency(long baseMs, long jitterMs) {

    /** No delay: a frame is handed to the peer on the caller's thread, as before. */
    public static final NetworkLatency NONE = new NetworkLatency(0, 0);

    public NetworkLatency {
        if (baseMs < 0 || jitterMs < 0) {
            throw new IllegalArgumentException(
                    "delay cannot be negative");
        }
    }

    /** @return this frame's delay: {@code baseMs} plus a fresh amount up to {@code jitterMs}. */
    long sample() {
        return jitterMs == 0 ? baseMs : baseMs + ThreadLocalRandom.current().nextLong(jitterMs + 1);
    }

    boolean isNone() {
        return baseMs == 0 && jitterMs == 0;
    }
}
