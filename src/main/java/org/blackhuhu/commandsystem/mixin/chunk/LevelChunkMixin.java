package org.blackhuhu.commandsystem.mixin.chunk;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.blackhuhu.commandsystem.database.chunk.TerrainWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 玩家放置事件覆盖不到命令、流体和客户端收到的方块变化。成功修改后只登记区块坐标。 */
@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void commandsystem$terrain(BlockPos pos, BlockState state, boolean moving,
                                      CallbackInfoReturnable<BlockState> result) {
        if (result.getReturnValue() == null) return;
        var chunk = (LevelChunk) (Object) this;
        TerrainWorld.changed(chunk.getLevel(), chunk.getPos());
    }
}
