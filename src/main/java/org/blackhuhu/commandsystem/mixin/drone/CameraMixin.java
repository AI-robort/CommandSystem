package org.blackhuhu.commandsystem.mixin.drone;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Camera.class)
abstract class CameraMixin {
    @Shadow private Entity entity;
    @Shadow private float eyeHeight;
    @Shadow private float eyeHeightOld;

    /** 在无人机上使用第一人称。切回本体时立即恢复眼高，保留原版的角度、位置插值和视角设置。 */
    @ModifyVariable(method = "setup", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean commandsystem$mounted(boolean detached, BlockGetter world, Entity viewer,
                                         boolean thirdPerson, boolean reverse, float partialTick) {
        if (viewer != entity && (viewer instanceof DroneCamera || entity instanceof DroneCamera))
            eyeHeightOld = eyeHeight = viewer.getEyeHeight();
        return detached && !(viewer instanceof DroneCamera);
    }
}
