package engine.strata.loader.mixin;

import engine.strata.loader.classloader.KnotClassLoader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A config plugin decides, per target, whether its mixin applies.
 *
 * <p>This is how an addon makes a mixin conditional on something only it can know at
 * runtime &mdash; another addon being present, a setting, a platform. It needs no code in
 * the engine; what it needs is proof that the engine's Mixin host consults it, since a
 * veto that is quietly ignored looks exactly like a veto that worked.
 */
class MixinConfigPluginTest {

    @Test
    void aVetoIsHonouredAndOnlyTheVetoedTargetIsSpared() throws Exception {
        KnotClassLoader knot = MixinProbe.knot();

        MixinEngine mixin = new MixinEngine();
        mixin.registerConfigs(MixinProbe.plugin(List.of("probe_plugin.mixins.json")));
        mixin.initialise();

        assertEquals("mixed", MixinProbe.greet(knot, "probe.Allowed"),
                "the config plugin permitted this one, so it must have been transformed");
        assertEquals("original", MixinProbe.greet(knot, "probe.Vetoed"),
                "the config plugin refused this one, so it must have been left alone");
    }
}
