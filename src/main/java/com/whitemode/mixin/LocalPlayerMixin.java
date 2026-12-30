package com.whitemode.mixin;

import com.whitemode.client.Flight;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The game must not squeeze a phasing body out of the rock it is passing through. */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    @Inject(method = "moveTowardsClosestSpace(DD)V", at = @At("HEAD"), cancellable = true)
    private void whitemode$stay(double x, double z, CallbackInfo ci) {
        if (Flight.phasing(this)) ci.cancel();
    }
}
