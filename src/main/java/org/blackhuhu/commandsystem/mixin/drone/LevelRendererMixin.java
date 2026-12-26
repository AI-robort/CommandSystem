package org.blackhuhu.commandsystem.mixin.drone;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @Shadow @Final private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;
    @Shadow private ViewArea viewArea;
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;
    @Shadow private int lastViewDistance;
    @Shadow public abstract void allChanged();

    /** 原版透视视锥裁剪账号获准的地形，不移动玩家收块中心。 */
    @Inject(method = "setupRender", at = @At("HEAD"), cancellable = true)
    private void commandsystem$sections(Camera camera, Frustum frustum, boolean captured, boolean spectator, CallbackInfo ci) {
        var drone = DroneCamera.active();
        if (drone == null) return;
        if (lastViewDistance != Minecraft.getInstance().options.getEffectiveRenderDistance()) allChanged();
        sectionRenderDispatcher.setCamera(camera.getPosition());
        drone.select(camera, frustum, viewArea, visibleSections);
        ci.cancel();
    }

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("HEAD"), cancellable = true)
    private void commandsystem$dirty(int x, int y, int z, boolean player, CallbackInfo ci) {
        var drone = DroneCamera.active();
        if (drone == null) return;
        drone.dirty(x, y, z, player);
        ci.cancel();
    }

    @Inject(method = "addRecentlyCompiledSection", at = @At("HEAD"), cancellable = true)
    private void commandsystem$skipInactiveGraph(CallbackInfo ci) {
        if (DroneCamera.frame() != null) ci.cancel();
    }

    @Inject(method = "compileSections", at = @At("HEAD"), cancellable = true)
    private void commandsystem$compile(Camera camera, CallbackInfo ci) {
        var drone = DroneCamera.active();
        if (drone == null) return;
        drone.compile(sectionRenderDispatcher);
        ci.cancel();
    }

    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void commandsystem$clouds(CallbackInfo ci) {
        if (DroneCamera.active() != null) ci.cancel();
    }
}
