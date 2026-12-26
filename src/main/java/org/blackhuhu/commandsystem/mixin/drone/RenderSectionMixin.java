package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class RenderSectionMixin {
    @Shadow public abstract BlockPos getOrigin();

    @Inject(method = "hasAllNeighbors", at = @At("HEAD"), cancellable = true)
    private void commandsystem$neighbors(CallbackInfoReturnable<Boolean> ci) {
        var frame = DroneCamera.frame();
        if (frame == null) return;
        var pos = new ChunkPos(getOrigin());
        // 边界使用空气占位，未到达的邻块在发布时会重新置脏接缝。
        ci.setReturnValue(frame.contains(pos.x, pos.z));
    }
}
