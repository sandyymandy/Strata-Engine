package engine.strata.loader;

import engine.strata.api.entrypoint.InitializationEntrypoint;
import engine.strata.api.entrypoint.PreLaunchEntrypoint;
import engine.strata.loader.classloader.KnotClassLoader;
import engine.strata.loader.instance.FileManagerContext;
import engine.strata.loader.instance.GameSelector;
import engine.strata.loader.instance.GameZipInstaller;
import engine.strata.loader.instance.InstanceDirectory;
import engine.strata.loader.instance.LocalFileManager;
import engine.strata.loader.mixin.MixinEngine;
import engine.strata.loader.plugin.GameManifest;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.plugin.PluginGraph;
import engine.strata.loader.plugin.PluginScanner;
import engine.strata.loader.registry.RegistryManager;
import engine.strata.loader.resource.EngineResourceManager;
import engine.strata.loader.resource.FolderAddonPack;
import engine.strata.loader.resource.GameZipView;
import engine.strata.loader.resource.JarAddonPack;
import engine.strata.loader.resource.ZipAddonPack;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Orchestrates the full three-phase boot sequence.
 *
 * <h2>Launcher Handoff</h2>
 * <p>The graphical launcher selects a game and spawns the loader JVM with
 * the following arguments:
 * <ul>
 *   <li>{@code --gameDir <path>} — the instance root directory.</li>
 *   <li>{@code --gameZip <path>} — the absolute path to the selected game's
 *       {@code .zip} file. When present the loader skips the full games
 *       directory scan and opens the zip directly.</li>
 *   <li>{@code --game <namespace:path>} — optional fallback selector used
 *       when launching without a zip path (dev mode, unpacked game folder).</li>
 * </ul>
 *
 * <h2>Boot Phases</h2>
 * <ul>
 *   <li><b>Phase 1 – Boot:</b> Resolve instance → bind {@link FileManagerContext} →
 *       resolve the game manifest (from zip or scan) → provision missing
 *       plugins/addons from the game zip → scan plugins → build dependency DAG
 *       → init Mixin → load JARs via {@link KnotClassLoader} → fire entrypoints
 *       → freeze registries.</li>
 *   <li><b>Phase 2 – Load:</b> Build the virtual {@link EngineResourceManager}
 *       by mounting all addon sources in priority order. No files are extracted —
 *       everything is streamed directly from zips, folders, or plugin JARs.</li>
 *   <li><b>Phase 3 – Hot-Swap:</b> Unloads all packs and re-executes Phase 2.
 *       Triggered externally (e.g. F5 in-engine) via {@link #hotSwapReload()}.</li>
 * </ul>
 */
public final class BootstrapEngine {

    private static final Logger LOG = StrataLogger.get(BootstrapEngine.class);

    /** CLI arg supplied by the launcher — absolute path to the selected game zip. */
    private static final String ARG_GAME_ZIP = "--gameZip";

    private final String[] args;

    /** Held across phases so Phase 3 can re-run Phase 2 without re-parsing. */
    private List<PluginContainer> loadedPlugins;
    private GameManifest          activeManifest;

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

        // Resolve the instance directory then bind a LocalFileManager immediately.
        // All path access goes through FileManagerContext.get() from this point on.
        InstanceDirectory instance = InstanceDirectory.resolve(args);
        FileManagerContext.init(new LocalFileManager(instance));

        // Resolve the active game manifest.
        // Fast path: if the launcher supplied --gameZip, open that zip directly
        // without scanning the entire games directory.
        // Slow path: scan /games for zips and unpacked folders (dev/manual installs).
        Path gameZipPath = parseArg(ARG_GAME_ZIP);
        if (gameZipPath != null) {
            LOG.info("[BootstrapEngine] - Phase1 - Loading game directly from zip: {}", gameZipPath);
            activeManifest = loadManifestFromZip(gameZipPath);
        } else {
            List<GameManifest> allGames = GameSelector.discoverAll();
            activeManifest = GameSelector.select(allGames, args);
        }

        LOG.info("[BootstrapEngine] - Phase1 - Selected game: '{}' ({})",
            activeManifest.gameName(), activeManifest.gameId());

        // Provision any plugins or addons declared in the manifest but not yet
        // installed in the instance. Only copies missing files from the game zip —
        // nothing is extracted wholesale.
        GameZipInstaller.provision(activeManifest, activeManifest.sourceZipPath());

        // Scan the instance /plugins directory for plugin JARs.
        List<PluginContainer> discovered =
            PluginScanner.scan(FileManagerContext.get().pluginsDir());
        LOG.info("[BootstrapEngine] - Phase1 - Discovered {} plugin(s).", discovered.size());

        // Build and resolve the dependency DAG — fails fast on cycles, missing
        // deps, or version-constraint violations.
        PluginGraph graph = PluginGraph.resolve(discovered, activeManifest.requiredPlugins());
        List<PluginContainer> ordered = graph.topologicalOrder();
        LOG.info("[BootstrapEngine] - Phase1 - Load order: {}",
            ordered.stream().map(p -> p.id().toString()).toList());

        // Initialise Mixin BEFORE any plugin class is loaded.
        MixinEngine mixin = new MixinEngine();
        for (PluginContainer plugin : ordered) {
            mixin.registerConfigs(plugin);
        }
        mixin.initialise();

        // Load all plugin JARs through the isolated Knot class loader.
        KnotClassLoader knot = new KnotClassLoader(
            Thread.currentThread().getContextClassLoader());
        for (PluginContainer plugin : ordered) {
            knot.addJar(plugin);
            LOG.info("[BootstrapEngine] - Phase1 - Loaded JAR: {} ({})",
                plugin.jarPath().getFileName(), plugin.id());
        }
        Thread.currentThread().setContextClassLoader(knot);
        loadedPlugins = knot.loadedPlugins();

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

        // Freeze all registries — no further registration after this point.
        RegistryManager.INSTANCE.freezeAll();

        LOG.info("[BootstrapEngine] - Phase1 - Boot phase complete.");
    }

    // ===============================================================
    // Phase 2 – Load
    // ===============================================================

    /**
     * Builds the virtual {@link EngineResourceManager} by mounting all addon
     * sources in priority order. No extraction occurs — every addon is streamed
     * from its source (zip on disk, unpacked folder, or plugin JAR entry).
     *
     * <p>Mount order (highest priority first):
     * <ol>
     *   <li>External addons from instance {@code /addons}, in manifest declaration order.</li>
     *   <li>Addons embedded inside plugin JARs, in plugin load order.</li>
     * </ol>
     */
    private void phase2Load() {
        LOG.info("[BootstrapEngine] - Phase2 - Beginning Load phase.");

        EngineResourceManager rm = EngineResourceManager.INSTANCE;

        mountExternalAddons(rm);
        mountEmbeddedAddons(rm);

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
            EngineResourceManager.INSTANCE.unloadAll();
        } catch (IOException e) {
            LOG.warn("[BootstrapEngine] - HotSwap - Error during unload: {}", e.getMessage());
        }
        phase2Load();
        LOG.info("[BootstrapEngine] - HotSwap - Reload complete.");
    }

    // ===============================================================
    // Addon Mounting Helpers
    // ===============================================================

    private void mountExternalAddons(EngineResourceManager rm) {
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
                    rm.addPack(new ZipAddonPack(addonPath));
                    LOG.info("[BootstrapEngine] - Phase2 - Mounted zip addon: {}", addonName);
                } else if (Files.isDirectory(addonPath)) {
                    rm.addPack(new FolderAddonPack(addonPath));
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

    private void mountEmbeddedAddons(EngineResourceManager rm) {
        for (PluginContainer plugin : loadedPlugins) {
            var addonId = plugin.meta().embeddedAddonId();
            if (addonId == null) continue;

            try {
                JarAddonPack pack = new JarAddonPack(
                    plugin.jarPath(), addonId, plugin.id().toString());
                rm.addPack(pack);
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
    // CLI Helpers
    // ===============================================================

    /**
     * Parses a single named CLI argument value from the args array.
     * Returns {@code null} if the argument is not present.
     *
     * @param argName the argument name including the leading {@code --}.
     * @return the value string following the argument name, or {@code null}.
     */
    private Path parseArg(String argName) {
        for (int i = 0; i < args.length - 1; i++) {
            if (argName.equals(args[i])) return Paths.get(args[i + 1]);
        }
        return null;
    }

    // ===============================================================
    // Zip Manifest Loading
    // ===============================================================

    /**
     * Opens a game zip directly (via {@link GameZipView}) and parses its
     * manifest, used when the launcher supplies {@code --gameZip} rather
     * than requiring a full directory scan.
     *
     * @param zipPath the absolute path to the game zip.
     * @return the parsed {@link GameManifest}.
     * @throws StrataBootException if the zip cannot be opened or has no manifest.
     */
    private static GameManifest loadManifestFromZip(Path zipPath) {
        if (!Files.exists(zipPath)) {
            throw new StrataBootException(
                "[BootstrapEngine] - Fatal - Game zip supplied via --gameZip does not exist: "
                + zipPath);
        }
        try (GameZipView view = new GameZipView(zipPath)) {
            return GameManifest.parse(view.openManifest(), zipPath.getFileName().toString(), zipPath);
        } catch (IOException e) {
            throw new StrataBootException(
                "[BootstrapEngine] - Fatal - Failed to read manifest from game zip: " + zipPath, e);
        }
    }
}
