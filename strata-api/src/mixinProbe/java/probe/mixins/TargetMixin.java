package probe.mixins;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import probe.Target;

/**
 * Replaces {@code Target.greet()} outright.
 *
 * <p>This lives in {@code probe.mixins} rather than beside its target on purpose: Mixin
 * excludes a config's own package from transformation, so a mixin sitting in the same
 * package as the class it targets is silently never applied.
 */
@Mixin(Target.class)
public class TargetMixin {

    @Inject(method = "greet", at = @At("HEAD"), cancellable = true)
    private void greet(CallbackInfoReturnable<String> cir) {
        cir.setReturnValue("mixed");
    }
}
