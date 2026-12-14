package org.blackhuhu.commandsystem.auto_register.drone;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.dashboard.drone.DroneSignal;
import org.blackhuhu.commandsystem.subsystem.backend.drone.DroneBackend;
import org.blackhuhu.commandsystem.util.Side;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** V 键只发切换指令。页面移动指令另行校验 GuiVM，不能通过参数选择其他界面。 */
@Version("1.0.0")
@BackendMethod(key = DroneView.KEY, side = Side.CLIENT)
public final class DroneCommands extends DroneBackend {
    @Command(template = DroneView.TOGGLE, side = Side.CLIENT)
    public CompletionStage<DataObject> toggle(DataObject args) {
        var game = Minecraft.getInstance();
        if (!game.isSameThread()) return game.submit(() -> toggle(args)).thenCompose(result -> result);
        if (phase() == Phase.OFF || phase() == Phase.STANDBY)
            return enter().thenApply(ok -> args.with("accepted", ok).with("phase", phase().name()));
        standby();
        return CompletableFuture.completedFuture(args.with("accepted", true).with("phase", phase().name()));
    }

    private DroneView view(RenderContext context) {
        if (!accepts(context)) throw new IllegalStateException("无人机界面未激活");
        return this;
    }

    @Command(template = "drone move <dx:double> <dy:double> <dz:double> <millis:long>", side = Side.CLIENT)
    public DataObject move(RenderContext context, DataObject args) {
        var delta = new Vec3(args.getDouble("dx"), args.getDouble("dy"), args.getDouble("dz"));
        return args.with("accepted", view(context).moveBy(delta, args.getLong("millis")));
    }

    @Command(template = "drone teleport <x:double> <y:double> <z:double>", side = Side.CLIENT)
    public DataObject teleport(RenderContext context, DataObject args) {
        var pos = new Vec3(args.getDouble("x"), args.getDouble("y"), args.getDouble("z"));
        return args.with("accepted", view(context).teleport(pos));
    }

    @Command(template = "drone zoom <steps:double>", side = Side.CLIENT)
    public DataObject zoom(RenderContext context, DataObject args) {
        return args.with("accepted", view(context).zoom(args.getDouble("steps")));
    }

    @SubscribeEvent public void onPlayerTick(EntityTickEvent.Pre event) {
        if (event.getEntity() instanceof LocalPlayer player && missingGround(player)) event.setCanceled(true);
    }

    @SubscribeEvent public void onReply(DroneSignal.Received event) { receive(event.signal()); }
    @SubscribeEvent public void onTick(ClientTickEvent.Post event) { tick(); }
    @SubscribeEvent public void onFrame(RenderFrameEvent.Pre event) { frame(); }
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onLogout(ClientPlayerNetworkEvent.LoggingOut event) { disconnect(); }
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onShutdown(GameShuttingDownEvent event) { disconnect(); }
}
