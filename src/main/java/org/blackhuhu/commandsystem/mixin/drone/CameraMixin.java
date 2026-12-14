package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class CameraMixin {
    @Shadow protected abstract void setPosition(Vec3 position);
    @Shadow protected abstract void setRotation(float yaw, float pitch, float roll);

    /** 消除原版眼高过渡和第三人称偏移，不改玩家的视角选项。 */
    @Inject(method = "setup", at = @At("TAIL"))
    private void commandsystem$camera(BlockGetter level, Entity entity, boolean detached,
                                     boolean reverse, float partialTick, CallbackInfo callback) {
        if (entity instanceof DroneCamera && entity == DroneCamera.active()) {
            setPosition(entity.position());
            setRotation(entity.getYRot(), entity.getXRot(), 0);
        }
    }
}
