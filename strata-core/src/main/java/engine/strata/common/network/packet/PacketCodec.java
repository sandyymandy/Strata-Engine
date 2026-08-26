package engine.strata.common.network.packet;

import engine.strata.api.data.DataCodec;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.VarInts;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

// ===============================================================
// PacketCodec
// ===============================================================

/**
 * Turns a packet into a frame and back.
 *
 * <p>A frame is a varint id followed by an encoded {@link DataContainer} holding the
 * packet's fields:
 *
 * <pre>
 * [varint packet id][container bytes]
 * </pre>
 *
 * <p>The container is doing the difficult half. A frame codec needs bounded lengths,
 * a decoder that refuses malformed input rather than trusting it, and an answer for
 * what happens when the two ends disagree about a shape &mdash; and the container has
 * all three already, including the migration chain, which are exactly the parts that
 * are tedious to get right and dangerous to get wrong in a second place.
 *
 * <p>The cost is honest: a container is key/value with string keys, so it is fatter
 * per packet than a hand-packed layout. That is the right trade for control packets,
 * which are small and change often, and the wrong one for the two that dominate the
 * byte count &mdash; chunk data and position &mdash; which carry a bytes field with
 * their own tight layout inside the container instead.
 */
public final class PacketCodec {

    /**
     * Largest frame accepted, in bytes.
     *
     * <p>Generous, because a chunk payload travels through here, and hard, because
     * the alternative is letting the far end name a size and allocating it. Rate and
     * volume limits are a separate concern and belong with the server.
     */
    public static final int MAX_FRAME_BYTES = 8 * 1024 * 1024;

    private PacketCodec() {
    }

    // ===============================================================
    // Encoding
    // ===============================================================

    /**
     * Encodes a packet into a frame.
     *
     * @param packet the packet to encode.
     * @return the frame bytes.
     */
    public static <P extends Packet<?>> byte[] encode(P packet) {
        if (packet == null) {
            throw new IllegalArgumentException(
                    "Cannot encode a null packet");
        }

        @SuppressWarnings("unchecked")
        PacketSpec<P, ?> type = (PacketSpec<P, ?>) packet.spec();

        DataContainer fields = DataContainer.create();
        type.codec().encode(packet, fields);
        byte[] payload = fields.encode();

        ByteArrayOutputStream bytes = new ByteArrayOutputStream(payload.length + 4);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            VarInts.write(out, type.wireId());
            out.write(payload);
        } catch (IOException e) {
            /* A ByteArrayOutputStream does not do I/O, so this cannot happen. */
            throw new UncheckedIOException("Encoding " + type + " failed", e);
        }

        byte[] frame = bytes.toByteArray();
        if (frame.length > MAX_FRAME_BYTES) {
            throw new PacketFormatException(
                    "Encoded " + type + " is " + frame.length
                            + " bytes, over the " + MAX_FRAME_BYTES + " byte frame limit");
        }
        return frame;
    }

    // ===============================================================
    // Decoding
    // ===============================================================

    /**
     * Decodes a frame that has arrived.
     *
     * @param frame the frame bytes.
     * @param state the state the receiving connection is in.
     * @param flow  the direction the receiving side accepts.
     * @return the decoded packet.
     * @throws PacketFormatException if the frame is oversized, truncated, carries an
     *                               id this build does not have, or carries a packet
     *                               that does not belong on this connection.
     */
    public static Packet<?> decode(byte[] frame, ConnectionState state, PacketFlow flow) {
        if (frame == null || frame.length == 0) {
            throw new PacketFormatException("Frame is empty");
        }
        if (frame.length > MAX_FRAME_BYTES) {
            throw new PacketFormatException(
                    "Frame is " + frame.length + " bytes, over the "
                            + MAX_FRAME_BYTES + " byte limit");
        }
        PacketRegistry.ensureLoaded();

        int wireId;
        byte[] payload;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(frame))) {
            wireId = VarInts.read(in);
            payload = in.readAllBytes();
        } catch (IOException e) {
            throw new PacketFormatException("Frame is truncated", e);
        }

        PacketSpec<?, ?> type = PacketRegistry.resolve(wireId, state, flow);
        DataContainer fields;
        try {
            fields = DataContainer.decode(payload);
        } catch (RuntimeException e) {
            throw new PacketFormatException("Payload of " + type + " did not decode", e);
        }

        DataCodec<?> codec = type.codec();
        Packet<?> packet;
        try {
            packet = (Packet<?>) codec.decode(fields);
        } catch (RuntimeException e) {
            throw new PacketFormatException("Fields of " + type + " did not read", e);
        }
        if (packet == null) {
            throw new PacketFormatException("Codec for " + type + " produced nothing");
        }
        return packet;
    }
}
