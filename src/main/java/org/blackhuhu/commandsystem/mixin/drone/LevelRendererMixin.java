package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void commandsystem$clouds(CallbackInfo callback) {
        if (DroneCamera.active() != null) callback.cancel();
    }

    /** 正交视体沿视线平移不会变宽，原版反复后退直至包含相机立方体的循环可能无法结束。 */
    @Inject(method = "offsetFrustum", at = @At("HEAD"), cancellable = true)
    private static void commandsystem$orthographicBounds(Frustum frustum, CallbackInfoReturnable<Frustum> result) {
        if (DroneCamera.active() != null) result.setReturnValue(frustum);
    }

    @Redirect(method = "setupRender", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getX()D"))
    private double commandsystem$sectionX(LocalPlayer player) {
        return DroneCamera.renderOrigin(player).getX();
    }

    @Redirect(method = "setupRender", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getY()D"))
    private double commandsystem$sectionY(LocalPlayer player) {
        return DroneCamera.renderOrigin(player).getY();
    }

    @Redirect(method = "setupRender", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getZ()D"))
    private double commandsystem$sectionZ(LocalPlayer player) {
        return DroneCamera.renderOrigin(player).getZ();
    }
}
