package engine.strata.common.bootstrap.mixin;

import engine.strata.common.bootstrap.MixinSelfCheck;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The engine's only mixin: makes {@link MixinSelfCheck#transformed()} answer {@code true}.
 *
 * <p>It sits in its own package rather than beside its target because Mixin excludes a
 * config's package from transformation, and a mixin next to the class it targets is
 * silently never applied.
 */
@Mixin(MixinSelfCheck.class)
public class MixinSelfCheckMixin {

    @Inject(method = "transformed", at = @At("HEAD"), cancellable = true)
    private static void transformed(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(true);
    }
}
