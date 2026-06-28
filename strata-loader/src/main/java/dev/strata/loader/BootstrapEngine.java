//==============================
// BootstrapEngine
//==============================
package dev.strata.loader;

import dev.strata.loader.addon.EmbeddedAddonExtractor;
import dev.strata.loader.classloader.KnotClassLoader;
import dev.strata.loader.instance.GameSelector;
import dev.strata.loader.instance.InstanceDirectory;
import dev.strata.loader.mixin.MixinEngine;
import dev.strata.loader.plugin.GameManifest;
import dev.strata.loader.plugin.PluginContainer;
import dev.strata.loader.plugin.PluginGraph;
import dev.strata.loader.plugin.PluginScanner;
import dev.strata.loader.registry.RegistryManager;
import dev.strata.loader.util.StrataLogger;
import dev.strata.core.entrypoint.InitializationEntrypoint;
import dev.strata.core.entrypoint.PreLaunchEntrypoint;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.List;

/*
 * Orchestrates the full three-phase boot sequence:
 *
 *   Phase 1 - Boot  : Resolve instance -> select game -> scan plugins ->
 *                     build DAG -> init Mixin -> load JARs -> fire entrypoints.
 *
 *   Phase 2 - Load  : Extract embedded Add-ons from plugins, then mount all
 *                     Add-ons in priority order. Data loading is delegated to
 *                     the Base Plugin; the Loader signals the phase boundary.
 *
 *   Phase 3 - HotSwap : Runtime reload of Add-on data on demand (triggered
 *                       externally, e.g. F5 in-engine).
 */
public final class BootstrapEngine {

    private static final Logger LOG = StrataLogger.get(BootstrapEngine.class);

    private final String[] args;

    public BootstrapEngine(String[] args) {
        this.args = args;
    }

    //==============================
    // Boot Orchestration
    //==============================

    public void run() {
        InstanceDirectory instance = phase1Boot();
        phase2Load(instance);
        LOG.info("[BootstrapEngine] - Complete - StrataEngine Loader boot finished.");
    }

    //==============================
    // Phase 1 - Boot
    //==============================

    private InstanceDirectory phase1Boot() {
        LOG.info("[BootstrapEngine] - Phase1 - Beginning Boot phase.");

        /* Resolve the instance directory (OS roaming default or --gameDir override) */
        InstanceDirectory instance = InstanceDirectory.resolve(args);

        /* Discover all installed games and select one */
        List<GameManifest> allGames = GameSelector.discoverAll(instance);
        GameManifest manifest = GameSelector.select(allGames, args);
        LOG.info("[BootstrapEngine] - Phase1 - Selected game: '{}' ({})",
            manifest.gameName(), manifest.gameId());

        /* Scan the instance /plugins directory for plugin JARs */
        List<PluginContainer> discovered = PluginScanner.scan(instance.plugins());
        LOG.info("[BootstrapEngine] - Phase1 - Discovered {} plugin(s).", discovered.size());

        /* Build and resolve the dependency DAG — fail fast on cycles or missing deps */
        PluginGraph graph = PluginGraph.resolve(discovered, manifest.requiredPlugins());
        List<PluginContainer> ordered = graph.topologicalOrder();
        LOG.info("[BootstrapEngine] - Phase1 - Load order: {}",
            ordered.stream().map(p -> p.meta().id()).toList());

        /* Initialise Mixin BEFORE any plugin class is loaded */
        MixinEngine mixin = new MixinEngine();
        for (PluginContainer plugin : ordered) {
            mixin.registerConfigs(plugin);
        }
        mixin.initialise();

        /* Load all plugin JARs through the isolated Knot class loader */
        KnotClassLoader knot = new KnotClassLoader(Thread.currentThread().getContextClassLoader());
        for (PluginContainer plugin : ordered) {
            knot.addJar(plugin.jarPath());
            LOG.info("[BootstrapEngine] - Phase1 - Loaded JAR: {}", plugin.jarPath().getFileName());
        }
        Thread.currentThread().setContextClassLoader(knot);

        /* Fire PreLaunch entrypoints */
        LOG.info("[BootstrapEngine] - Phase1 - Firing PreLaunch entrypoints.");
        for (PluginContainer plugin : ordered) {
            plugin.invokeEntrypoints(PreLaunchEntrypoint.class, knot,
                PreLaunchEntrypoint::onPreLaunch);
        }

        /* Fire Initialization entrypoints */
        LOG.info("[BootstrapEngine] - Phase1 - Firing Initialization entrypoints.");
        for (PluginContainer plugin : ordered) {
            plugin.invokeEntrypoints(InitializationEntrypoint.class, knot,
                InitializationEntrypoint::onInitialize);
        }

        /* Freeze all registries — no further registration allowed */
        RegistryManager.INSTANCE.freezeAll();

        LOG.info("[BootstrapEngine] - Phase1 - Boot phase complete.");
        return instance;
    }

    //==============================
    // Phase 2 - Load
    //==============================

    private void phase2Load(InstanceDirectory instance) {
        LOG.info("[BootstrapEngine] - Phase2 - Beginning Load phase.");

        /*
         * Extract embedded Add-ons from plugin JARs into the temp directory.
         * These are then available alongside externally installed Add-ons.
         */
        KnotClassLoader knot = (KnotClassLoader) Thread.currentThread().getContextClassLoader();
        List<PluginContainer> ordered = currentPlugins(knot);
        List<java.nio.file.Path> embeddedAddons = EmbeddedAddonExtractor.extractAll(ordered, instance);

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

    //==============================
    // Helpers
    //==============================

    /*
     * Retrieves the current ordered plugin list from the active class loader.
     * In a real multi-phase scenario this would be stored on a context object;
     * here we keep it simple since the Loader has no game logic.
     */
    private List<PluginContainer> currentPlugins(KnotClassLoader knot) {
        /* Plugins were loaded into the Knot during Phase 1. The registry holds
         * their containers; we re-scan only what is already loaded. */
        return knot.loadedPlugins();
    }
}
