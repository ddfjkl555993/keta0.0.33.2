package com.whitemode.mixin;

import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The server accepts movement through blocks while a moving attack is under way. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MovePacketMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "handleMovePlayer(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V", at = @At("HEAD"))
    private void whitemode$phase(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        // the first call happens on the network thread and only hands the packet over
        if (player.server.isSameThread() && player.getPersistentData().getLong("whitemodePhase") >= player.level().getGameTime())
            player.noPhysics = true;
    }
}
