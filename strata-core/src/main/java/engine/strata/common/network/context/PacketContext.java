package engine.strata.common.network.context;

// ===============================================================
// PacketContext
// ===============================================================

/**
 * What a packet's handler is given to act through.
 *
 * <p>Carries nothing itself. Each side declares an interface of the things a handler on
 * that side may do, and supplies an implementation; a packet names only the interface,
 * which is what lets a handler live in the packet's own file without {@code common}
 * reaching into {@code client} or {@code server} to do it.
 *
 * <p>Deliberately capabilities rather than one method per packet. An interface with a
 * method per packet is the listener system this replaced, and its cost was that every
 * implementor paid for every packet.
 */
public interface PacketContext {
}
