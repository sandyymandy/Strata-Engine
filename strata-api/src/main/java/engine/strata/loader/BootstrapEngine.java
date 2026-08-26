package engine.strata.loader;

import engine.strata.api.content.Content;
import engine.strata.api.entrypoint.ClientEntrypoint;
import engine.strata.api.entrypoint.InitializationEntrypoint;
import engine.strata.api.entrypoint.PreLaunchEntrypoint;
import engine.strata.api.entrypoint.ServerEntrypoint;
import engine.strata.api.event.EventFactory;
import engine.strata.api.environment.Environment;
import engine.strata.api.instance.InstancePaths;
import engine.strata.api.plugin.Plugins;
import engine.strata.api.registry.Registry;
import engine.strata.api.resource.AddonPackFactory;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.loader.access.AccessWidener;
import engine.strata.loader.classloader.KnotClassLoader;
import engine.strata.loader.instance.FileManagerContext;
import engine.strata.loader.instance.GameZipInstaller;
import engine.strata.loader.instance.InstanceDirectory;
import engine.strata.loader.instance.LocalFileManager;
import engine.strata.loader.mixin.MixinEngine;
import engine.strata.loader.plugin.GameManifest;
import engine.strata.loader.plugin.LoadedPlugins;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.plugin.PluginGraph;
import engine.strata.loader.plugin.PluginScanner;
import engine.strata.loader.registry.RegistryManager;
import engine.strata.loader.resource.GameZipView;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * <li>{@code --server} — boot headless: no window and no renderer, ending in the
 * server stage rather than the client one.</li>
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

    /**
     * CLI flag selecting a headless server rather than a client.
     *
     * <p>The only thing it changes is the environment and which terminal stage fires.
     * Everything before that — the instance, the plugins, Mixin, the registries, the
     * mounted addons — is the same boot, and a second path through any of it would be a
     * second path to keep in step.
     */
    private static final String ARG_SERVER = "--server";

    private final String[] args;
    private final boolean  headless;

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
        this.headless = List.of(args).contains(ARG_SERVER);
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
        if (headless) {
            phaseServerBoot();
        } else {
            phaseClientBoot();
        }
        LOG.info("StrataEngine Loader boot finished.");
    }

    // ===============================================================
    // Phase 1 – Boot
    // ===============================================================

    private void phase1Boot() {
        LOG.info("Beginning Boot phase.");

        // Resolve the instance directory then bind a LocalFileManager immediately.
        // All path access goes through FileManagerContext.get() from this point on.
        InstanceDirectory instance = InstanceDirectory.resolve(args);
        this.devMode = instance.isDevMode();
        FileManagerContext.init(new LocalFileManager(instance));

        // Settled before anything can ask, and before any plugin class is loaded.
        Environment.install(headless ? Environment.SERVER : Environment.CLIENT);
        LOG.info("Running as {}.", Environment.current());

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
            LOG.info("Developer mode with no game.zip; "
                    + "booting the base plugin against the working directory.");
            activeManifest = GameManifest.developer();
            jarPlugins = List.of();
        } else {
            Path gameZipPath = FileManagerContext.get().gameZip();
            LOG.info("Loading game from instance archive: {}", gameZipPath);
            activeManifest = loadManifestFromZip(gameZipPath);
            LOG.info("Selected game: '{}' ({})",
                    activeManifest.gameName(), activeManifest.gameId());
            GameZipInstaller.provision(activeManifest, activeManifest.sourceZipPath());
            jarPlugins = PluginScanner.scan(FileManagerContext.get().pluginsDir());
        }

        // Combine built-in and jar plugins; the base plugin always loads first.
        List<PluginContainer> discovered = new ArrayList<>();
        discovered.addAll(builtins);
        discovered.addAll(jarPlugins);
        LOG.info("Discovered {} plugin(s) ({} built-in, {} jar).",
                discovered.size(), builtins.size(), jarPlugins.size());

        // Build and resolve the dependency DAG — fails fast on cycles, missing
        // deps, or version-constraint violations.
        PluginGraph graph = PluginGraph.resolve(discovered, activeManifest.requiredPlugins());
        this.orderedPlugins = graph.topologicalOrder();
        LOG.info("Load order: {}",
                orderedPlugins.stream().map(p -> p.id().toString()).toList());

        /*
         * The Knot loader is built first, and holds every plugin's classes before Mixin
         * starts. Both halves of that are load-bearing: Mixin offers its transformer
         * during the bootstrap and the service publishes it to the live loader, so the
         * loader must exist by then, and each mixin config is read back out of the jar
         * that declared it.
         */
        this.knot = new KnotClassLoader(appLoader);
        for (PluginContainer plugin : orderedPlugins) {
            if (plugin.isBuiltin()) {
                knot.addBuiltin(plugin, appLoader);
                continue;
            }
            knot.addJar(plugin);
            LOG.info("Loaded JAR: {} ({})",
                    plugin.jarPath().getFileName(), plugin.id());
        }
        Thread.currentThread().setContextClassLoader(knot);

        installAccessWideners();

        /*
         * Publish what resolved before any plugin class runs, so the first entrypoint can
         * already ask what else is loaded. It is built from the resolved order, so there
         * is no moment at which an addon can see half a picture.
         */
        Plugins.install(new LoadedPlugins(orderedPlugins, devMode, knot));

        // Initialise Mixin BEFORE any plugin class is loaded.
        MixinEngine mixin = new MixinEngine();
        for (PluginContainer plugin : orderedPlugins) {
            mixin.registerConfigs(plugin);
        }
        mixin.initialise();

        loadedPlugins = orderedPlugins;

        /*
         * Entrypoints are instantiated through the Knot loader for every plugin, the
         * built-in base plugin included. Using the application loader for a built-in
         * would define its classes a second time, untransformed, and hand the boot that
         * copy.
         */
        LOG.info("Firing PreLaunch entrypoints.");
        for (PluginContainer plugin : orderedPlugins) {
            plugin.invokeEntrypoints(PreLaunchEntrypoint.class, knot,
                    PreLaunchEntrypoint::onPreLaunch);
        }

        // Fire Initialization entrypoints.
        LOG.info("Firing Initialization entrypoints.");
        for (PluginContainer plugin : orderedPlugins) {
            plugin.invokeEntrypoints(InitializationEntrypoint.class, knot,
                    InitializationEntrypoint::onInitialize);
        }

        /*
         * Close the content and listener boundaries together: no registration and
         * no new event listeners past this point. Both are fixed here so numeric
         * ids and listener invocation order are settled before any world, save
         * file, or connection can depend on them.
         */
        RegistryManager.INSTANCE.freezeAll();
        EventFactory.closeRegistration();
        LOG.info("Event listener registration closed.");

        LOG.info("Boot phase complete.");
    }

    /**
     * Reads every declared access widener into one, before the first class loads.
     *
     * <p>They are merged rather than applied in turn because access is a property of a
     * class, not of whoever asked: two plugins widening the same class both get what they
     * asked for, and neither can narrow what the other opened.
     */
    private void installAccessWideners() {
        AccessWidener widener = new AccessWidener();
        for (PluginContainer plugin : orderedPlugins) {
            String declared = plugin.meta().accessWidener();
            if (declared.isEmpty()) {
                continue;
            }
            try (InputStream in = knot.getResourceAsStream(declared)) {
                if (in == null) {
                    throw new StrataBootException(
                            "Plugin '" + plugin.id() + "' declares access widener '"
                                    + declared + "', which is not in its jar.");
                }
                widener.read(new InputStreamReader(in, StandardCharsets.UTF_8), declared);
                LOG.info("Read access widener '{}' from plugin '{}'.", declared, plugin.id());
            } catch (IOException e) {
                throw new StrataBootException(
                        "Failed reading access widener '" + declared + "' from plugin '"
                                + plugin.id() + "'.", e);
            }
        }
        if (!widener.isEmpty()) {
            knot.setAccessWidener(widener);
        }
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
                    "The built-in base plugin '" + BASE_PLUGIN_ID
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
     */
    private void phaseClientBoot() {
        LOG.info("Firing client entrypoints.");
        for (PluginContainer plugin : orderedPlugins) {
            plugin.invokeEntrypoints(ClientEntrypoint.class, knot,
                    ClientEntrypoint::onClientInitialize);
        }
        LOG.info("Client session ended.");
    }

    // ===============================================================
    // Phase Server – Headless Boot
    // ===============================================================

    /**
     * Fires the server entrypoint stage, handing control to the base plugin's server,
     * which opens a world, listens for players and ticks until stopped. This call blocks
     * until it does.
     *
     * <p>The client stage never fires here, which is what keeps windowing, rendering and
     * input off this path entirely rather than merely unused on it.
     */
    private void phaseServerBoot() {
        LOG.info("Firing server entrypoints.");
        for (PluginContainer plugin : orderedPlugins) {
            plugin.invokeEntrypoints(ServerEntrypoint.class, knot,
                    ServerEntrypoint::onServerInitialize);
        }
        LOG.info("Server session ended.");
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
        LOG.info("Beginning Load phase.");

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

        /*
         * What is mounted decides what exists, so anything read against the previous set
         * of packs is forgotten here rather than at the next ask.
         */
        Content.clear();

        LOG.info("Virtual filesystem ready. {} pack(s) mounted, {} content type(s) declared.",
                rm.packs().size(), Content.types().size());
        LOG.info("Delegating data ingestion to Base Plugin.");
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
        LOG.info("Reloading addon packs.");
        try {
            ResourceProvider.resourceManager().unloadAll();
        } catch (IOException e) {
            LOG.warn("Error during unload: {}", e.getMessage());
        }
        phase2Load();
        LOG.info("Reload complete.");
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
                        "Required addon '" + addonName
                                + "' is missing from the instance addons directory after provisioning.");
            }

            try {
                if (Files.isRegularFile(addonPath) && addonName.endsWith(".zip")) {
                    rm.addPack(packFactory.fromZip(addonPath));
                    LOG.info("Mounted zip addon: {}", addonName);
                } else if (Files.isDirectory(addonPath)) {
                    rm.addPack(packFactory.fromFolder(addonPath));
                    LOG.info("Mounted folder addon: {}", addonName);
                } else {
                    LOG.warn("Skipped unrecognised addon entry: {}",
                            addonName);
                }
            } catch (IOException e) {
                throw new StrataBootException(
                        "Failed to mount addon '" + addonName + "'.", e);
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
                LOG.info("Mounted embedded addon '{}' from plugin '{}'.",
                        addonId, plugin.id());
            } catch (IOException e) {
                throw new StrataBootException(
                        "Failed to mount embedded addon from plugin '"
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
                    "No game.zip found at the instance root: "
                            + zipPath + ". Use the launcher's 'Add Game' action to install a game "
                            + "into this instance.");
        }
        try (GameZipView view = new GameZipView(zipPath)) {
            return GameManifest.parse(view.openManifest(), zipPath.getFileName().toString(), zipPath);
        } catch (IOException e) {
            throw new StrataBootException(
                    "Failed to read manifest from game zip: " + zipPath, e);
        }
    }
}