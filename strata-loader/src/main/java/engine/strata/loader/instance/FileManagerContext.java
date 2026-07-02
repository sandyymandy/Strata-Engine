package engine.strata.loader.instance;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

/**
 * Holds and provides access to the active {@link FileManager} implementation.
 *
 * <p>The active implementation is bound exactly once at boot via
 * {@link #init(FileManager)} — typically with a {@link LocalFileManager} for
 * both graphical-client and headless-server deployments. Any other environment
 * (e.g. integration tests, plugin sandboxes) can bind a different implementation
 * by calling {@link #init(FileManager)} with its own instance before boot runs.
 *
 * <p>After initialisation, every part of the engine retrieves the active
 * {@link FileManager} via {@link #get()} rather than holding a static or
 * injected field directly. This keeps the system open for replacement while
 * keeping access simple at the call site.
 *
 * <p>Usage:
 * <pre>{@code
 * // At boot (BootstrapEngine):
 * FileManagerContext.init(new LocalFileManager(instanceDirectory));
 *
 * // Anywhere else:
 * Path plugins = FileManagerContext.get().pluginsDir();
 * }</pre>
 */
public final class FileManagerContext {

    private static final Logger LOG = StrataLogger.get(FileManagerContext.class);

    private static volatile FileManager active;

    private FileManagerContext() {}

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Binds the active {@link FileManager} implementation. Must be called
     * exactly once before any other code calls {@link #get()}.
     *
     * @param fileManager the implementation to bind; must not be {@code null}.
     * @throws StrataBootException if called more than once.
     */
    public static void init(FileManager fileManager) {
        if (active != null) {
            throw new StrataBootException(
                "[FileManagerContext] - Fatal - init() called more than once. "
                + "The FileManager is bound once at boot and must not be replaced at runtime.");
        }
        if (fileManager == null) {
            throw new StrataBootException(
                "[FileManagerContext] - Fatal - FileManager implementation must not be null.");
        }
        active = fileManager;
        LOG.info("[FileManagerContext] - Bound - Active implementation: {}",
            fileManager.getClass().getSimpleName());
    }

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * Returns the active {@link FileManager} implementation.
     *
     * @return the bound {@link FileManager}; never {@code null}.
     * @throws IllegalStateException if called before {@link #init(FileManager)}.
     */
    public static FileManager get() {
        if (active == null) {
            throw new IllegalStateException(
                "[FileManagerContext] - Error - FileManager has not been initialised. "
                + "Ensure FileManagerContext.init() is called during boot before any "
                + "component attempts to resolve paths.");
        }
        return active;
    }
}
