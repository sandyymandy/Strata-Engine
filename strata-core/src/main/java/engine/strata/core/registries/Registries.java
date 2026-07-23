package engine.strata.core.registries;

import engine.strata.api.registry.Registry;
import engine.strata.api.registry.Identifier;
import engine.strata.core.entity.util.EntityKey;
import engine.strata.core.item.Item;
import engine.strata.core.world.block.Block;

public final class Registries {

    /**
     * Master registry for block definitions.
     */
    public static final Registry<Block> BLOCK = Registry.create(Identifier.ofEngine("blocks"));

    /**
     * Master registry for item definitions.
     *
     * <p>Populated by {@link ItemRegistry} at bootstrap. Use
     * {@link ItemRegistry#getById}, {@link ItemRegistry#getForBlock}, or
     * {@link ItemRegistry#getByNumericId} for fast lookups within the engine.
     * This {@link Registry} entry exists for plugin API access via the standard
     * registry contract.
     */
    public static final Registry<Item> ITEM = Registry.create(Identifier.ofEngine("items"));

    /**
     * Master registry for entity configuration models.
     */
    public static final Registry<EntityKey<?>> ENTITY_KEY = Registry.create(Identifier.ofEngine("entity_keys"));

}