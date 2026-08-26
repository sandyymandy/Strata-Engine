package engine.strata.client.input;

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

    public static final Keybind HIDE_CURSOR = new Keybind(
            Identifier.ofEngine("hide_cursor"),
            GLFW.GLFW_KEY_ESCAPE
    );

    public static final Keybind FORWARDS = new Keybind(
            Identifier.ofEngine("forwards"),
            GLFW.GLFW_KEY_W
    );

    public static final Keybind BACKWARDS = new Keybind(
            Identifier.ofEngine("backwards"),
            GLFW.GLFW_KEY_S
    );

    /** Toggles free-fly (noclip) movement on and off. */
    public static final Keybind FLY = new Keybind(
            Identifier.ofEngine("fly"),
            GLFW.GLFW_KEY_G
    );

    public static final Keybind LEFT = new Keybind(
            Identifier.ofEngine("left"),
            GLFW.GLFW_KEY_A
    );

    public static final Keybind RIGHT = new Keybind(
            Identifier.ofEngine("right"),
            GLFW.GLFW_KEY_D
    );

    public static final Keybind UP = new Keybind(
            Identifier.ofEngine("up"),
            GLFW.GLFW_KEY_E
    );

    public static final Keybind DOWN = new Keybind(
            Identifier.ofEngine("down"),
            GLFW.GLFW_KEY_Q
    );

    public static final Keybind JUMP = new Keybind(
            Identifier.ofEngine("jump"),
            GLFW.GLFW_KEY_SPACE
    );

    public static final Keybind CRAWL = new Keybind(
            Identifier.ofEngine("crawl"),
            GLFW.GLFW_KEY_C
    );

    public static final Keybind CROUCH = new Keybind(
            Identifier.ofEngine("crouch"),
            GLFW.GLFW_KEY_LEFT_CONTROL
    );

    public static final Keybind FAST = new Keybind(
            Identifier.ofEngine("fast"),
            GLFW.GLFW_KEY_LEFT_SHIFT
    );

    public static final Keybind DEBUG_PLACE = new Keybind(
            Identifier.ofEngine("debug_place"),
            GLFW.GLFW_KEY_P
    );

    public static final Keybind INTERACT = new Keybind(
            Identifier.ofEngine("interact"),
            GLFW.GLFW_KEY_E
    );

    public static final Keybind PLACE = new Keybind(
            Identifier.ofEngine("place"),
            InputSystem.ofMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT)
    );

    public static final Keybind REMOVE = new Keybind(
            Identifier.ofEngine("remove"),
            InputSystem.ofMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT)
    );

    public static final Keybind MORPH_NEXT = new Keybind(
            Identifier.ofEngine("morph"),
            GLFW.GLFW_KEY_N
    );

    public static final Keybind MORPH_PREV = new Keybind(
            Identifier.ofEngine("morphp"),
            GLFW.GLFW_KEY_B
    );

    /** Grab or release the physics object in front of the player (Bethesda-style). */
    public static final Keybind GRAB = new Keybind(
            Identifier.ofEngine("grab"),
            GLFW.GLFW_KEY_F
    );

    // ── Debug HUD ─────────────────────────────────────────────────────────────

    /** Toggles the entire debug HUD on/off. */
    public static final Keybind DEBUG_HUD = new Keybind(
            Identifier.ofEngine("debug_hud"),
            GLFW.GLFW_KEY_F3
    );

    /** Toggles the world/position debug module. */
    public static final Keybind DEBUG_WORLD = new Keybind(
            Identifier.ofEngine("debug_world"),
            GLFW.GLFW_KEY_F4
    );

    /** Toggles the render stats debug module. */
    public static final Keybind DEBUG_RENDER = new Keybind(
            Identifier.ofEngine("debug_render"),
            GLFW.GLFW_KEY_F5
    );

    /** Toggles the chunk/mesh debug module. */
    public static final Keybind DEBUG_CHUNK = new Keybind(
            Identifier.ofEngine("debug_chunk"),
            GLFW.GLFW_KEY_F6
    );

    /** Toggles the physics debug module. */
    public static final Keybind DEBUG_PHYSICS = new Keybind(
            Identifier.ofEngine("debug_physics"),
            GLFW.GLFW_KEY_F7
    );

    /** Toggles chunk border wireframe overlay (F3+F8). */
    public static final Keybind DEBUG_CHUNK_BORDERS = new Keybind(
            Identifier.ofEngine("debug_chunk_borders"),
            GLFW.GLFW_KEY_F8
    );

    /** Toggles region border wireframe overlay (F3+F9). */
    public static final Keybind DEBUG_REGION_BORDERS = new Keybind(
            Identifier.ofEngine("debug_region_borders"),
            GLFW.GLFW_KEY_F9
    );

    /** Toggles Jolt collision AABB wireframe overlay (F3+F10). */
    public static final Keybind DEBUG_COLLISION = new Keybind(
            Identifier.ofEngine("debug_collision"),
            GLFW.GLFW_KEY_F10
    );

    /** Freezes/unfreezes frustum + occlusion culling and shows the frozen frustum (F3+F11). */
    public static final Keybind DEBUG_FREEZE_CULL = new Keybind(
            Identifier.ofEngine("debug_freeze_cull"),
            GLFW.GLFW_KEY_F11
    );

    /** Toggles the chunk-geometry wireframe overlay to inspect greedy meshing (F3+F12). */
    public static final Keybind DEBUG_WIREFRAME = new Keybind(
            Identifier.ofEngine("debug_wireframe"),
            GLFW.GLFW_KEY_F12
    );

    /** Toggles the LOD-border overlay, colouring each LOD node by its level (F3+L). */
    public static final Keybind DEBUG_LOD_BORDERS = new Keybind(
            Identifier.ofEngine("debug_lod_borders"),
            GLFW.GLFW_KEY_L
    );

    // ── Display ───────────────────────────   ────────────────────────────────────

    /** Cycles the framerate cap (uncapped → presets → V-Sync). */
    public static final Keybind CYCLE_FRAMERATE = new Keybind(
            Identifier.ofEngine("cycle_framerate"),
            GLFW.GLFW_KEY_F1
    );
}
