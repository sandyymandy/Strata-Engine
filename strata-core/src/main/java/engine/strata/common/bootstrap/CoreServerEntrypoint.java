package engine.strata.common.bootstrap;

import engine.strata.api.entrypoint.ServerEntrypoint;
import engine.strata.api.instance.InstancePaths;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.model.BlockModelLoader;
import engine.strata.server.DedicatedServer;
import engine.strata.server.ServerConfig;
import engine.strata.server.ServerConsole;
import engine.strata.server.command.builtin.ServerCommands;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CoreServerEntrypoint
// ===============================================================

/**
 * Server entrypoint of the built-in base plugin: opens a world, listens, and ticks until
 * stopped.
 *
 * <p>The client's counterpart bakes materials here. This one resolves models and stops,
 * because {@code resolveModels} produces two things a headless world cannot run without —
 * the global block-state id table and per-block collision shapes — and one it has no use
 * for. Everything after it on the client writes into a bindless table on a GPU that does
 * not exist in this process.
 */
public final class CoreServerEntrypoint implements ServerEntrypoint {

    private static final Logger LOG = CoreLogger.get(CoreServerEntrypoint.class);

    @Override
    public void onServerInitialize() {
        ServerConfig config = ServerConfig.load(
                InstancePaths.configs().resolve(ServerConfig.FILE_NAME));

        BlockRegistry.resolveModels(new BlockModelLoader());

        DedicatedServer server = new DedicatedServer(config);
        /*
         * A terminated process still saves. The hook runs on Ctrl-C and on a service
         * manager's shutdown, and stop() is idempotent, so a console 'stop' that already
         * ran makes this a no-op rather than a second teardown.
         */
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "StrataServerShutdown"));

        server.start();
        LOG.info("'{}' running on {}:{}",
                config.worldName(), config.host(), server.port());

        new ServerConsole(server, ServerCommands.create()).run();
        server.stop();
        LOG.info("Stopped");
    }
}
