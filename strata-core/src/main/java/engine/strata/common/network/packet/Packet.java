package engine.strata.common.network.packet;

import engine.strata.common.network.context.PacketContext;
// ===============================================================
// Packet
// ===============================================================

/**
 * One message on a connection.
 *
 * <p>A packet is a value and nothing else: it knows no connection, no transport and no
 * thread, and holds no reference to the world. What it is on the wire and what happens
 * when it arrives both live on its {@link PacketSpec}, which is why this can stay a
 * record.
 *
 * @param <C> the context this packet is handled through, fixed by its direction: a
 *            serverbound packet can only ever reach a server's.
 */
public interface Packet<C extends PacketContext> {

    /** @return what this packet was declared and registered as. */
    PacketSpec<?, ?> spec();
}
