package org.blackhuhu.commandsystem.mixin.chunk;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.LightLayer;
import org.blackhuhu.commandsystem.database.chunk.TerrainWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 光照可在方块修改之后独立完成，也可能影响相邻区块。 */
@Mixin(ServerChunkCache.class)
abstract class ServerChunkCacheMixin {
    @Inject(method = "onLightUpdate", at = @At("HEAD"))
    private void commandsystem$light(LightLayer layer, SectionPos pos, CallbackInfo info) {
        TerrainWorld.changed(((ServerChunkCache) (Object) this).level, pos.chunk());
    }
}
