package engine.strata.client.input;

import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;
import engine.strata.client.ui.Clipboard;
import engine.strata.client.ui.KeyStroke;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

// ===============================================================
// InputSystem
// ===============================================================

/**
 * Bridges GLFW keyboard, mouse-button, and cursor input to the engine's
 * {@link Keybind} layer, and exposes per-frame mouse-look deltas for camera
 * control.
 *
 * <p>Where the original StrataEngine routed input through an event bus, this
 * adaptation attaches GLFW callbacks to the window handle directly, keeping the
 * dependency surface small for the new engine. Keys and mouse buttons share one
 * keyspace: mouse buttons are offset by {@link #MOUSE_OFFSET} via
 * {@link #ofMouse(int)} so a single {@code int -> Keybind} map covers both.
 *
 * <p>All registered bindings are pulled automatically from {@link Keybinds} at
 * construction. {@link #update()} and {@link #tick()} sample every binding for
 * the frame and tick paths respectively; {@link #consumeMouseDelta(float[])}
 * returns and clears the accumulated cursor movement since the last frame.
 */
public final class InputSystem {

    private static final Logger LOG = CoreLogger.get(InputSystem.class);

    /** Offset added to a mouse button code to place it in the shared keyspace. */
    public static final int MOUSE_OFFSET = 500;

    private final Map<Integer, Keybind> keybinds = new HashMap<>();

    private final long window;

    private double lastCursorX;
    private double lastCursorY;
    private boolean cursorInitialized = false;
    private double accumulatedDx = 0.0;
    private double accumulatedDy = 0.0;

    private boolean cursorCaptured = false;

    /**
     * Accumulated scroll wheel delta since the last {@link #consumeScrollDelta()}
     * call. Positive = scroll up, negative = scroll down. Written by the GLFW
     * callback and read on the tick thread; {@link AtomicInteger} makes the
     * cross-thread hand-off safe without locking.
     */
    private static final AtomicInteger scrollAccumulator = new AtomicInteger(0);

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Characters typed since the UI last read them, and the keys struck with them.
     *
     * <p>Buffered rather than dispatched, because the UI runs on the frame and these
     * arrive during {@code glfwPollEvents}. Both are drained once per frame by whoever
     * builds the {@link UiInput}.
     */
    private final StringBuilder typed = new StringBuilder();
    private final List<KeyStroke> strokes = new ArrayList<>();

    /** Set on the frame the primary button went down, and cleared when it is read. */
    private boolean mousePressedEdge;

    /**
     * Takes everything typed since the last call.
     *
     * <p>Draining rather than peeking: two readers would each apply the same characters,
     * and there is exactly one UI.
     */
    public String consumeTypedText() {
        String text = typed.toString();
        typed.setLength(0);
        return text;
    }

    /** Takes every key struck since the last call, in order, repeats included. */
    public List<KeyStroke> consumeKeyStrokes() {
        List<KeyStroke> taken = List.copyOf(strokes);
        strokes.clear();
        return taken;
    }

    public boolean consumeMousePressed() {
        boolean pressed = mousePressedEdge;
        mousePressedEdge = false;
        return pressed;
    }

    public boolean isMouseDown() {
        return GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
    }

    /** The system clipboard, which only the window can reach. */
    public Clipboard clipboard() {
        return new Clipboard() {

            @Override
            public String get() {
                String text = GLFW.glfwGetClipboardString(window);
                return text == null ? "" : text;
            }

            @Override
            public void set(String text) {
                GLFW.glfwSetClipboardString(window, text == null ? "" : text);
            }
        };
    }

    /**
     * Attaches input callbacks to a GLFW window handle from the render surface, and
     * registers every built-in keybind.
     */
    public InputSystem(long window) {
        this.window = window;
        for (Keybind bind : Keybinds.registered()) {
            keybinds.put(bind.key(), bind);
        }
        attachCallbacks();
        LOG.info("Input system attached ({} keybinds)", keybinds.size());
    }

    /** @return a mouse code placed in the shared key/button keyspace. */
    public static int ofMouse(int button) {
        return MOUSE_OFFSET + button;
    }

    /**
     * Returns the accumulated scroll-wheel delta since the last call and resets
     * the accumulator to zero. Positive = scrolled up, negative = scrolled down.
     *
     * <p>Call once per tick (from entity logic or the client back-end) so that
     * each tick's scroll events are consumed exactly once.
     */
    public static int consumeScrollDelta() {
        return scrollAccumulator.getAndSet(0);
    }

    // ===============================================================
    // GLFW Callbacks
    // ===============================================================

    private void attachCallbacks() {
        GLFW.glfwSetKeyCallback(window, (win, key, scancode, action, mods) -> {
            if (action == GLFW.GLFW_PRESS) {
                dispatch(key, true);
            } else if (action == GLFW.GLFW_RELEASE) {
                dispatch(key, false);
            }
            /*
             * Repeats are recorded as well as presses, because holding backspace has to
             * delete at the rate the operating system decided rather than at frame rate.
             */
            if (action != GLFW.GLFW_RELEASE) {
                strokes.add(new KeyStroke(key,
                        (mods & GLFW.GLFW_MOD_CONTROL) != 0 || (mods & GLFW.GLFW_MOD_SUPER) != 0,
                        (mods & GLFW.GLFW_MOD_SHIFT) != 0));
            }
        });

        /*
         * Typed text, which is not the same question as which keys are down: the key
         * callback reports a physical key and this reports the character a layout and a
         * modifier produced. Anything taking text wants the second.
         */
        GLFW.glfwSetCharCallback(window, (win, codepoint) -> typed.appendCodePoint(codepoint));

        GLFW.glfwSetMouseButtonCallback(window, (win, button, action, mods) -> {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS) {
                mousePressedEdge = true;
            }
            int code = MOUSE_OFFSET + button;
            if (action == GLFW.GLFW_PRESS) {
                dispatch(code, true);
            } else if (action == GLFW.GLFW_RELEASE) {
                dispatch(code, false);
            }
        });

        GLFW.glfwSetCursorPosCallback(window, (win, xpos, ypos) -> {
            if (!cursorInitialized) {
                lastCursorX = xpos;
                lastCursorY = ypos;
                cursorInitialized = true;
                return;
            }
            accumulatedDx += xpos - lastCursorX;
            accumulatedDy += ypos - lastCursorY;
            lastCursorX = xpos;
            lastCursorY = ypos;
        });
    }



    private void dispatch(int code, boolean pressed) {
        Keybind bind = keybinds.get(code);
        if (bind != null) {
            bind.setPressed(pressed);
        }
    }

    // ===============================================================
    // Cursor Capture
    // ===============================================================

    /**
     * Captures the cursor for mouse-look (hidden, locked to the window) or
     * releases it back to the desktop.
     *
     * @param captured {@code true} to capture for look control.
     */
    public void setCursorCaptured(boolean captured) {
        this.cursorCaptured = captured;
        /*
         * Scroll wheel: accumulate vertical scroll ticks. One notch of a
         * standard wheel produces yoffset = ±1.0; trackpads may produce
         * fractional values, so we round to the nearest integer per event.
         */
        GLFW.glfwSetScrollCallback(window, (win, xoffset, yoffset) -> {
            if (yoffset != 0.0) {
                scrollAccumulator.addAndGet((int) Math.signum(yoffset));
            }
        });

        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR,
                captured ? GLFW.GLFW_CURSOR_DISABLED : GLFW.GLFW_CURSOR_NORMAL);
        cursorInitialized = false;
        accumulatedDx = 0.0;
        accumulatedDy = 0.0;
    }

    public boolean isCursorCaptured() {
        return cursorCaptured;
    }

    /**
     * Returns the accumulated cursor movement since the last call and resets it.
     *
     * @param out a two-element array; {@code out[0]} receives dx, {@code out[1]} dy.
     */
    public void consumeMouseDelta(float[] out) {
        out[0] = (float) accumulatedDx;
        out[1] = (float) accumulatedDy;
        accumulatedDx = 0.0;
        accumulatedDy = 0.0;
    }

    // ===============================================================
    // Sampling
    // ===============================================================

    /** Samples every binding's per-frame state. Call once per render frame. */
    public void update() {
        for (Keybind bind : keybinds.values()) {
            bind.update();
        }
    }

    /** Samples every binding's per-tick state. Call once per fixed tick. */
    public void tick() {
        for (Keybind bind : keybinds.values()) {
            bind.tick();
        }
    }
}
