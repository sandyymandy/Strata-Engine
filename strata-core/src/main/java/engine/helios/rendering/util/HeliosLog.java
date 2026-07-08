package engine.helios.rendering.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

// ===============================================================
// HeliosLog
// ===============================================================

/**
 * Component-scoped logging facade for the Helios render engine.
 *
 * <p>{@code strata-core} cannot reach the Loader's {@code StrataLogger} (the
 * Loader depends on core, never the reverse), so Helios routes through its own
 * thin Log4j2 wrapper. The Log4j2 API is available transitively via
 * {@code strata-api}; the concrete Log4j2 runtime is supplied by the Loader.
 *
 * <p>Every emitted line follows the strict engine format:
 * <pre>
 *   [Component] - Status/Error - Detailed context or message.
 * </pre>
 * The {@code component} is bound once and prefixed onto every statement so log
 * output stays uniform and greppable across every rendering subsystem.
 */
public final class HeliosLog {

    private final String component;
    private final Logger delegate;

    private HeliosLog(String component) {
        this.component = component;
        this.delegate = LogManager.getLogger("helios." + component);
    }

    // ===============================================================
    // Factory
    // ===============================================================

    /**
     * Creates a logger bound to a subsystem component name.
     *
     * @param component the subsystem tag, e.g. {@code "Vulkan"} or {@code "Deferred"}.
     * @return a logger that prefixes {@code [component]} onto every line.
     */
    public static HeliosLog of(String component) {
        return new HeliosLog(component);
    }

    // ===============================================================
    // Emission
    // ===============================================================

    /**
     * Emits an informational line: {@code [Component] - status - message}.
     *
     * @param status  a short status token, e.g. {@code "Init"} or {@code "Ready"}.
     * @param message a Log4j2 {@code {}}-style message template.
     * @param args    template arguments.
     */
    public void status(String status, String message, Object... args) {
        delegate.info(format(status, message), args);
    }

    /**
     * Emits a warning line: {@code [Component] - status - message}.
     *
     * @param status  a short status token.
     * @param message a Log4j2 {@code {}}-style message template.
     * @param args    template arguments.
     */
    public void warn(String status, String message, Object... args) {
        delegate.warn(format(status, message), args);
    }

    /**
     * Emits an error line: {@code [Component] - Error - message}.
     *
     * @param message a Log4j2 {@code {}}-style message template.
     * @param args    template arguments.
     */
    public void error(String message, Object... args) {
        delegate.error(format("Error", message), args);
    }

    /**
     * Emits an error line with an attached throwable.
     *
     * @param message a plain description of the failure.
     * @param t       the throwable to attach.
     */
    public void error(String message, Throwable t) {
        delegate.error(format("Error", message), t);
    }

    /**
     * Emits a debug-level line: {@code [Component] - status - message}.
     *
     * @param status  a short status token.
     * @param message a Log4j2 {@code {}}-style message template.
     * @param args    template arguments.
     */
    public void debug(String status, String message, Object... args) {
        delegate.debug(format(status, message), args);
    }

    /**
     * @return {@code true} if debug logging is enabled for this component.
     */
    public boolean isDebugEnabled() {
        return delegate.isDebugEnabled();
    }

    private String format(String status, String message) {
        return "[" + component + "] - " + status + " - " + message;
    }
}
