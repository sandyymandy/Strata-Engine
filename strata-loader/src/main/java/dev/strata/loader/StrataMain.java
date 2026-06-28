//==============================
// StrataMain
//==============================
package dev.strata.loader;

import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

/*
 * Application entry point for the StrataEngine Loader.
 *
 * This class is kept intentionally thin. Its only responsibility is to
 * initialise logging, print the boot banner, and hand off to BootstrapEngine
 * which owns the full three-phase boot sequence.
 */
public final class StrataMain {

    private static final Logger LOG = StrataLogger.get(StrataMain.class);

    private StrataMain() {}

    public static void main(String[] args) {
        LOG.info("╔═══════════════════════════════════════");
        LOG.info("║StrataEngine Loader v{}", BuildInfo.VERSION);
        LOG.info("╚═══════════════════════════════════════");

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
