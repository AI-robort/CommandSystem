package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(RenderRegionCache.class)
abstract class RenderRegionCacheMixin {
    /** 只影响原版区段网格的只读副本，不改变游戏世界的 getChunk 和玩家碰撞。 */
    @Redirect(method = "lambda$getChunkInfo$0", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getChunk(II)Lnet/minecraft/world/level/chunk/LevelChunk;"))
    private static LevelChunk commandsystem$column(Level level, int x, int z) {
        var frame = DroneCamera.frame();
        return frame != null && frame.belongsTo(level) ? frame.chunk(x, z) : level.getChunk(x, z);
    }
}
