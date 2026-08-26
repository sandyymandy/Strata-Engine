package engine.strata.common.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CoreLogger
// ===============================================================

/**
 * Thin Log4j2 factory for {@code strata-core} infrastructure.
 *
 * <p>The Loader owns {@code StrataLogger}, but Core cannot depend on the Loader
 * (the dependency arrow points Loader &rarr; Core), so Core routes its
 * non-rendering infrastructure &mdash; such as the robust resource system
 * &mdash; through this equivalent factory. The Log4j2 API is available
 * transitively via {@code strata-api}; the concrete runtime is supplied at
 * launch by the Loader.
 *
 * <p>Rendering subsystems use {@code engine.helios.util.HeliosLog} instead; this
 * factory is for the general Core services that sit beneath the render engine.
 */
public final class CoreLogger {

    private CoreLogger() {
    }

    // ===============================================================
    // Factory Methods
    // ===============================================================

    /**
     * Returns a {@link Logger} named after the given class.
     *
     * @param clazz the class requesting a logger.
     * @return a Log4j2 {@link Logger}.
     */
    public static Logger get(Class<?> clazz) {
        return LogManager.getLogger(clazz);
    }

    /**
     * Returns a {@link Logger} with an explicit name, for subsystems that do
     * not map neatly to a single class.
     *
     * @param name the logger name.
     * @return a Log4j2 {@link Logger}.
     */
    public static Logger get(String name) {
        return LogManager.getLogger(name);
    }
}
