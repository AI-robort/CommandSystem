package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.renderer.GameRenderer;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    /** 世界绘制与 prepareCullFrustum 都通过此入口取得投影。 */
    @Inject(method = "getProjectionMatrix", at = @At("HEAD"), cancellable = true)
    private void commandsystem$projection(double fov, CallbackInfoReturnable<Matrix4f> result) {
        var view = DroneCamera.active();
        if (view != null) result.setReturnValue(view.projection());
    }

    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void commandsystem$hand(CallbackInfo callback) {
        if (DroneCamera.active() != null) callback.cancel();
    }
}
