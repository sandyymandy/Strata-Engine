package engine.strata.loader.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Thin factory wrapper around Log4j2.
 *
 * <p>Using a central factory ensures consistent logger naming across the
 * Loader and makes the underlying implementation trivially swappable in tests.
 */
public final class StrataLogger {

    private StrataLogger() {}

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
