package engine.strata.loader.instance;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Resolves and owns all directory paths for a single-game StrataEngine
 * instance.
 *
 * <p>The launcher always spawns the loader with an explicit
 * {@code --gameInstance <path>} argument pointing at the isolated instance
 * root it created (see the launcher's Instance/InstanceManager). This class
 * no longer falls back to an OS-wide roaming directory scan — every instance
 * is one game, and the launcher owns instance creation exclusively.
 *
 * <p>All paths use {@link java.nio.file.Path} — {@code java.io.File} is never used.
 *
 * <p>The {@code .temp} directory is marked hidden on all platforms. On Windows
 * this requires an explicit {@code dos:hidden} attribute since the {@code .}
 * prefix alone does not hide files on that OS.
 */
public final class InstanceDirectory {

    private static final Logger LOG = StrataLogger.get(InstanceDirectory.class);

    /** CLI argument key supplying the isolated game instance root. */
    public static final String ARG_GAME_INSTANCE = "--gameInstance";

    /**
     * CLI flag selecting developer mode: the instance root becomes the current
     * working directory and no packaged {@code game.zip} is required. Used when
     * running the engine from an IDE or Gradle with the core on the classpath
     * rather than installed as a jar.
     */
    public static final String ARG_DEV = "--dev";

    /** Fixed name of the single game archive expected at the instance root. */
    public static final String GAME_ZIP_NAME = "game.zip";

    private static final String TEMP_DIR_NAME = ".temp";

    private final Path root;
    private final boolean devMode;

    // ===============================================================
    // Factory
    // ===============================================================

    /**
     * Resolves the instance root from the provided CLI args.
     *
     * <p>In normal operation the launcher supplies {@code --gameInstance <path>}
     * pointing at the isolated instance root it created. In developer mode
     * ({@code --dev}) the current working directory becomes the instance root, so
     * the engine can be launched straight from an IDE or Gradle without the
     * launcher provisioning an instance first.
     *
     * @param args the raw command-line arguments.
     * @return a fully initialised {@link InstanceDirectory}.
     * @throws StrataBootException if neither {@code --gameInstance <path>} nor
     *                             {@code --dev} was supplied.
     */
    public static InstanceDirectory resolve(String[] args) {
        boolean dev = false;
        Path root = null;

        for (int i = 0; i < args.length; i++) {
            if (ARG_DEV.equals(args[i])) {
                dev = true;
            } else if (ARG_GAME_INSTANCE.equals(args[i]) && i + 1 < args.length) {
                root = Paths.get(args[i + 1]);
            }
        }

        if (root == null && dev) {
            /*
             * Developer mode nests the instance under a 'run' subfolder of the
             * working directory rather than using the working directory itself.
             * This keeps the generated instance layout (.temp, plugins, configs)
             * out of the project workspace, mirroring the conventional 'run'
             * directory of modding toolchains.
             */
            root = Paths.get("run").toAbsolutePath();
            LOG.info("[InstanceDirectory] - Dev - Developer mode; instance root is the "
                    + "'run' directory: {}", root);
        }

        if (root == null) {
            throw new StrataBootException(
                "[InstanceDirectory] - Fatal - Missing required '" + ARG_GAME_INSTANCE
                + " <path>' argument (or '" + ARG_DEV + "' for developer mode). The loader "
                + "must be launched by the StrataEngine launcher, which supplies the isolated "
                + "instance root.");
        }

        LOG.info("[InstanceDirectory] - Resolved - Instance root: {}", root.toAbsolutePath());
        return new InstanceDirectory(root, dev);
    }

    private InstanceDirectory(Path root, boolean devMode) {
        this.root = root;
        this.devMode = devMode;
        createDirectories();
    }

    /** @return {@code true} if the loader was started in developer mode. */
    public boolean isDevMode() {
        return devMode;
    }

    // ===============================================================
    // Directory Accessors
    // ===============================================================

    /** @return the instance root directory. */
    public Path root()    { return root; }

    /**
     * @return the single {@code game.zip} archive at the instance root.
     *         Every instance holds exactly one game — the legacy
     *         {@code /games} subfolder no longer exists.
     */
    public Path gameZip() { return root.resolve(GAME_ZIP_NAME); }

    /** @return directory containing plugin JARs for this instance's game. */
    public Path plugins() { return root.resolve("plugins"); }

    /** @return directory containing add-on folders or zips. */
    public Path addons()  { return root.resolve("addons"); }

    /** @return directory containing per-game save data. */
    public Path saves()   { return root.resolve("saves"); }

    /** @return directory containing engine and plugin configuration files. */
    public Path configs() { return root.resolve("configs"); }

    /**
     * Returns the hidden temp directory used for transient engine operations.
     * Hidden on all platforms — the {@code .} prefix covers Unix/macOS;
     * the {@code dos:hidden} attribute is applied explicitly on Windows.
     *
     * @return the hidden {@code .temp} directory {@link Path}.
     */
    public Path temp()    { return root.resolve(TEMP_DIR_NAME); }

    // ===============================================================
    // Initialisation
    // ===============================================================

    private void createDirectories() {
        Path[] dirs = { root, plugins(), addons(), saves(), configs() };
        for (Path dir : dirs) {
            createDir(dir, false);
        }
        // Temp is created separately so we can mark it hidden.
        createDir(temp(), true);
        LOG.info("[InstanceDirectory] - Ready - All instance directories verified.");
    }

    private void createDir(Path dir, boolean hidden) {
        try {
            boolean existed = Files.exists(dir);
            Files.createDirectories(dir);

            if (hidden && !existed) {
                applyHiddenAttribute(dir);
            }
        } catch (IOException e) {
            throw new StrataBootException(
                "[InstanceDirectory] - Fatal - Failed to create directory: " + dir, e);
        }
    }

    private static void applyHiddenAttribute(Path dir) {
        // The '.' prefix handles Unix/macOS. On Windows we must set the attribute explicitly.
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) return;

        try {
            Files.setAttribute(dir, "dos:hidden", true);
            LOG.debug("[InstanceDirectory] - Hidden - Applied dos:hidden to: {}", dir);
        } catch (IOException e) {
            // Non-fatal — the directory still works, it just won't be visually hidden.
            LOG.warn("[InstanceDirectory] - Warning - Could not apply dos:hidden to '{}': {}",
                dir, e.getMessage());
        }
    }

}
