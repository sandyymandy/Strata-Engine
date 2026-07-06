package engine.strata.core.bootstrap;

import engine.strata.api.entrypoint.ClientEntrypoint;
import engine.strata.api.instance.InstancePaths;
import engine.strata.core.client.StrataClient;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CoreClientEntrypoint
// ===============================================================

/**
 * Client entrypoint of the built-in base plugin: constructs the client and runs
 * the main loop.
 *
 * <p>The loader fires this stage once, after initialization, on the client. It
 * resolves the shader cache directory from the API instance paths (installed by
 * the loader during boot), constructs {@link StrataClient}, and enters the loop.
 * The call blocks here until the window closes, at which point the client shuts
 * down and control returns to the loader for final teardown.
 */
public final class CoreClientEntrypoint implements ClientEntrypoint {

    private static final Logger LOG = CoreLogger.get(CoreClientEntrypoint.class);

    @Override
    public void onClientInitialize() {
        LOG.info("[CoreBootstrap] - Client - Booting StrataClient");
        StrataClient client = new StrataClient(InstancePaths.shaderCache());
        client.run();
        LOG.info("[CoreBootstrap] - Client - StrataClient loop returned");
    }
}
