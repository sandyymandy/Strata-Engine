package engine.strata.loader.mixin;

import engine.strata.loader.classloader.KnotClassLoader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The control for {@link MixinApplicationTest}: the identical path with no mixin config
 * registered must return the untransformed value.
 *
 * <p>Without this, a probe jar that failed to load at all, or a target that was never
 * reached, would leave the pair passing for the wrong reason.
 */
class MixinControlTest {

    @Test
    void withoutAConfigTheClassIsUntouched() throws Exception {
        KnotClassLoader knot = MixinProbe.knot();

        MixinEngine mixin = new MixinEngine();
        mixin.registerConfigs(MixinProbe.plugin(List.of()));
        mixin.initialise();

        assertEquals("original", MixinProbe.greet(knot));
    }
}
