package engine.strata.common.network.packet.serverbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.interaction.InteractionInput;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ServerContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// PlayerInputSBPacket
// ===============================================================

/**
 * What the player asked for on one tick: which way they are trying to move, which
 * modifiers are held, and where they are looking.
 *
 * <p>Deliberately not a position. The player entity reads the keyboard for itself
 * today, which cannot survive an authoritative server &mdash; so what crosses the
 * connection is the input, and the server runs the same movement code the client
 * does and decides where that puts them. A client that could send a position could
 * send any position.
 *
 * <p>{@link #sequence()} numbers each input so the server's answer can name the last
 * one it accounted for. Nothing reconciles yet; over a loopback there is no latency
 * to reconcile against. It is here because prediction is what the field is for, and
 * adding it later would mean a protocol change at the point where a protocol change
 * is most disruptive.
 *
 * @param forward  the forward axis, in {@code [-1, 1]}.
 * @param strafe   the strafe axis, in {@code [-1, 1]}.
 * @param vertical the vertical axis, in {@code [-1, 1]}, used while flying.
 * @param flags    the held modifiers, as {@link #FLAG_JUMP} and friends.
 * @param yaw      where the player is looking, in degrees.
 * @param pitch    where the player is looking, in degrees.
 * @param scroll   mouse-wheel steps since the last input, for the block picker.
 * @param sequence a number that increases by one per input sent.
 */
public record PlayerInputSBPacket(
        float forward, float strafe, float vertical,
        int flags, float yaw, float pitch, int scroll, int sequence)
        implements Packet<ServerContext> {

    /*
     * Movement flags are PlayerEntity's, not this packet's, so that the entity is
     * driven by intent whoever supplies it and the two definitions cannot drift.
     */

    /** Jump is held. */
    public static final int FLAG_JUMP = PlayerEntity.FLAG_JUMP;

    /** Crouch is held. */
    public static final int FLAG_CROUCH = PlayerEntity.FLAG_CROUCH;

    /** Sprint is held. */
    public static final int FLAG_SPRINT = PlayerEntity.FLAG_SPRINT;

    /** Free-fly was toggled this tick. */
    public static final int FLAG_TOGGLE_FLY = PlayerEntity.FLAG_TOGGLE_FLY;

    /** Cycle the morph forward. */
    public static final int FLAG_MORPH_NEXT = PlayerEntity.FLAG_MORPH_NEXT;

    /** Cycle the morph backward. */
    public static final int FLAG_MORPH_PREV = PlayerEntity.FLAG_MORPH_PREV;

    /** The grab action was pressed. */
    public static final int FLAG_GRAB = 1 << 6;

    /** The place action was pressed. */
    public static final int FLAG_PLACE = 1 << 7;

    /** The remove action was pressed. */
    public static final int FLAG_REMOVE = 1 << 8;

    /** The interact action was pressed. */
    public static final int FLAG_INTERACT = 1 << 9;

    /** The continuous-place key is held. */
    public static final int FLAG_HOLD_PLACE = 1 << 10;

    /**
     * Keys are one character because every input packet carries all of them, every
     * tick, per player. The container's own key strings are the dominant cost of a
     * packet this small.
     */
    public static final DataCodec<PlayerInputSBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putFloat("f", packet.forward())
                    .putFloat("s", packet.strafe())
                    .putFloat("v", packet.vertical())
                    .putInt("l", packet.flags())
                    .putFloat("y", packet.yaw())
                    .putFloat("p", packet.pitch())
                    .putInt("w", packet.scroll())
                    .putInt("n", packet.sequence()),
            source -> new PlayerInputSBPacket(
                    source.getFloat("f"), source.getFloat("s"), source.getFloat("v"),
                    source.getInt("l"), source.getFloat("y"), source.getFloat("p"),
                    source.getInt("w"), source.getInt("n")));

    /**
     * Queued, not applied. Arriving and being applied used to be the same thing, and that
     * is what made the two sides disagree: everything that had arrived by tick time was
     * collapsed into one application and one step, so a tick receiving two inputs dropped
     * the older and a tick receiving none repeated the last. The player takes them one at
     * a time, one step each, which is what a client predicting the same player replays
     * against.
     */
    public static final PacketSpec<PlayerInputSBPacket, ServerContext> SPEC = PacketSpec
            .serverbound(Identifier.ofEngine("player_input"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.queueInput(packet));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }

    /**
     * @param flag one of the {@code FLAG_} constants.
     * @return whether it is set.
     */
    public boolean has(int flag) {
        return (flags & flag) != 0;
    }

    /**
     * @return the interaction half of this input, as the interaction system takes it.
     */
    public InteractionInput interactions() {
        return new InteractionInput(
                has(FLAG_GRAB), has(FLAG_PLACE), has(FLAG_REMOVE),
                has(FLAG_INTERACT), has(FLAG_HOLD_PLACE), scroll);
    }
}
