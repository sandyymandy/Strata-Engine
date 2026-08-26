package engine.strata.loader.mixin;

import engine.strata.loader.classloader.KnotClassLoader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A mixin is applied to a class loaded through the Knot loader, end to end, through the
 * same {@link MixinEngine} the boot sequence uses.
 *
 * <p>This test exists because the transformation path had never once executed: no plugin
 * had ever declared a mixin config, so {@code initialise()} skipped the bootstrap and
 * several faults accumulated behind the skip undisturbed. It is paired with
 * {@link MixinControlTest}, which runs the same path without the config and must get the
 * untransformed answer — a class that is never found and a mixin that never applies are
 * indistinguishable otherwise.
 *
 * <p>The two cannot share a JVM: {@code MixinBootstrap.init()} is a one-way process-wide
 * switch. {@code forkEvery = 1} keeps them apart.
 */
class MixinApplicationTest {

    @Test
    void mixinIsApplied() throws Exception {
        KnotClassLoader knot = MixinProbe.knot();

        MixinEngine mixin = new MixinEngine();
        mixin.registerConfigs(MixinProbe.plugin(List.of(MixinProbe.CONFIG)));
        mixin.initialise();

        assertEquals("mixed", MixinProbe.greet(knot),
                "The probe mixin did not apply. Either the transformer never saw the "
                        + "class or the config was never selected; see "
                        + "AI info/StrataEngine_Mixin_Plan.md.");
    }
}
