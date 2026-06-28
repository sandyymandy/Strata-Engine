//==============================
// StrataLogger
//==============================
package dev.strata.loader.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/*
 * Thin factory wrapper around Log4j2.
 *
 * Using a central factory ensures consistent logger naming across the Loader
 * and makes it easy to swap the underlying implementation in tests.
 */
public final class StrataLogger {

    private StrataLogger() {}

    //==============================
    // Factory Methods
    //==============================

    /* Returns a logger named after the given class. */
    public static Logger get(Class<?> clazz) {
        return LogManager.getLogger(clazz);
    }

    /* Returns a logger with an explicit name, for subsystems without a single owning class. */
    public static Logger get(String name) {
        return LogManager.getLogger(name);
    }
}
