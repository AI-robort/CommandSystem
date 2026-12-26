package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.renderer.GameRenderer;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void commandsystem$hand(CallbackInfo ci) {
        if (DroneCamera.active() != null) ci.cancel();
    }

    @Inject(method = "shouldRenderBlockOutline", at = @At("HEAD"), cancellable = true)
    private void commandsystem$outline(CallbackInfoReturnable<Boolean> ci) {
        if (DroneCamera.active() != null) ci.setReturnValue(false);
    }
}
