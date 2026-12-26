package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.blackhuhu.commandsystem.database.chunk.TerrainFrame;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RenderChunkRegion.class)
abstract class RenderChunkRegionMixin implements BlockAndTintGetter {
    @Shadow @Final protected Level level;
    @Unique private TerrainFrame commandsystem$terrain;

    /** NeoForge 创建区段时直接传入模型数据快照。旧四参构造器也会委托到这里。 */
    @Inject(method = "<init>(Lnet/minecraft/world/level/Level;II[Lnet/minecraft/client/renderer/chunk/RenderChunk;"
            + "Lit/unimi/dsi/fastutil/longs/Long2ObjectFunction;)V", at = @At("RETURN"))
    private void commandsystem$capture(CallbackInfo ci) {
        var frame = DroneCamera.frame();
        if (frame != null && frame.belongsTo(level)) commandsystem$terrain = frame;
    }

    @Override public int getBrightness(LightLayer type, BlockPos pos) {
        return commandsystem$terrain == null ? level.getLightEngine().getLayerListener(type).getLightValue(pos)
                : commandsystem$terrain.brightness(type, pos);
    }

    @Override public int getRawBrightness(BlockPos pos, int amount) {
        return commandsystem$terrain == null ? level.getLightEngine().getRawBrightness(pos, amount)
                : Math.max(getBrightness(LightLayer.SKY, pos) - amount, getBrightness(LightLayer.BLOCK, pos));
    }

    @Inject(method = "getBlockTint", at = @At("HEAD"), cancellable = true)
    private void commandsystem$tint(BlockPos pos, ColorResolver resolver, CallbackInfoReturnable<Integer> ci) {
        if (commandsystem$terrain != null) ci.setReturnValue(commandsystem$terrain.tint(pos, resolver));
    }
}
