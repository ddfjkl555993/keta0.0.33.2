package com.whitemode.mixin;

import com.whitemode.client.Flight;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While a moving attack steers the body, nothing solid can catch it. */
@Mixin(Player.class)
public abstract class PlayerTravelMixin {
    @Inject(method = "travel(Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"))
    private void whitemode$phase(Vec3 input, CallbackInfo ci) {
        Player self = (Player) (Object) this;
        // the game resets this flag at the start of every tick, so it only has to be switched on
        if (Flight.phasing(self)) self.noPhysics = true;
    }
}
