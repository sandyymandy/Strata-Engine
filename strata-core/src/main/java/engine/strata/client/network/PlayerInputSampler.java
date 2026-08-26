package engine.strata.client.network;

import engine.strata.client.input.InputSystem;
import engine.strata.client.input.Keybinds;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;

// ===============================================================
// PlayerInputSampler
// ===============================================================

/**
 * Reads the keyboard once per tick and turns it into something that can be sent.
 *
 * <p>This is where the keybind layer stops. Below it the player is an entity moved by
 * intent, and above it there is a connection carrying that intent to whoever is
 * authoritative &mdash; which is the arrangement that lets the same player entity
 * exist on a server with no keyboard anywhere near it.
 *
 * <p>The edge-triggered reads happen exactly once per tick, here, because
 * {@code isJustPressedTick} is consumed by asking: sampling the same key twice in one
 * tick would report the second read as not pressed.
 */
public final class PlayerInputSampler {

    private int sequence;

    /**
     * Samples this tick's input.
     *
     * @param player the local player, for the look angles the camera has set.
     * @return the packet to send, and to apply locally.
     */
    public PlayerInputSBPacket sample(ClientPlayerEntity player) {
        float forward = 0;
        float strafe = 0;
        float vertical = 0;

        if (Keybinds.FORWARDS.isPressedTick()) forward -= 1;
        if (Keybinds.BACKWARDS.isPressedTick()) forward += 1;
        if (Keybinds.RIGHT.isPressedTick()) strafe += 1;
        if (Keybinds.LEFT.isPressedTick()) strafe -= 1;
        if (Keybinds.UP.isPressedTick()) vertical += 1;
        if (Keybinds.DOWN.isPressedTick()) vertical -= 1;

        int flags = 0;
        if (Keybinds.JUMP.isPressedTick()) flags |= PlayerInputSBPacket.FLAG_JUMP;
        if (Keybinds.CROUCH.isPressedTick()) flags |= PlayerInputSBPacket.FLAG_CROUCH;
        if (Keybinds.FAST.isPressedTick()) flags |= PlayerInputSBPacket.FLAG_SPRINT;
        if (Keybinds.FLY.isJustPressedTick()) flags |= PlayerInputSBPacket.FLAG_TOGGLE_FLY;
        if (Keybinds.MORPH_NEXT.isJustPressedTick()) flags |= PlayerInputSBPacket.FLAG_MORPH_NEXT;
        if (Keybinds.MORPH_PREV.isJustPressedTick()) flags |= PlayerInputSBPacket.FLAG_MORPH_PREV;
        if (Keybinds.GRAB.isJustPressedTick()) flags |= PlayerInputSBPacket.FLAG_GRAB;
        if (Keybinds.PLACE.isJustPressedTick()) flags |= PlayerInputSBPacket.FLAG_PLACE;
        if (Keybinds.REMOVE.isJustPressedTick()) flags |= PlayerInputSBPacket.FLAG_REMOVE;
        if (Keybinds.INTERACT.isJustPressedTick()) flags |= PlayerInputSBPacket.FLAG_INTERACT;
        if (Keybinds.DEBUG_PLACE.isPressedTick()) flags |= PlayerInputSBPacket.FLAG_HOLD_PLACE;

        return new PlayerInputSBPacket(
                forward, strafe, vertical, flags,
                player.getHeadYaw(), player.getHeadPitch(),
                InputSystem.consumeScrollDelta(), ++sequence);
    }

    /**
     * Samples a tick in which the player asked for nothing.
     *
     * <p>Used while a text field has focus: the movement keys are letters then, and
     * reading them would walk the player around as they type. Still sent, and still
     * carrying a sequence, because silence is what a server reads as a client that has
     * stopped answering &mdash; and the look angles still travel, since the camera is
     * where it is regardless of what is being typed.
     */
    public PlayerInputSBPacket sampleIdle(ClientPlayerEntity player) {
        return new PlayerInputSBPacket(
                0, 0, 0, 0,
                player.getHeadYaw(), player.getHeadPitch(), 0, ++sequence);
    }
}
