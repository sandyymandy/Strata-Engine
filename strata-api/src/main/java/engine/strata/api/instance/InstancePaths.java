package engine.strata.api.instance;

import java.nio.file.Path;

// ===============================================================
// InstancePaths
// ===============================================================

/**
 * A minimal service holder exposing the active instance's directory paths to
 * code that must not depend on the loader.
 *
 * <p>The loader owns instance-directory resolution, but the engine core &mdash;
 * loaded as a plugin and compiled only against the API &mdash; needs a few of
 * those paths, such as where to cache compiled shaders. Rather than leak a
 * loader type across the boundary, the loader installs the resolved paths here
 * during boot and the core reads them through this API surface, exactly as it
 * reads the streaming resource system through {@code ResourceProvider}.
 *
 * <p>Paths use {@link java.nio.file.Path} throughout; no path or separator is
 * ever expressed as a raw string.
 */
public final class InstancePaths {

    /** Instance-relative directory every world's save data lives under. */
    private static final String SAVES_DIRECTORY = "saves";

    /** Instance-relative directory engine and plugin configuration lives under. */
    private static final String CONFIGS_DIRECTORY = "configs";

    private static volatile Path root;
    private static volatile Path shaderCache;
    private static volatile Path saves;
    private static volatile Path configs;

    private InstancePaths() {
    }

    /**
     * Installs the resolved instance paths, deriving the saves directory from the
     * instance root. Called once by the loader during boot before any plugin
     * entrypoint that needs them runs.
     *
     * @param root        the instance root directory.
     * @param shaderCache the directory compiled shader SPIR-V is cached under.
     */
    public static void install(Path root, Path shaderCache) {
        install(root, shaderCache, root == null ? null : root.resolve(SAVES_DIRECTORY));
    }

    /**
     * Installs the resolved instance paths with an explicit saves directory, for a
     * host that keeps world data somewhere other than under the instance root.
     *
     * @param root        the instance root directory.
     * @param shaderCache the directory compiled shader SPIR-V is cached under.
     * @param saves       the directory world save folders live under.
     */
    public static void install(Path root, Path shaderCache, Path saves) {
        InstancePaths.root = root;
        InstancePaths.shaderCache = shaderCache;
        InstancePaths.saves = saves;
        InstancePaths.configs = root == null ? null : root.resolve(CONFIGS_DIRECTORY);
    }

    /**
     * @return the instance root directory.
     * @throws IllegalStateException if called before the loader installed paths.
     */
    public static Path root() {
        return require(root, "root");
    }

    /**
     * @return the shader cache directory.
     * @throws IllegalStateException if called before the loader installed paths.
     */
    public static Path shaderCache() {
        return require(shaderCache, "shaderCache");
    }

    /**
     * @return the directory world save folders live under. Not created here &mdash;
     *         the persistence layer creates a world's folder when it first opens it.
     * @throws IllegalStateException if called before the loader installed paths.
     */
    public static Path saves() {
        return require(saves, "saves");
    }

    /**
     * @return the directory engine and plugin configuration lives under. Created by the
     *         loader when it resolves the instance, so a config file written here lands
     *         in a directory that already exists.
     * @throws IllegalStateException if called before the loader installed paths.
     */
    public static Path configs() {
        return require(configs, "configs");
    }

    private static Path require(Path value, String name) {
        if (value == null) {
            throw new IllegalStateException(
                    "Instance path '" + name + "' was requested before "
                            + "the loader installed it. Paths are available only after boot begins.");
        }
        return value;
    }
}
