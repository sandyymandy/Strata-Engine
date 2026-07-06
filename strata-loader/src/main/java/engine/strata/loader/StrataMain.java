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
        printBanner();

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

    // ===============================================================
    // Banner
    // ===============================================================

    private static void printBanner() {
        java.io.PrintStream out = new java.io.PrintStream(
                new java.io.FileOutputStream(java.io.FileDescriptor.out),
                true, java.nio.charset.StandardCharsets.UTF_8);
        out.println("________________________________________________________________________");
        out.println("   _____ _             _        ______             _            ");
        out.println("  / ____| |           | |      |  ____|           (_)           ");
        out.println(" | (___ | |_ _ __ __ _| |_ __ _| |__   _ __   __ _ _ _ __   ___ ");
        out.println("  \\___ \\| __| '__/ _` | __/ _` |  __| | '_ \\ / _` | | '_ \\ / _ \\");
        out.println("  ____) | |_| | | (_| | || (_| | |____| | | | (_| | | | | |  __/");
        out.println(" |_____/ \\__|_|  \\__,_|\\__\\__,_|______|_| |_|\\__, |_|_| |_|\\___|");
        out.println("                                             |___/");
        out.println("L O A D E R: v" + BuildInfo.VERSION);
        out.println("________________________________________________________________________");
    }
}
