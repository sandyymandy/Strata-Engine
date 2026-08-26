package engine.strata.loader.mixin;

import engine.strata.api.environment.Environment;
import engine.strata.loader.classloader.KnotClassLoader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A mixin declared under one side applies only on that side.
 *
 * <p>Until the environment was wired into the Mixin host the side was {@code UNKNOWN} and
 * every sided mixin was inert &mdash; silently, which is the fault class this whole area
 * was fixed for. On a server, the server mixin applies and the client one does not.
 */
class SidedMixinTest {

    @Test
    void onlyTheMixinForThisSideApplies() throws Exception {
        Environment.install(Environment.SERVER);
        KnotClassLoader knot = MixinProbe.knot();

        MixinEngine mixin = new MixinEngine();
        mixin.registerConfigs(MixinProbe.plugin(List.of("probe_sided.mixins.json")));
        mixin.initialise();

        assertEquals("mixed", MixinProbe.greet(knot, "probe.ServerOnly"));
        assertEquals("original", MixinProbe.greet(knot, "probe.ClientOnly"),
                "a client mixin applied on a server, so the side is not being honoured");
    }
}
