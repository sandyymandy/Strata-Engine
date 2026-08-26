package engine.strata.client.input;

import engine.strata.api.registry.Identifier;

// ===============================================================
// Keybind
// ===============================================================

/**
 * A single named binding from a physical key or mouse button to an action,
 * tracking press state independently for the render frame and the logic tick.
 *
 * <p>The dual tracking, preserved from the original StrataEngine input system,
 * matters because the engine runs a variable-rate render frame alongside a
 * fixed-rate logic tick. Frame state gives zero-latency response for camera and
 * UI; tick state gives a stable, edge-accurate signal for simulation. A press
 * and release that both fall within one tick are still observed by the tick
 * path via the pressed/released latches, so fast taps are never dropped.
 *
 * <p>Each binding registers itself with {@link Keybinds} on construction so the
 * {@link InputSystem} can discover the full set automatically.
 */
public final class Keybind {

    private final Identifier id;
    private final int key;

    private boolean currentlyPressed = false;

    private boolean wasPressedFrame = false;
    private InputState frameState = InputState.IDLE;

    private InputState tickState = InputState.IDLE;
    private boolean wasPressedTick = false;
    private boolean pressedSinceLastTick = false;
    private boolean releasedSinceLastTick = false;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates and self-registers a binding.
     *
     * @param id  the namespaced action identifier.
     * @param key the GLFW key code, or a mouse code from
     *            {@link InputSystem#ofMouse(int)}.
     */
    public Keybind(Identifier id, int key) {
        this.id = id;
        this.key = key;
        Keybinds.registerInternal(this);
    }

    // ===============================================================
    // Raw Input
    // ===============================================================

    /**
     * Records a raw press/release from the input callbacks, latching the edge for
     * the next tick so short taps survive until the tick samples them.
     *
     * @param pressed {@code true} on press, {@code false} on release.
     */
    public void setPressed(boolean pressed) {
        if (pressed && !currentlyPressed) {
            pressedSinceLastTick = true;
        } else if (!pressed && currentlyPressed) {
            releasedSinceLastTick = true;
        }
        currentlyPressed = pressed;
    }

    // ===============================================================
    // Sampling
    // ===============================================================

    /** Samples the per-frame state. Call once per render frame. */
    public void update() {
        if (currentlyPressed) {
            frameState = wasPressedFrame ? InputState.HELD : InputState.JUST_PRESSED;
        } else {
            frameState = wasPressedFrame ? InputState.JUST_RELEASED : InputState.IDLE;
        }
        wasPressedFrame = currentlyPressed;
    }

    /** Samples the per-tick state. Call once per fixed logic tick. */
    public void tick() {
        if (pressedSinceLastTick) {
            tickState = InputState.JUST_PRESSED;
            wasPressedTick = true;
        } else if (releasedSinceLastTick) {
            tickState = InputState.JUST_RELEASED;
            wasPressedTick = false;
        } else if (currentlyPressed) {
            tickState = wasPressedTick ? InputState.HELD : InputState.JUST_PRESSED;
            wasPressedTick = true;
        } else {
            tickState = wasPressedTick ? InputState.JUST_RELEASED : InputState.IDLE;
            wasPressedTick = false;
        }
        pressedSinceLastTick = false;
        releasedSinceLastTick = false;
    }

    // ===============================================================
    // Frame Queries
    // ===============================================================

    public boolean isPressedFrame() {
        return frameState == InputState.JUST_PRESSED || frameState == InputState.HELD;
    }

    public boolean isJustPressedFrame() {
        return frameState == InputState.JUST_PRESSED;
    }

    public boolean isJustReleasedFrame() {
        return frameState == InputState.JUST_RELEASED;
    }

    // ===============================================================
    // Tick Queries
    // ===============================================================

    public boolean isPressedTick() {
        return tickState == InputState.JUST_PRESSED || tickState == InputState.HELD;
    }

    public boolean isJustPressedTick() {
        return tickState == InputState.JUST_PRESSED;
    }

    public boolean isJustReleasedTick() {
        return tickState == InputState.JUST_RELEASED;
    }

    public boolean isHeldTick() {
        return tickState == InputState.HELD;
    }

    // ===============================================================
    // Identity
    // ===============================================================

    public Identifier id() {
        return id;
    }

    public int key() {
        return key;
    }
}
