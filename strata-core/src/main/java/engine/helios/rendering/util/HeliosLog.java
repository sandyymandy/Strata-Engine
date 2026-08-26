package engine.helios.rendering.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

// ===============================================================
// HeliosLog
// ===============================================================

/**
 * Component-scoped logging facade for the Helios render engine.
 *
 * <p>{@code strata-core} cannot reach the Loader's {@code StrataLogger} (the Loader
 * depends on core, never the reverse), so Helios routes through its own thin Log4j2
 * wrapper. The Log4j2 API is available transitively via {@code strata-api}; the concrete
 * Log4j2 runtime is supplied by the Loader.
 *
 * <p>The component becomes the logger name, which the layout prints as the source of the
 * line. It is a name rather than a class because several of these subsystems span many
 * classes and are one thing to whoever is reading: {@code Vulkan}, {@code GeomArena}.
 * Nothing is prefixed onto the message itself &mdash; the layout owns the whole prefix.
 */
public final class HeliosLog {

    private final Logger delegate;

    private HeliosLog(String component) {
        this.delegate = LogManager.getLogger("helios." + component);
    }

    /**
     * @param component the subsystem name printed as the source, e.g. {@code "Vulkan"}.
     */
    public static HeliosLog of(String component) {
        return new HeliosLog(component);
    }

    public void info(String message, Object... args) {
        delegate.info(message, args);
    }

    public void warn(String message, Object... args) {
        delegate.warn(message, args);
    }

    public void error(String message, Object... args) {
        delegate.error(message, args);
    }

    public void error(String message, Throwable t) {
        delegate.error(message, t);
    }

    public void debug(String message, Object... args) {
        delegate.debug(message, args);
    }

    public boolean isDebugEnabled() {
        return delegate.isDebugEnabled();
    }
}
