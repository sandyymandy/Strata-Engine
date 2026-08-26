package engine.strata.common.testsupport;

import engine.strata.common.network.context.ChatSink;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.context.LodSink;
import engine.strata.common.network.context.RemotePlayers;
import engine.strata.common.network.context.WorldSink;
import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// ===============================================================
// RecordingClientContext
// ===============================================================

/**
 * A client context that applies nothing and remembers everything.
 *
 * <p>The counterpart to {@link RecordingServerContext}, and shared for the same reason:
 * the listener interface these replaced had a method per packet, so every double grew one
 * every time any packet was added anywhere.
 *
 * <p>No world, so a packet whose handler mirrors terrain is not usable here. That is not a
 * gap: what the transport and connection tests ask is whether a frame crossed, in what
 * order, and on which thread, and the packets that answer through a capability say all
 * three.
 */
public final class RecordingClientContext
        implements ClientContext, RemotePlayers, LodSink, ChatSink {

    public final List<PlayerPositionCBPacket> positions = new CopyOnWriteArrayList<>();
    public final List<LoginSuccessCBPacket> logins = new CopyOnWriteArrayList<>();
    public final List<String> refusals = new CopyOnWriteArrayList<>();
    public final List<String> chatLines = new CopyOnWriteArrayList<>();
    public final List<String> systemLines = new CopyOnWriteArrayList<>();

    /** {@code entityId, x, y, z, yaw, pitch} per spawn, in arrival order. */
    public final List<double[]> spawns = new CopyOnWriteArrayList<>();
    public final List<double[]> moves = new CopyOnWriteArrayList<>();
    public final List<Integer> removals = new CopyOnWriteArrayList<>();

    /** {@code level, x, y, z} per coarse section, empty or not. */
    public final List<int[]> sections = new CopyOnWriteArrayList<>();

    /** One entry per arrival whatever it was, for counting and ordering. */
    public final List<String> arrivals = new CopyOnWriteArrayList<>();

    /** The thread each arrival was handled on. */
    public final List<String> deliveredOn = new CopyOnWriteArrayList<>();

    private void arrived(String what) {
        arrivals.add(what);
        deliveredOn.add(Thread.currentThread().getName());
    }

    @Override
    public WorldSink world() {
        return null;
    }

    @Override
    public LodSink lod() {
        return this;
    }

    @Override
    public ChatSink chat() {
        return this;
    }

    @Override
    public void said(String sender, String text) {
        chatLines.add(sender + ": " + text);
        arrived("chat");
    }

    @Override
    public void system(String text) {
        systemLines.add(text);
        arrived("system");
    }

    @Override
    public RemotePlayers players() {
        return this;
    }

    @Override
    public void correctLocalPlayer(PlayerPositionCBPacket packet) {
        positions.add(packet);
        arrived("position");
    }

    @Override
    public void joined(LoginSuccessCBPacket packet) {
        logins.add(packet);
        arrived("login");
    }

    @Override
    public void refused(String reason) {
        refusals.add(reason);
        arrived("refused");
    }

    @Override
    public void spawn(int entityId, double x, double y, double z, float yaw, float pitch) {
        spawns.add(new double[] {entityId, x, y, z, yaw, pitch});
        arrived("spawn");
    }

    @Override
    public void move(int entityId, double x, double y, double z, float yaw, float pitch,
                     boolean onGround) {
        moves.add(new double[] {entityId, x, y, z, yaw, pitch});
        arrived("move");
    }

    @Override
    public void remove(int entityId) {
        removals.add(entityId);
        arrived("remove");
    }

    @Override
    public void acceptSection(int level, int x, int y, int z, short[] voxels) {
        sections.add(new int[] {level, x, y, z});
        arrived("section");
    }

    @Override
    public void acceptEmptySection(int level, int x, int y, int z) {
        sections.add(new int[] {level, x, y, z});
        arrived("emptySection");
    }
}
