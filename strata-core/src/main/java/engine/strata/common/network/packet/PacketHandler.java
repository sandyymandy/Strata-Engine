package engine.strata.common.network.packet;

import engine.strata.common.network.Connection;
import engine.strata.common.network.context.PacketContext;
// ===============================================================
// PacketHandler
// ===============================================================

/**
 * What a packet does when it arrives.
 *
 * <p>Runs on the tick thread, from {@link Connection#tick}.
 *
 * @param <P> the packet being handled.
 * @param <C> the side's context.
 */
@FunctionalInterface
public interface PacketHandler<P, C extends PacketContext> {

    void handle(P packet, C context);
}
