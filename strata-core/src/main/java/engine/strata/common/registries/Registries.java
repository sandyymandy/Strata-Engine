package engine.strata.common.registries;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.common.config.Config;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.item.Item;
import engine.strata.common.network.packet.PacketRegistry;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.world.block.Block;
import engine.strata.server.command.argument.ArgumentType;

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

    /**
     * Master registry for packet types.
     *
     * <p>Wire ids are not registry ids: they are handed out in sorted identifier order
     * once {@code PacketRegistry.freeze} runs, so what is registered here decides them
     * and the order of registration does not.
     */
    public static final Registry<PacketSpec<?, ?>> PACKET = Registry.create(Identifier.ofEngine("packets"));

    /**
     * Master registry for configuration files. Registered so the engine can list and reload
     * everything it holds, and so a plugin has somewhere to put its own.
     */
    public static final Registry<Config> CONFIG = Registry.create(Identifier.ofEngine("configs"));

    /**
     * Master registry for command argument types. A registry rather than an enum because an
     * argument resolves against the world as often as against the text, and what the next
     * one resolves against is not knowable from here.
     */
    public static final Registry<ArgumentType<?>> COMMAND_ARGUMENT =
            Registry.create(Identifier.ofEngine("command_argument_types"));

}