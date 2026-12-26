package org.blackhuhu.commandsystem.mixin.chunk;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkMap.class)
abstract class ChunkMapMixin {
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<ChunkHolder> pendingUnloads;

    /**
     * 视锥移走又移回时，updateChunkScheduling 会把同一 holder 从待卸载表移回加载表。
     * 1.21.1 的旧回调会在校验表项之前反复重排，关服清空队列时生成任务便无法推进。
     * 只丢弃已经失效的重排，仍在表中的保存、卸载和后续重新排队均由原版处理。
     */
    @Inject(method = "scheduleUnload", at = @At("HEAD"), cancellable = true)
    private void commandsystem$skipReclaimed(long position, ChunkHolder holder, CallbackInfo ci) {
        if (pendingUnloads.get(position) != holder) ci.cancel();
    }
}
