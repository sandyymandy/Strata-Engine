package engine.strata.common.bootstrap;

import engine.strata.api.content.Content;
import engine.strata.api.entrypoint.InitializationEntrypoint;
import engine.strata.common.asset.CoreContent;
import engine.strata.common.registries.EntityRegistry;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.registries.BlockRegistry;
import org.apache.logging.log4j.Logger;

// ===============================================================
// CoreBootstrapEntrypoint
// ===============================================================

/**
 * Initialization entrypoint of the built-in base plugin: forces the engine's
 * content registries to populate before registries are frozen.
 *
 * <p>It also declares the engine's data-driven content types, which is what lets
 * anything ask what the packs hold rather than only ask for a file by name.
 *
 * <p>Blocks and entity types register through static initialization of their
 * registry classes. Referencing them here guarantees those classes are loaded
 * and their content registered during the initialization stage, in dependency
 * order with every other plugin, rather than lazily at first use &mdash; which
 * would risk registration after the loader freezes the registries.
 */
public final class CoreBootstrapEntrypoint implements InitializationEntrypoint {

    private static final Logger LOG = CoreLogger.get(CoreBootstrapEntrypoint.class);

    @Override
    public void onInitialize() {
        /*
         * Declared before anything can ask what the packs hold, so nothing is ever
         * listed before the engine has said what kinds of thing exist.
         */
        CoreContent.register();

        int blockCount = BlockRegistry.getCount();
        EntityRegistry.registerEntities();
        LOG.info("Registered {} built-in blocks and entity types, {} content type(s)",
                blockCount, Content.types().size());
    }
}
