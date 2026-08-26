package engine.strata.common.testsupport;

import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.network.context.ServerContext;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.world.ServerWorld;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// ===============================================================
// RecordingServerContext
// ===============================================================

/**
 * A server context that does nothing but remember what it was asked to do.
 *
 * <p>One shared double rather than one per test class. Three transport tests each carried
 * their own implementation of the listener interface this replaced, and each had to gain a
 * method every time any packet was added anywhere &mdash; which is most of what the
 * capability context exists to stop.
 *
 * <p>No world and no player, so a packet whose handler needs either is a no-op here. That
 * suits what these tests ask: whether a frame crossed, in what order, and on which thread.
 */
public final class RecordingServerContext implements ServerContext {

    public final List<PlayerInputSBPacket> inputs = new CopyOnWriteArrayList<>();
    public final List<int[]> lodRequests = new CopyOnWriteArrayList<>();
    public final List<int[]> logins = new CopyOnWriteArrayList<>();
    public final List<String> disconnects = new CopyOnWriteArrayList<>();
    public final List<String> said = new CopyOnWriteArrayList<>();

    /** The thread each arrival was handled on, which is the invariant the pumps promise. */
    public final List<String> handledOn = new CopyOnWriteArrayList<>();

    @Override
    public ServerWorld world() {
        return null;
    }

    @Override
    public PlayerEntity player() {
        return null;
    }

    @Override
    public void queueInput(PlayerInputSBPacket input) {
        inputs.add(input);
        handledOn.add(Thread.currentThread().getName());
    }

    @Override
    public void requestLodSection(int level, int x, int y, int z) {
        lodRequests.add(new int[] {level, x, y, z});
        handledOn.add(Thread.currentThread().getName());
    }

    @Override
    public void acceptLogin(int viewDistanceChunks, boolean lodAligned) {
        logins.add(new int[] {viewDistanceChunks, lodAligned ? 1 : 0});
        handledOn.add(Thread.currentThread().getName());
    }

    @Override
    public void say(String line) {
        said.add(line);
        handledOn.add(Thread.currentThread().getName());
    }

    @Override
    public void disconnect(String reason) {
        disconnects.add(reason);
    }
}
