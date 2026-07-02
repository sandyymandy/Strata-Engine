package engine.strata.loader;

import engine.strata.loader.addon.EmbeddedAddonExtractor;
import engine.strata.loader.classloader.KnotClassLoader;
import engine.strata.loader.instance.FileManager;
import engine.strata.loader.instance.GameSelector;
import engine.strata.loader.instance.InstanceDirectory;
import engine.strata.loader.mixin.MixinEngine;
import engine.strata.loader.plugin.GameManifest;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.plugin.PluginGraph;
import engine.strata.loader.plugin.PluginScanner;
import engine.strata.loader.registry.RegistryManager;
import engine.strata.loader.util.StrataLogger;
import engine.strata.core.api.entrypoint.InitializationEntrypoint;
import engine.strata.core.api.entrypoint.PreLaunchEntrypoint;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.List;

/**
 * Orchestrates the full three-phase boot sequence.
 *
 * <ul>
 *   <li><b>Phase 1 – Boot:</b> Resolve instance → init {@link FileManager} →
 *       select game → scan plugins → build DAG → init Mixin → load JARs
 *       → fire entrypoints.</li>
 *   <li><b>Phase 2 – Load:</b> Extract embedded Add-ons from plugins, then
 *       signal the Base Plugin to mount all Add-ons in priority order.</li>
 *   <li><b>Phase 3 – Hot-Swap:</b> Runtime reload of Add-on data on demand
 *       (triggered externally, e.g. F5 in-engine).</li>
 * </ul>
 */
public final class BootstrapEngine {

    private static final Logger LOG = StrataLogger.get(BootstrapEngine.class);

    private final String[] args;

    /**
     * @param args the raw command-line arguments passed to {@link StrataMain#main}.
     */
    public BootstrapEngine(String[] args) {
        this.args = args;
    }

    // ===============================================================
    // Boot Orchestration
    // ===============================================================

    /**
     * Runs the complete boot sequence. Throws {@link StrataBootException} on
     * any unrecoverable failure.
     */
    public void run() {
        phase1Boot();
        phase2Load();
        LOG.info("[BootstrapEngine] - Complete - StrataEngine Loader boot finished.");
    }

    // ===============================================================
    // Phase 1 – Boot
    // ===============================================================

    private void phase1Boot() {
        LOG.info("[BootstrapEngine] - Phase1 - Beginning Boot phase.");

        // Resolve the instance directory (OS roaming default or --gameDir override)
        // then immediately hand it to FileManager — all path access goes through
        // FileManager from this point on.
        InstanceDirectory instance = InstanceDirectory.resolve(args);
        FileManager.init(instance);

        // Discover all installed games and select one.
        List<GameManifest> allGames = GameSelector.discoverAll();
        GameManifest manifest = GameSelector.select(allGames, args);
        LOG.info("[BootstrapEngine] - Phase1 - Selected game: '{}' ({})",
            manifest.gameName(), manifest.gameId());

        // Scan the instance /plugins directory for plugin JARs.
        List<PluginContainer> discovered = PluginScanner.scan(FileManager.INSTANCE.pluginsDir());
        LOG.info("[BootstrapEngine] - Phase1 - Discovered {} plugin(s).", discovered.size());

        // Build and resolve the dependency DAG — fail fast on cycles or missing deps.
        PluginGraph graph = PluginGraph.resolve(discovered, manifest.requiredPlugins());
        List<PluginContainer> ordered = graph.topologicalOrder();
        LOG.info("[BootstrapEngine] - Phase1 - Load order: {}",
            ordered.stream().map(p -> p.meta().id()).toList());

        // Initialise Mixin BEFORE any plugin class is loaded.
        MixinEngine mixin = new MixinEngine();
        for (PluginContainer plugin : ordered) {
            mixin.registerConfigs(plugin);
        }
        mixin.initialise();

        // Load all plugin JARs through the isolated Knot class loader.
        KnotClassLoader knot = new KnotClassLoader(Thread.currentThread().getContextClassLoader());
        for (PluginContainer plugin : ordered) {
            knot.addJar(plugin);
            LOG.info("[BootstrapEngine] - Phase1 - Loaded JAR: {}", plugin.jarPath().getFileName());
        }
        Thread.currentThread().setContextClassLoader(knot);

        // Fire PreLaunch entrypoints.
        LOG.info("[BootstrapEngine] - Phase1 - Firing PreLaunch entrypoints.");
        for (PluginContainer plugin : ordered) {
            plugin.invokeEntrypoints(PreLaunchEntrypoint.class, knot,
                PreLaunchEntrypoint::onPreLaunch);
        }

        // Fire Initialization entrypoints.
        LOG.info("[BootstrapEngine] - Phase1 - Firing Initialization entrypoints.");
        for (PluginContainer plugin : ordered) {
            plugin.invokeEntrypoints(InitializationEntrypoint.class, knot,
                InitializationEntrypoint::onInitialize);
        }

        // Freeze all registries — no further registration allowed.
        RegistryManager.INSTANCE.freezeAll();

        LOG.info("[BootstrapEngine] - Phase1 - Boot phase complete.");
    }

    // ===============================================================
    // Phase 2 – Load
    // ===============================================================

    private void phase2Load() {
        LOG.info("[BootstrapEngine] - Phase2 - Beginning Load phase.");

        KnotClassLoader knot = (KnotClassLoader) Thread.currentThread().getContextClassLoader();
        List<PluginContainer> ordered = knot.loadedPlugins();
        List<Path> embeddedAddons = EmbeddedAddonExtractor.extractAll(ordered);

        if (!embeddedAddons.isEmpty()) {
            LOG.info("[BootstrapEngine] - Phase2 - {} embedded add-on(s) extracted and ready for mounting.",
                embeddedAddons.size());
        }

        /*
         * Add-on mounting, JSON parsing, asset loading, and script compilation
         * are delegated to the Base Plugin via its Initialization entrypoint.
         * The Loader's responsibility ends at signalling this phase boundary.
         */
        LOG.info("[BootstrapEngine] - Phase2 - Phase boundary signalled. Delegating data ingestion to Base Plugin.");
    }
}
