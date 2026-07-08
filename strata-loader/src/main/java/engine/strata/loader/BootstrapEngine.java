package engine.strata.loader;

import engine.strata.api.entrypoint.ClientEntrypoint;
import engine.strata.api.entrypoint.InitializationEntrypoint;
import engine.strata.api.entrypoint.PreLaunchEntrypoint;
import engine.strata.api.instance.InstancePaths;
import engine.strata.api.registry.Registry;
import engine.strata.api.resource.AddonPackFactory;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.loader.classloader.KnotClassLoader;
import engine.strata.loader.instance.FileManagerContext;
import engine.strata.loader.instance.GameZipInstaller;
import engine.strata.loader.instance.InstanceDirectory;
import engine.strata.loader.instance.LocalFileManager;
import engine.strata.loader.mixin.MixinEngine;
import engine.strata.loader.plugin.GameManifest;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.plugin.PluginGraph;
import engine.strata.loader.plugin.PluginScanner;
import engine.strata.loader.registry.RegistryManager;
import engine.strata.loader.resource.GameZipView;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Orchestrates the full three-phase boot sequence.
 *
 * <h2>Launcher Handoff</h2>
 * <p>Each engine instance holds exactly one game. The graphical launcher
 * spawns the loader JVM with a single argument:
 * <ul>
 * <li>{@code --gameInstance <path>} — the isolated instance root directory.
 * The loader always resolves the game archive as
 * {@code <path>/game.zip}; no other discovery mechanism exists.</li>
 * </ul>
 *
 * <h2>Boot Phases</h2>
 * <ul>
 * <li><b>Phase 1 – Boot:</b> Resolve instance → bind {@link FileManagerContext} →
 * open {@code game.zip} at the instance root and parse its manifest →
 * provision missing plugins/addons from the game zip → scan plugins →
 * build dependency DAG → init Mixin → load JARs via
 * {@link KnotClassLoader} → fire entrypoints → freeze registries.</li>
 * <li><b>Phase 2 – Load:</b> Build the virtual {@code ResourceManager}
 * by mounting all addon sources in priority order. No files are extracted —
 * everything is streamed directly from zips, folders, or plugin JARs.</li>
 * <li><b>Phase 3 – Hot-Swap:</b> Unloads all packs and re-executes Phase 2.
 * Triggered externally (e.g. F5 in-engine) via {@link #hotSwapReload()}.</li>
 * </ul>
 */
public final class BootstrapEngine {

    private static final Logger LOG = StrataLogger.get(BootstrapEngine.class);

    /** Identifier the built-in core plugin (the engine core) must declare. */
    private static final String BASE_PLUGIN_ID = "strata:core";

    private final String[] args;

    /** Held across phases so Phase 3 can re-run Phase 2 without re-parsing. */
    private List<PluginContainer> loadedPlugins;
    private GameManifest          activeManifest;
    private boolean               devMode;
    private List<PluginContainer> orderedPlugins;
    private KnotClassLoader        knot;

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
        phaseClientBoot();
        LOG.info("[BootstrapEngine] - Complete - StrataEngine Loader boot finished.");
    }

    // ===============================================================
    // Phase 1 – Boot
    // ===============================================================

    private void phase1Boot() {
        LOG.info("[BootstrapEngine] - Phase1 - Beginning Boot phase.");

        // Resolve the instance directory then bind a LocalFileManager immediately.
        // All path access goes through FileManagerContext.get() from this point on.
        InstanceDirectory instance = InstanceDirectory.resolve(args);
        this.devMode = instance.isDevMode();
        FileManagerContext.init(new LocalFileManager(instance));

        /*
         * Publish the instance paths the core needs through the API service
         * holder, so the core (compiled only against the API) can resolve its
         * shader cache without referencing any loader type. The shader cache
         * lives under the hidden temp directory to keep it out of user-visible
         * instance folders.
         */
        InstancePaths.install(
                instance.root(), instance.temp().resolve("shader-cache"));

        /*
         * Connect the API registry holder to the loader's concrete implementation.
         * This allows core API subsystems and third-party plugins to access and interact
         * with registries cleanly without creating compile-time circular dependencies.
         */
        Registry.init(RegistryManager.INSTANCE);

        /*
         * Discover the built-in base plugin (the engine core) from the classpath.
         * In production it is a jar placed next to the loader; in developer mode
         * it is the strata-core classes already on the classpath. Either way it
         * appears here, and its absence is fatal — the engine cannot run without
         * its core.
         */
        ClassLoader appLoader = Thread.currentThread().getContextClassLoader();
        List<PluginContainer> builtins = PluginScanner.scanClasspath(appLoader);
        requireBasePlugin(builtins);

        /*
         * Outside developer mode every instance holds exactly one game, always
         * named "game.zip" at the instance root. In developer mode the game.zip
         * is optional: the base plugin runs directly against the working
         * directory so the engine can be launched from an IDE without packaging.
         */
        List<PluginContainer> jarPlugins;
        if (devMode && !Files.exists(FileManagerContext.get().gameZip())) {
            LOG.info("[BootstrapEngine] - Phase1 - Developer mode with no game.zip; "
                    + "booting the base plugin against the working directory.");
            activeManifest = GameManifest.developer();
            jarPlugins = List.of();
        } else {
            Path gameZipPath = FileManagerContext.get().gameZip();
            LOG.info("[BootstrapEngine] - Phase1 - Loading game from instance archive: {}", gameZipPath);
            activeManifest = loadManifestFromZip(gameZipPath);
            LOG.info("[BootstrapEngine] - Phase1 - Selected game: '{}' ({})",
                    activeManifest.gameName(), activeManifest.gameId());
            GameZipInstaller.provision(activeManifest, activeManifest.sourceZipPath());
            jarPlugins = PluginScanner.scan(FileManagerContext.get().pluginsDir());
        }

        // Combine built-in and jar plugins; the base plugin always loads first.
        List<PluginContainer> discovered = new java.util.ArrayList<>();
        discovered.addAll(builtins);
        discovered.addAll(jarPlugins);
        LOG.info("[BootstrapEngine] - Phase1 - Discovered {} plugin(s) ({} built-in, {} jar).",
                discovered.size(), builtins.size(), jarPlugins.size());

        // Build and resolve the dependency DAG — fails fast on cycles, missing
        // deps, or version-constraint violations.
        PluginGraph graph = PluginGraph.resolve(discovered, activeManifest.requiredPlugins());
        this.orderedPlugins = graph.topologicalOrder();
        LOG.info("[BootstrapEngine] - Phase1 - Load order: {}",
                orderedPlugins.stream().map(p -> p.id().toString()).toList());

        // Initialise Mixin BEFORE any plugin class is loaded.
        MixinEngine mixin = new MixinEngine();
        for (PluginContainer plugin : orderedPlugins) {
            mixin.registerConfigs(plugin);
        }
        mixin.initialise();

        /*
         * Load jar-backed plugins through the isolated Knot class loader. Built-in
         * plugins are already resolvable on the application classpath, so they are
         * not added as jars; their entrypoints are instantiated by the current
         * context loader.
         */
        this.knot = new KnotClassLoader(appLoader);
        for (PluginContainer plugin : orderedPlugins) {
            if (plugin.isBuiltin()) {
                continue;
            }
            knot.addJar(plugin);
            LOG.info("[BootstrapEngine] - Phase1 - Loaded JAR: {} ({})",
                    plugin.jarPath().getFileName(), plugin.id());
        }
        Thread.currentThread().setContextClassLoader(knot);
        loadedPlugins = orderedPlugins;

        // Fire PreLaunch entrypoints.
        LOG.info("[BootstrapEngine] - Phase1 - Firing PreLaunch entrypoints.");
        for (PluginContainer plugin : orderedPlugins) {
            plugin.invokeEntrypoints(PreLaunchEntrypoint.class, loaderFor(plugin),
                    PreLaunchEntrypoint::onPreLaunch);
        }

        // Fire Initialization entrypoints.
        LOG.info("[BootstrapEngine] - Phase1 - Firing Initialization entrypoints.");
        for (PluginContainer plugin : orderedPlugins) {
            plugin.invokeEntrypoints(InitializationEntrypoint.class, loaderFor(plugin),
                    InitializationEntrypoint::onInitialize);
        }

        // Freeze all registries — no further registration after this point.
        RegistryManager.INSTANCE.freezeAll();

        LOG.info("[BootstrapEngine] - Phase1 - Boot phase complete.");
    }

    /**
     * Selects the classloader used to instantiate a plugin's entrypoints: the
     * isolating Knot loader for jar plugins, the application classloader for
     * built-in classpath plugins.
     */
    private ClassLoader loaderFor(PluginContainer plugin) {
        return plugin.isBuiltin() ? getClass().getClassLoader() : knot;
    }

    /**
     * Verifies the built-in base plugin is present, failing fast if it is not.
     * The engine core ships as {@code strata:core}; without it there is nothing
     * to boot.
     */
    private void requireBasePlugin(List<PluginContainer> builtins) {
        boolean present = builtins.stream()
                .anyMatch(p -> BASE_PLUGIN_ID.equals(p.id().toString()));
        if (!present) {
            throw new StrataBootException(
                    "[BootstrapEngine] - Fatal - The built-in base plugin '" + BASE_PLUGIN_ID
                            + "' was not found on the classpath. The engine core jar must sit next to the "
                            + "loader (production) or strata-core must be on the classpath (developer mode).");
        }
    }

    // ===============================================================
    // Phase Client – Client Boot
    // ===============================================================

    /**
     * Fires the client entrypoint stage, handing control to the base plugin's
     * client, which creates the window, world, and renderer and enters the main
     * loop. This call blocks until the client shuts down.
     *
     * <p>A future dedicated-server launch would skip this phase entirely, keeping
     * every windowing and rendering system off the server path.
     */
    private void phaseClientBoot() {
        LOG.info("[BootstrapEngine] - Client - Firing client entrypoints.");
        for (PluginContainer plugin : orderedPlugins) {
            plugin.invokeEntrypoints(ClientEntrypoint.class, loaderFor(plugin),
                    ClientEntrypoint::onClientInitialize);
        }
        LOG.info("[BootstrapEngine] - Client - Client session ended.");
    }

    // ===============================================================
    // Phase 2 – Load
    // ===============================================================

    /**
     * Builds the virtual {@code ResourceManager} by mounting all addon
     * sources in priority order. No extraction occurs — every addon is streamed
     * from its source (zip on disk, unpacked folder, or plugin JAR entry).
     *
     * <p>Mount order (highest priority first):
     * <ol>
     * <li>External addons from instance {@code /addons}, in manifest declaration order.</li>
     * <li>Addons embedded inside plugin JARs, in plugin load order.</li>
     * </ol>
     */
    private void phase2Load() {
        LOG.info("[BootstrapEngine] - Phase2 - Beginning Load phase.");

        /*
         * The robust streaming resource system lives in strata-core. Core
         * installs it into the API-level ResourceProvider as it comes online;
         * the Loader retrieves it here through the interface and mounts the
         * addon sources it discovered, never referencing a concrete Core class.
         */
        ResourceManager rm = ResourceProvider.resourceManager();
        AddonPackFactory packFactory = ResourceProvider.addonPackFactory();

        mountExternalAddons(rm, packFactory);
        mountEmbeddedAddons(rm, packFactory);

        LOG.info("[BootstrapEngine] - Phase2 - Virtual filesystem ready. {} pack(s) mounted.",
                rm.packs().size());
        LOG.info("[BootstrapEngine] - Phase2 - Delegating data ingestion to Base Plugin.");
    }

    // ===============================================================
    // Phase 3 – Hot-Swap
    // ===============================================================

    /**
     * Unloads all addon packs and re-executes Phase 2, refreshing the virtual
     * filesystem without restarting the JVM. Expected to be called by the Base
     * Plugin in response to a reload trigger (e.g. F5 in-engine).
     */
    public void hotSwapReload() {
        LOG.info("[BootstrapEngine] - HotSwap - Reloading addon packs.");
        try {
            ResourceProvider.resourceManager().unloadAll();
        } catch (IOException e) {
            LOG.warn("[BootstrapEngine] - HotSwap - Error during unload: {}", e.getMessage());
        }
        phase2Load();
        LOG.info("[BootstrapEngine] - HotSwap - Reload complete.");
    }

    // ===============================================================
    // Addon Mounting Helpers
    // ===============================================================

    private void mountExternalAddons(ResourceManager rm, AddonPackFactory packFactory) {
        for (String addonName : activeManifest.requiredAddons()) {
            Path addonPath = FileManagerContext.get().addonsDir().resolve(addonName);

            if (!Files.exists(addonPath)) {
                // Should have been caught by GameZipInstaller — defensive check.
                throw new StrataBootException(
                        "[BootstrapEngine] - Fatal - Required addon '" + addonName
                                + "' is missing from the instance addons directory after provisioning.");
            }

            try {
                if (Files.isRegularFile(addonPath) && addonName.endsWith(".zip")) {
                    rm.addPack(packFactory.fromZip(addonPath));
                    LOG.info("[BootstrapEngine] - Phase2 - Mounted zip addon: {}", addonName);
                } else if (Files.isDirectory(addonPath)) {
                    rm.addPack(packFactory.fromFolder(addonPath));
                    LOG.info("[BootstrapEngine] - Phase2 - Mounted folder addon: {}", addonName);
                } else {
                    LOG.warn("[BootstrapEngine] - Phase2 - Skipped unrecognised addon entry: {}",
                            addonName);
                }
            } catch (IOException e) {
                throw new StrataBootException(
                        "[BootstrapEngine] - Fatal - Failed to mount addon '" + addonName + "'.", e);
            }
        }
    }

    private void mountEmbeddedAddons(ResourceManager rm, AddonPackFactory packFactory) {
        for (PluginContainer plugin : loadedPlugins) {
            var addonId = plugin.meta().embeddedAddonId();
            if (addonId == null) continue;

            try {
                rm.addPack(packFactory.fromJar(
                        plugin.jarPath(), addonId, plugin.id().toString()));
                LOG.info("[BootstrapEngine] - Phase2 - Mounted embedded addon '{}' from plugin '{}'.",
                        addonId, plugin.id());
            } catch (IOException e) {
                throw new StrataBootException(
                        "[BootstrapEngine] - Fatal - Failed to mount embedded addon from plugin '"
                                + plugin.id() + "'.", e);
            }
        }
    }

    // ===============================================================
    // Zip Manifest Loading
    // ===============================================================

    /**
     * Opens the instance's {@code game.zip} directly (via {@link GameZipView})
     * and parses its manifest.
     *
     * @param zipPath the absolute path to {@code <instance-root>/game.zip}.
     * @return the parsed {@link GameManifest}.
     * @throws StrataBootException if the zip is missing or has no manifest.
     */
    private static GameManifest loadManifestFromZip(Path zipPath) {
        if (!Files.exists(zipPath)) {
            throw new StrataBootException(
                    "[BootstrapEngine] - Fatal - No game.zip found at the instance root: "
                            + zipPath + ". Use the launcher's 'Add Game' action to install a game "
                            + "into this instance.");
        }
        try (GameZipView view = new GameZipView(zipPath)) {
            return GameManifest.parse(view.openManifest(), zipPath.getFileName().toString(), zipPath);
        } catch (IOException e) {
            throw new StrataBootException(
                    "[BootstrapEngine] - Fatal - Failed to read manifest from game zip: " + zipPath, e);
        }
    }
}