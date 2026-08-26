package engine.strata.common.bootstrap;

import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// MixinSelfCheck
// ===============================================================

/**
 * Proves at every boot that bytecode transformation is actually happening.
 *
 * <p>The engine ships one mixin, and this is its target. {@link #transformed()} returns
 * {@code false} as written and {@code true} once the mixin has been applied, so a boot
 * that reaches {@link #verify()} and finds {@code false} has loaded this class without a
 * transformer ever seeing it.
 *
 * <p>It exists because of how mixins were found to be broken: no plugin had ever declared
 * a mixin config, so the entire transformation path was skipped and three faults
 * accumulated behind the skip without anything ever reporting a problem. A path that only
 * runs when an addon happens to use it is a path that rots. This one runs every time, and
 * an addon's mixins are applied by the same transformer that applies this one &mdash; so
 * if this passes, the machinery an addon depends on is live.
 */
public final class MixinSelfCheck {

    private static final Logger LOG = CoreLogger.get(MixinSelfCheck.class);

    private MixinSelfCheck() {
    }

    /** @return {@code true} only when this method has been rewritten by the mixin. */
    public static boolean transformed() {
        return false;
    }

    /**
     * @throws IllegalStateException if the engine's own mixin did not apply, which means
     *                               no addon's mixin will apply either.
     */
    public static void verify() {
        if (!transformed()) {
            throw new IllegalStateException(
                    "The engine's own mixin did not apply, so bytecode transformation is "
                    + "not working and every addon mixin is silently inert. Check that "
                    + "strata.mixins.json is declared by the base plugin and that the "
                    + "class loader ran the transformer; see AI info/StrataEngine_Mixin_Plan.md.");
        }
        LOG.debug("Mixin transformation verified.");
    }
}
