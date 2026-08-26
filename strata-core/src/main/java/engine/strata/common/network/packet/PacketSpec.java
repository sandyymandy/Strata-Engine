package engine.strata.common.network.packet;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.context.PacketContext;
import engine.strata.common.network.context.ServerContext;

// ===============================================================
// PacketSpec
// ===============================================================

/**
 * Everything a packet is, declared in the packet's own file: what it is called, where it
 * may travel, how it is written, and what it does on arrival.
 *
 * <p>{@link PacketRegistry#register} takes one of these and needs nothing else, so adding
 * a packet is a new file and one registration line. Nothing else in the tree has to learn
 * about it &mdash; which was the whole cost of the interface-per-side system this replaced,
 * where a new packet meant editing a listener, its implementors, and their test doubles.
 *
 * <p>The {@link #identifier()} is what a packet <em>is</em>; the {@link #wireId()} is only
 * how it is written down, and is assigned to the whole table at once when it freezes.
 * Nothing may read a wire id before then, because until the last packet has registered the
 * answer is not yet decided.
 *
 * @param <P> the packet type.
 * @param <C> the context its handler acts through, fixed by the direction it travels.
 */
public final class PacketSpec<P extends Packet<?>, C extends PacketContext> {

    /** Unassigned, until the frozen table hands out ids in identifier order. */
    private static final int NO_WIRE_ID = -1;

    private final Identifier identifier;
    private final PacketFlow flow;
    private final ConnectionState state;
    private final DataCodec<P> codec;
    private final PacketHandler<P, C> handler;

    private int wireId = NO_WIRE_ID;

    private PacketSpec(Identifier identifier, PacketFlow flow, ConnectionState state,
                       DataCodec<P> codec, PacketHandler<P, C> handler) {
        this.identifier = identifier;
        this.flow = flow;
        this.state = state;
        this.codec = codec;
        this.handler = handler;
    }

    // ===============================================================
    // Declaring
    // ===============================================================

    /** A packet a client sends and a server acts on. */
    public static <P extends Packet<?>> Unhandled<P, ServerContext> serverbound(
            Identifier identifier, ConnectionState state, DataCodec<P> codec) {
        return new Unhandled<>(identifier, PacketFlow.SERVER_BOUND, state, codec);
    }

    /** A packet a server sends and a client applies. */
    public static <P extends Packet<?>> Unhandled<P, ClientContext> clientbound(
            Identifier identifier, ConnectionState state, DataCodec<P> codec) {
        return new Unhandled<>(identifier, PacketFlow.CLIENT_BOUND, state, codec);
    }

    /**
     * A declaration still missing its handler.
     *
     * <p>Split from the spec so that a packet without one cannot be built, let alone
     * registered: the old arrangement could register a packet nothing handled and say
     * nothing about it until one arrived.
     */
    public static final class Unhandled<P extends Packet<?>, C extends PacketContext> {

        private final Identifier identifier;
        private final PacketFlow flow;
        private final ConnectionState state;
        private final DataCodec<P> codec;

        private Unhandled(Identifier identifier, PacketFlow flow, ConnectionState state,
                          DataCodec<P> codec) {
            this.identifier = identifier;
            this.flow = flow;
            this.state = state;
            this.codec = codec;
        }

        public PacketSpec<P, C> handler(PacketHandler<P, C> handler) {
            if (handler == null) {
                throw new IllegalArgumentException(
                        identifier + " needs a handler");
            }
            return new PacketSpec<>(identifier, flow, state, codec, handler);
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the registry key, which is what this packet is regardless of build. */
    public Identifier identifier() {
        return identifier;
    }

    /**
     * @return the varint written on the wire.
     * @throws IllegalStateException before the table is frozen, when no id exists yet.
     */
    public int wireId() {
        if (wireId == NO_WIRE_ID) {
            throw new IllegalStateException(
                    identifier
                            + " has no wire id yet; the packet table has not been frozen");
        }
        return wireId;
    }

    void assignWireId(int wireId) {
        this.wireId = wireId;
    }

    public PacketFlow flow() {
        return flow;
    }

    public ConnectionState state() {
        return state;
    }

    public DataCodec<P> codec() {
        return codec;
    }

    public PacketHandler<P, C> handler() {
        return handler;
    }

    @Override
    public String toString() {
        return identifier + (wireId == NO_WIRE_ID ? "" : "#" + wireId);
    }
}
