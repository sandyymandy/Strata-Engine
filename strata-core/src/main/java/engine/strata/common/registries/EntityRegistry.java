package engine.strata.common.registries;

import engine.strata.api.registry.Identifier;
import engine.strata.common.entity.entities.PlayerEntity;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

public class EntityRegistry {

    private static final Logger LOG = CoreLogger.get(EntityRegistry.class);

    public static final EntityKey<PlayerEntity> PLAYER = register("player",
            EntityKey.Builder.create(PlayerEntity::new).dimensions(1, 2)
    );

    private static <T extends engine.strata.common.entity.Entity> EntityKey<T> register(String id, EntityKey.Builder<T> builder) {
        Identifier identifier = Identifier.ofEngine(id);
        // Uses the concise style pattern seamlessly
        return Registries.ENTITY_KEY.register(identifier, builder.build(identifier));
    }

    public static void registerEntities() {
        LOG.info("Registering Entities");
    }
}
