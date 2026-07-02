package engine.strata.loader;

import engine.strata.loader.util.StrataLogger;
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
        /*
         * Print the banner directly to stdout, bypassing Log4j2.
         * Routing through LOG.info() prepends a full timestamp/level/logger
         * prefix to each line, which breaks the box-drawing alignment.
         */
        System.out.println("╔══════════════════════════════════════════╗");
        System.out.println("║    StrataEngine Loader v" + BuildInfo.VERSION + "         ║");
        System.out.println("╚══════════════════════════════════════════╝");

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
