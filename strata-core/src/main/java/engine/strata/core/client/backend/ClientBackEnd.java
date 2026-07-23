package engine.strata.core.client.backend;

import engine.strata.core.entity.entities.PlayerEntity;
import engine.strata.core.input.InputSystem;
import engine.strata.core.input.Keybinds;
import engine.strata.core.registries.EntityRegistry;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.Vec3d;
import engine.strata.core.world.World;
import engine.strata.core.world.render.MaterialRegistry;
import org.apache.logging.log4j.Logger;

// ===============================================================
// ClientBackEnd
// ===============================================================

/**
 * The client's simulation half: the world and the local player.
 *
 * <p>Mirroring the original engine's split, the back end owns the world and
 * advances it on the fixed tick, independent of framerate. It samples per-tick
 * input, ticks the world (which ticks entities and streams chunks), and handles
 * tick-rate concerns such as toggling the cursor. The front end reads the
 * resulting state to render but never mutates the simulation.
 */
public final class ClientBackEnd {

    private static final Logger LOG = CoreLogger.get(ClientBackEnd.class);

    private static final int RENDER_DISTANCE = 16;
    private static final double SPAWN_HEIGHT = 96.0;

    private final InputSystem input;
    private final World world;
    private final PlayerEntity player;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Builds the world and spawns the player.
     *
     * @param input     the input system attached to the window.
     * @param materials the baked material registry shared with the renderer.
     * @param seed      the world generation seed.
     */
    public ClientBackEnd(InputSystem input, MaterialRegistry materials, long seed) {
        this.input = input;
        this.world = new World("World", seed, materials);
        this.player = (PlayerEntity) world.spawnEntity(EntityRegistry.PLAYER, new Vec3d(0, 90, 0));
        LOG.info("[ClientBackEnd] - Init - World and player created");
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Starts the world's chunk threads and pre-loads spawn chunks.
     */
    public void start() {
        world.start(RENDER_DISTANCE);
        world.preloadChunks(player.getPosition().getX(), player.getPosition().getY(),
                player.getPosition().getZ());
        input.setCursorCaptured(true);
    }

    /**
     * Samples per-tick input and advances the world by one fixed tick.
     */
    public void tick() {
        input.tick();

        if (Keybinds.HIDE_CURSOR.isJustPressedTick()) {
            input.setCursorCaptured(!input.isCursorCaptured());
        }

        world.tick();
    }

    // ===============================================================
    // Access & Teardown
    // ===============================================================

    public World getWorld() {
        return world;
    }

    public PlayerEntity getPlayer() {
        return player;
    }

    public void shutdown() {
        world.shutdown();
        LOG.info("[ClientBackEnd] - Shutdown - Backend shut down");
    }
}
