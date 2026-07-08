package engine.strata.core.client.frontend;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.strata.core.client.frontend.render.Camera;
import engine.strata.core.client.frontend.render.MasterRenderer;
import engine.strata.core.entity.entities.PlayerEntity;
import engine.strata.core.input.InputSystem;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.World;
import org.apache.logging.log4j.Logger;

// ===============================================================
// ClientFrontEnd
// ===============================================================

/**
 * The client's rendering and view half: the camera, the master renderer, and
 * the per-frame input concerns (mouse-look).
 *
 * <p>Mirroring the original engine's front-end/back-end split, the front end
 * owns everything about turning the simulated world into pixels, while the back
 * end owns the simulation itself. Each frame the front end samples per-frame
 * input, applies mouse-look to the player, points the camera at the player, and
 * renders. It never advances world simulation &mdash; that is the back end's job
 * on the fixed tick.
 */
public final class ClientFrontEnd {

    private static final Logger LOG = CoreLogger.get(ClientFrontEnd.class);

    private static final float MOUSE_SENSITIVITY = 0.1f;

    private final HeliosRenderEngine engine;
    private final InputSystem input;
    private final Camera camera;
    private final MasterRenderer masterRenderer;

    private PlayerEntity focusedPlayer;


    // ===============================================================
    // Construction
    // ===============================================================

    public ClientFrontEnd(HeliosRenderEngine engine, InputSystem input, World world) {
        this.engine = engine;
        this.input = input;
        this.camera = new Camera();
        this.masterRenderer = new MasterRenderer(engine, camera, world);
        LOG.info("[ClientFrontEnd] - Init - Client frontend initialized");
    }

    // ===============================================================
    // Focus
    // ===============================================================

    /**
     * Sets the entity the camera follows. Must be called before the first frame
     * so the camera has a subject to derive its view from; without it the camera
     * matrices never leave identity and nothing is visible.
     *
     * @param player the player to follow.
     */
    public void focusOn(PlayerEntity player) {
        this.focusedPlayer = player;
    }

    // ===============================================================
    // Frame
    // ===============================================================

    /**
     * Runs pre-frame GPU work (mesh upload/disposal) outside the frame window.
     */
    public void beginFrame() {
        masterRenderer.beginFrame();
    }

    /**
     * Samples per-frame input, applies mouse-look to the player, and renders one
     * frame.
     *
     * @param partialTicks the fixed-tick interpolation factor in {@code [0,1]}.
     * @param deltaSeconds wall-clock seconds since the previous frame.
     */
    public void render(float partialTicks, float deltaSeconds) {
        input.update();

        /*
         * Drive the camera from the focused player every frame. This builds the
         * view and projection matrices (and the frustum) and applies mouse-look;
         * without it the camera stays at identity and the world is off-screen.
         */
        if (focusedPlayer != null) {
            camera.update(focusedPlayer, engine.renderSurface(), partialTicks, false);
        }

        masterRenderer.render(partialTicks, deltaSeconds);
    }

    // ===============================================================
    // Access & Teardown
    // ===============================================================

    public Camera getCamera() {
        return camera;
    }

    public MasterRenderer getMasterRenderer() {
        return masterRenderer;
    }

    public void shutDown() {
        masterRenderer.cleanup();
        LOG.info("[ClientFrontEnd] - Shutdown - Frontend shut down");
    }
}
