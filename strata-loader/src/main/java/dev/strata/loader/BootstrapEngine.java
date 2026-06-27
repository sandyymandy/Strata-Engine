package dev.strata.loader;

import dev.strata.core.entrypoint.InitializationEntrypoint;
import dev.strata.core.entrypoint.PreLaunchEntrypoint;
import dev.strata.loader.classloader.KnotClassLoader;
import dev.strata.loader.mixin.MixinEngine;
import dev.strata.loader.plugin.GameManifest;
import dev.strata.loader.plugin.PluginContainer;
import dev.strata.loader.plugin.PluginGraph;
import dev.strata.loader.plugin.PluginScanner;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Orchestrates the three-phase boot sequence defined in the spec:
 *
 * <ol>
 *   <li><b>Phase 1 – Boot</b>: Discover plugins → resolve DAG →
 *       initialise Mixin → load JARs via KnotClassLoader → fire entrypoints.</li>
 *   <li><b>Phase 2 – Load</b>: Ingest Add-on data (delegated to the
 *       Base Plugin; the Loader only signals the boundary).</li>
 *   <li><b>Phase 3 – Hot-Swap</b>: Runtime reload of Add-on data on demand.</li>
 * </ol>
 */
public final class BootstrapEngine {

    private static final Logger LOG = StrataLogger.get(BootstrapEngine.class);

    /**
     * CLI arg key for overriding the game manifest location.
     */
    private static final String ARG_MANIFEST = "--manifest";

    private final String[] args;

    public BootstrapEngine(String[] args) {
        this.args = args;
    }

    // =========================================================================
    // Public API
    // =========================================================================

    public void run() {
        Path manifestPath = resolveManifestPath();
        LOG.info("[Boot] Reading game manifest: {}", manifestPath.toAbsolutePath());

        // ── Phase 1: Boot ────────────────────────────────────────────────────
        phase1Boot(manifestPath);

        // ── Phase 2: Load ────────────────────────────────────────────────────
        // The Loader signals the boundary; content loading is handled by the
        // Base Plugin entrypoints (not implemented in this layer per spec).
        LOG.info("[Load] Phase 2 boundary reached — delegating to Base Plugin.");

        LOG.info("[Boot] StrataEngine Loader boot complete.");
    }

    // =========================================================================
    // Phase 1 — Boot
    // =========================================================================

    private void phase1Boot(Path manifestPath) {
        LOG.info("[Boot] ── Phase 1: Boot ────────────────────────────────────");

        // 1. Read game_manifest.json
        GameManifest manifest = GameManifest.load(manifestPath);
        LOG.info("[Boot] Game: '{}' — required plugins: {}", manifest.gameName(), manifest.requiredPlugins());

        // 2. Scan /plugins directory for strata.plugin.json descriptors
        Path pluginsDir = manifestPath.getParent().resolve("plugins");
        List<PluginContainer> discovered = PluginScanner.scan(pluginsDir);
        LOG.info("[Boot] Discovered {} plugin(s) on disk.", discovered.size());

        // 3. Build & resolve the dependency DAG (fail-fast on cycles / missing)
        PluginGraph graph = PluginGraph.resolve(discovered, manifest.requiredPlugins());
        List<PluginContainer> ordered = graph.topologicalOrder();
        LOG.info("[Boot] Plugin load order: {}", ordered.stream()
                .map(p -> p.meta().id()).toList());

        // 4. Initialise Mixin — MUST happen before any plugin class is loaded
        MixinEngine mixin = new MixinEngine();
        for (PluginContainer plugin : ordered) {
            mixin.registerConfigs(plugin);
        }
        mixin.initialise();
        LOG.info("[Boot] Mixin transformer chain initialised with {} config(s).", mixin.configCount());

        // 5. Load plugin JARs through the Knot class loader
        KnotClassLoader knot = new KnotClassLoader(Thread.currentThread().getContextClassLoader());
        for (PluginContainer plugin : ordered) {
            knot.addJar(plugin.jarPath());
            LOG.info("[Boot] Loaded JAR: {}", plugin.jarPath());
        }
        Thread.currentThread().setContextClassLoader(knot);

        // 6. Fire PreLaunch entrypoints
        LOG.info("[Boot] Firing PreLaunch entrypoints …");
        for (PluginContainer plugin : ordered) {
            plugin.invokeEntrypoints(PreLaunchEntrypoint.class,
                    knot, PreLaunchEntrypoint::onPreLaunch);
        }

        // 7. Fire Initialization entrypoints
        LOG.info("[Boot] Firing Initialization entrypoints …");
        for (PluginContainer plugin : ordered) {
            plugin.invokeEntrypoints(InitializationEntrypoint.class,
                    knot, InitializationEntrypoint::onInitialize);
        }

        LOG.info("[Boot] Phase 1 complete.");
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private Path resolveManifestPath() {
        for (int i = 0; i < args.length - 1; i++) {
            if (ARG_MANIFEST.equals(args[i])) {
                return Paths.get(args[i + 1]);
            }
        }
        // Default: look for game_manifest.json in the working directory
        return Paths.get("game_manifest.json");
    }
}
