package engine.strata.loader.mixin.service;

import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;
import org.spongepowered.asm.logging.ILogger;
import org.spongepowered.asm.logging.Level;

// ===============================================================
// StrataMixinLogger
// ===============================================================

/**
 * Adapts Mixin's {@link ILogger} onto the engine's Log4j2 logging so Mixin's
 * diagnostics flow through the same pipeline and format as the rest of the
 * loader.
 *
 * <p>Mixin requests a logger per category from the service; each is wrapped here
 * over a {@link Logger} obtained from {@link StrataLogger}. Mixin's {@link Level}
 * is mapped onto the corresponding Log4j level, and its parameterised and
 * throwable-bearing overloads are forwarded directly, preserving Mixin's own
 * {@code {}} placeholder substitution.
 */
public final class StrataMixinLogger implements ILogger {

    private final String id;
    private final Logger logger;

    // ===============================================================
    // Construction
    // ===============================================================

    StrataMixinLogger(String id) {
        this.id = id;
        this.logger = StrataLogger.get("Mixin/" + id);
    }

    // ===============================================================
    // Identity
    // ===============================================================

    @Override
    public String getId() {
        return id;
    }

    @Override
    public String getType() {
        return "Strata Mixin Logger";
    }

    // ===============================================================
    // Catching / Throwing
    // ===============================================================

    @Override
    public void catching(Level level, Throwable t) {
        log(level, "Caught exception", t);
    }

    @Override
    public void catching(Throwable t) {
        catching(Level.DEBUG, t);
    }

    @Override
    public <T extends Throwable> T throwing(T t) {
        logger.error("[Mixin] - Throwing - {}", t.toString(), t);
        return t;
    }

    // ===============================================================
    // Levelled Logging
    // ===============================================================

    @Override
    public void debug(String message, Object... params) {
        logger.debug(message, params);
    }

    @Override
    public void debug(String message, Throwable t) {
        logger.debug(message, t);
    }

    @Override
    public void error(String message, Object... params) {
        logger.error(message, params);
    }

    @Override
    public void error(String message, Throwable t) {
        logger.error(message, t);
    }

    @Override
    public void fatal(String message, Object... params) {
        logger.fatal(message, params);
    }

    @Override
    public void fatal(String message, Throwable t) {
        logger.fatal(message, t);
    }

    @Override
    public void info(String message, Object... params) {
        logger.info(message, params);
    }

    @Override
    public void info(String message, Throwable t) {
        logger.info(message, t);
    }

    @Override
    public void trace(String message, Object... params) {
        logger.trace(message, params);
    }

    @Override
    public void trace(String message, Throwable t) {
        logger.trace(message, t);
    }

    @Override
    public void warn(String message, Object... params) {
        logger.warn(message, params);
    }

    @Override
    public void warn(String message, Throwable t) {
        logger.warn(message, t);
    }

    // ===============================================================
    // Generic Level Dispatch
    // ===============================================================

    @Override
    public void log(Level level, String message, Object... params) {
        switch (level) {
            case FATAL -> logger.fatal(message, params);
            case ERROR -> logger.error(message, params);
            case WARN -> logger.warn(message, params);
            case INFO -> logger.info(message, params);
            case DEBUG -> logger.debug(message, params);
            case TRACE -> logger.trace(message, params);
        }
    }

    @Override
    public void log(Level level, String message, Throwable t) {
        switch (level) {
            case FATAL -> logger.fatal(message, t);
            case ERROR -> logger.error(message, t);
            case WARN -> logger.warn(message, t);
            case INFO -> logger.info(message, t);
            case DEBUG -> logger.debug(message, t);
            case TRACE -> logger.trace(message, t);
        }
    }
}
