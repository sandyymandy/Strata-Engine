package engine.strata.core.input;

import engine.strata.api.registry.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// Keybinds
// ===============================================================

/**
 * The registry of built-in {@link Keybind Keybinds}, self-populated as each
 * static field is initialized.
 *
 * <p>Every binding calls {@link #registerInternal(Keybind)} from its
 * constructor, so {@link InputSystem} can pull the complete set at startup
 * without an explicit list. Mouse buttons are encoded through
 * {@link InputSystem#ofMouse(int)} so keys and buttons share one keyspace.
 */
public final class Keybinds {

    private static final List<Keybind> REGISTRY = new ArrayList<>();

    private Keybinds() {
    }

    /**
     * Registers a binding. Called only from {@link Keybind}'s constructor.
     *
     * @param bind the binding to register.
     */
    static void registerInternal(Keybind bind) {
        REGISTRY.add(bind);
    }

    /** @return every registered binding. */
    public static List<Keybind> registered() {
        return REGISTRY;
    }

    // ===============================================================
    // Movement
    // ===============================================================

    public static final Keybind FORWARD = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "forward"), GLFW.GLFW_KEY_W);

    public static final Keybind BACKWARD = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "backward"), GLFW.GLFW_KEY_S);

    public static final Keybind LEFT = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "left"), GLFW.GLFW_KEY_A);

    public static final Keybind RIGHT = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "right"), GLFW.GLFW_KEY_D);

    public static final Keybind UP = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "up"), GLFW.GLFW_KEY_SPACE);

    public static final Keybind DOWN = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "down"), GLFW.GLFW_KEY_LEFT_CONTROL);

    public static final Keybind FAST = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "fast"), GLFW.GLFW_KEY_LEFT_SHIFT);

    // ===============================================================
    // Interaction
    // ===============================================================

    public static final Keybind RELEASE_CURSOR = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "release_cursor"), GLFW.GLFW_KEY_ESCAPE);

    public static final Keybind PLACE = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "place"),
            InputSystem.ofMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT));

    public static final Keybind REMOVE = new Keybind(
            Identifier.of(Identifier.ENGINE_NAMESPACE, "remove"),
            InputSystem.ofMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT));
}
