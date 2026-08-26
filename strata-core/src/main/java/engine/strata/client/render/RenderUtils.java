package engine.strata.client.render;

import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.common.util.Vec3f;

import java.io.InputStream;
import java.util.Optional;

// ===============================================================
// RenderUtils
// ===============================================================

/**
 * Shared helpers for the render side: the small conversions and constants that
 * several systems need and none of them owns.
 *
 * <p>This is the home for a helper that would otherwise be a class of its own
 * with one method in it. A file per function scatters the things a reader has to
 * find, and each one arrives with a package declaration, a class banner and a
 * private constructor to say almost nothing. Anything here that grows into a
 * system of its own moves out; until it does, it lives together.
 */
public final class RenderUtils {

    private RenderUtils() {
    }

    // ===============================================================
    // Model space
    // ===============================================================

    /**
     * Authored units per world block.
     *
     * <p>Strata models are authored at <b>32 units to the block</b> &mdash; twice
     * the vanilla resolution, and the same scale for props and entities alike.
     * The player model measures 66.5 units tall, which is 2.08 blocks and agrees
     * with the two-block collision box {@code EntityRegistry.PLAYER} declares.
     */
    public static final float MODEL_UNITS_PER_BLOCK = 32.0f;

    /**
     * Converts an authored length or coordinate into blocks.
     *
     * <p>Conversion happens exactly once, at bake, and everything downstream is
     * in blocks. Carrying model units into the runtime means every bone pivot,
     * every bound and every attachment offset is in whichever unit its author
     * last thought about, and those mistakes are silent: geometry thirty-two
     * times too large is obvious, but an attachment offset that was never
     * converted just puts a helmet a plausible distance from a head.
     *
     * @param units a value in model space.
     * @return the same value in world blocks.
     */
    public static float toBlocks(float units) {
        return units / MODEL_UNITS_PER_BLOCK;
    }

    /**
     * Converts an authored position into blocks.
     *
     * @param units a position in model space.
     * @return a new position in world blocks.
     */
    public static Vec3f toBlocks(Vec3f units) {
        return new Vec3f(
                toBlocks(units.getX()),
                toBlocks(units.getY()),
                toBlocks(units.getZ()));
    }

    // ===============================================================
    // Assets
    // ===============================================================

    /**
     * Opens a file under {@code assets/}, preferring the addon virtual filesystem
     * and falling back to the classpath.
     *
     * <p>The order block models, materials, entity geometry and animation clips
     * all use, and it lives here because it is the same eight lines in each of
     * them. An addon may replace a shipped asset, so the pack is asked first; a
     * shipped asset that no addon overrides is on the classpath, so that answers
     * second.
     *
     * @param fileId the asset's identifier, extension included.
     * @return an open stream, or {@code null} when nothing has the file.
     */
    public static InputStream openAsset(Identifier fileId) {
        try {
            ResourceManager resources = ResourceProvider.resourceManager();
            if (resources != null) {
                Optional<InputStream> found = resources.getResource("assets", fileId);
                if (found.isPresent()) {
                    return found.get();
                }
            }
        } catch (Exception ignored) {
            /* Not installed yet, or the pack has no such file; the classpath may. */
        }
        String path = fileId.getResourcePath("assets");
        InputStream stream = Thread.currentThread()
                .getContextClassLoader().getResourceAsStream(path);
        if (stream != null) {
            return stream;
        }
        return RenderUtils.class.getClassLoader().getResourceAsStream(path);
    }
}
