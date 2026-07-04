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

    /** Fixed name of the single game archive expected at the instance root. */
    public static final String GAME_ZIP_NAME = "game.zip";

    private static final String TEMP_DIR_NAME = ".temp";

    private final Path root;

    // ===============================================================
    // Factory
    // ===============================================================

    /**
     * Resolves the instance root from the provided CLI args array.
     *
     * @param args the raw command-line arguments.
     * @return a fully initialised {@link InstanceDirectory}.
     * @throws StrataBootException if {@code --gameInstance <path>} was not supplied.
     */
    public static InstanceDirectory resolve(String[] args) {
        Path root = null;

        for (int i = 0; i < args.length - 1; i++) {
            if (ARG_GAME_INSTANCE.equals(args[i])) {
                root = Paths.get(args[i + 1]);
                LOG.info("[InstanceDirectory] - Resolved - Instance root: {}",
                    root.toAbsolutePath());
                break;
            }
        }

        if (root == null) {
            throw new StrataBootException(
                "[InstanceDirectory] - Fatal - Missing required '" + ARG_GAME_INSTANCE
                + " <path>' argument. The loader must be launched by the StrataEngine "
                + "launcher, which always supplies the isolated instance root.");
        }

        return new InstanceDirectory(root);
    }

    private InstanceDirectory(Path root) {
        this.root = root;
        createDirectories();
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
