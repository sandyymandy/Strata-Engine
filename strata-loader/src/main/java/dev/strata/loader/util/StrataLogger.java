package dev.strata.loader.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Thin factory wrapper around Log4j2.
 *
 * <p>Using a central factory lets us swap the underlying implementation
 * (e.g. in tests) and ensures consistent logger naming across the Loader.
 */
public final class StrataLogger {

    private StrataLogger() {
    }

    /**
     * Returns a logger named after {@code clazz}.
     *
     * @param clazz the class requesting a logger.
     * @return a Log4j2 {@link Logger}.
     */
    public static Logger get(Class<?> clazz) {
        return LogManager.getLogger(clazz);
    }

    /**
     * Returns a logger with an explicit name (useful for subsystems that
     * don't map neatly to a single class).
     *
     * @param name the logger name.
     */
    public static Logger get(String name) {
        return LogManager.getLogger(name);
    }
}
