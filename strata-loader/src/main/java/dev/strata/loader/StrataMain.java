package dev.strata.loader;

import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

/**
 * Application entry point for the StrataEngine Loader.
 *
 * <p>This class is kept intentionally thin. Its only responsibility is to
 * print the boot banner and hand off control to {@link BootstrapEngine},
 * which owns the full three-phase boot sequence.
 */
public final class StrataMain {

    private static final Logger LOG = StrataLogger.get(StrataMain.class);

    private StrataMain() {}

    // ===============================================================
    // Entry Point
    // ===============================================================

    /**
     * Main entry point invoked by the JVM.
     *
     * @param args command-line arguments forwarded to {@link BootstrapEngine}.
     */
    public static void main(String[] args) {
        LOG.info("╔══════════════════════════════════════╗");
        LOG.info("║     StrataEngine Loader v{}        ║", BuildInfo.VERSION);
        LOG.info("╚══════════════════════════════════════╝");

        try {
            BootstrapEngine bootstrap = new BootstrapEngine(args);
            bootstrap.run();
        } catch (StrataBootException e) {
            LOG.fatal("[StrataMain] - Fatal - Boot sequence failed: {}", e.getMessage(), e);
            System.exit(1);
        } catch (Throwable t) {
            LOG.fatal("[StrataMain] - Fatal - Unexpected crash during boot.", t);
            System.exit(2);
        }
    }
}
