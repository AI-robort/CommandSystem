package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.dashboard.drone.DroneTracking;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(PlayerChunkSender.class)
abstract class PlayerChunkSenderMixin {
    @Redirect(method = "sendNextChunks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;chunkPosition()Lnet/minecraft/world/level/ChunkPos;"))
    private ChunkPos commandsystem$focus(ServerPlayer player) {
        return DroneTracking.center(player);
    }
}
