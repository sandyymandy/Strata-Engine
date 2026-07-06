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

    private static volatile Path root;
    private static volatile Path shaderCache;

    private InstancePaths() {
    }

    /**
     * Installs the resolved instance paths. Called once by the loader during boot
     * before any plugin entrypoint that needs them runs.
     *
     * @param root        the instance root directory.
     * @param shaderCache the directory compiled shader SPIR-V is cached under.
     */
    public static void install(Path root, Path shaderCache) {
        InstancePaths.root = root;
        InstancePaths.shaderCache = shaderCache;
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

    private static Path require(Path value, String name) {
        if (value == null) {
            throw new IllegalStateException(
                    "[InstancePaths] - Error - Instance path '" + name + "' was requested before "
                            + "the loader installed it. Paths are available only after boot begins.");
        }
        return value;
    }
}
