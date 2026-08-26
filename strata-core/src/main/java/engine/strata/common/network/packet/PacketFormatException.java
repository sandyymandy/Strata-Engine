package engine.strata.common.network.packet;

// ===============================================================
// PacketFormatException
// ===============================================================

/**
 * Thrown when a frame cannot be trusted: an id this build does not have, a packet
 * arriving in the wrong direction or the wrong state, a frame larger than the codec
 * accepts, or bytes that do not decode.
 *
 * <p>Every one of these means the far end is either a different build or not playing
 * fair, and neither is recoverable by guessing. The connection is dropped rather than
 * the frame skipped: a stream that has produced one frame this side cannot understand
 * is not a stream to keep reading.
 */
public final class PacketFormatException extends RuntimeException {

    public PacketFormatException(String message) {
        super(message);
    }

    public PacketFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
