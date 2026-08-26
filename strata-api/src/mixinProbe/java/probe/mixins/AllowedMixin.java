package probe.mixins;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import probe.Allowed;

@Mixin(Allowed.class)
public class AllowedMixin {

    @Inject(method = "greet", at = @At("HEAD"), cancellable = true)
    private void greet(CallbackInfoReturnable<String> cir) {
        cir.setReturnValue("mixed");
    }
}
