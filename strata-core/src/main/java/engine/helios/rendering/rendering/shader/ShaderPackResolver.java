package engine.helios.rendering.rendering.shader;

import engine.helios.rendering.util.HeliosLog;
import engine.strata.api.resource.AddonPack;
import engine.strata.api.resource.ResourceManager;

import java.util.Optional;

// ===============================================================
// ShaderPackResolver
// ===============================================================

/**
 * Determines which mounted addon pack owns the shader pipeline, applying
 * <em>pack-level</em> (not per-file) override semantics.
 *
 * <p>Shaders are resolved under the top-level {@code shaders/} root. Unlike
 * ordinary asset overrides &mdash; where each file independently resolves to the
 * highest-priority pack that provides it &mdash; shaders override as a whole
 * pack: the single highest-priority pack that ships <em>any</em> resource under
 * {@code shaders/} becomes the exclusive shader source, and every lower pack's
 * shaders are ignored entirely, even the ones the winning pack does not provide.
 * This mirrors how a Minecraft shader pack replaces the pipeline wholesale
 * rather than being merged file-by-file with the packs beneath it.
 *
 * <p>Anything the winning pack does not provide falls through to the engine's
 * built-in shaders shipped on the {@code strata-core} classpath, so a partial
 * pack (for example, one that only restyles the lighting pass) still yields a
 * complete, working pipeline rather than a broken frame. When no mounted pack
 * ships any shaders at all, the built-ins are used directly.
 *
 * <p>Resolution is cheap but not free (it may enumerate pack entries), so it is
 * performed once at shader-pack activation and hot-swap, not per frame.
 */
public final class ShaderPackResolver {

    private static final HeliosLog LOG = HeliosLog.of("Shaders");

    /** The virtual filesystem root under which all shader resources live. */
    static final String SHADER_ROOT = "shaders";

    private ShaderPackResolver() {
    }

    /**
     * Selects the winning shader pack from the manager's priority-ordered packs.
     *
     * <p>The first pack (highest priority) that reports any resource under
     * {@code shaders/} wins. If none do, the result is empty and the caller
     * should use the engine's built-in classpath shaders exclusively.
     *
     * @param resources the resource manager whose packs to inspect.
     * @return the winning shader pack, or empty if no pack ships shaders.
     */
    public static Optional<AddonPack> resolveActivePack(ResourceManager resources) {
        for (AddonPack pack : resources.packs()) {
            if (pack.hasResourcesUnder(SHADER_ROOT)) {
                LOG.status("Resolve",
                        "Shader pack override: '{}' owns the shader pipeline", pack.name());
                return Optional.of(pack);
            }
        }
        LOG.status("Resolve",
                "No mounted pack ships shaders; using engine built-in shaders");
        return Optional.empty();
    }
}
