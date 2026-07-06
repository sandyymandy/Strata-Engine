package engine.strata.loader.mixin.service;

import org.spongepowered.asm.service.IMixinServiceBootstrap;

// ===============================================================
// StrataMixinServiceBootstrap
// ===============================================================

/**
 * The bootstrap handle Mixin uses to locate the engine's Mixin service.
 *
 * <p>Mixin discovers service bootstraps via {@code ServiceLoader} and calls
 * {@link #bootstrap()} before the service itself is constructed, using
 * {@link #getServiceClassName()} to find the concrete {@link IMixinService}. This
 * indirection lets the service class stay unloaded until the environment is ready.
 * The engine's bootstrap performs no early work; the integration lives entirely
 * in {@link StrataMixinService}.
 *
 * <p>Registered through
 * {@code META-INF/services/org.spongepowered.asm.service.IMixinServiceBootstrap}.
 */
public final class StrataMixinServiceBootstrap implements IMixinServiceBootstrap {

    @Override
    public String getName() {
        return "Strata";
    }

    @Override
    public String getServiceClassName() {
        return "engine.strata.loader.mixin.service.StrataMixinService";
    }

    @Override
    public void bootstrap() {
        // No early bootstrap work is required; the service wires itself when
        // Mixin constructs and initialises it.
    }
}
