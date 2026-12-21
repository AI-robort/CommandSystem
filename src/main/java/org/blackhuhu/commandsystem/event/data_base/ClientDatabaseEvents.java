package org.blackhuhu.commandsystem.event.data_base;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.data_base_client.BakeHud;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.network.database.ClientSession;
import org.blackhuhu.commandsystem.event.FileWatchEvents;

import java.util.concurrent.CompletionException;

/** 所有涉及客户端类的事件只在物理客户端加载。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
final class ClientDatabaseEvents extends ClientManager.Lifecycle {
    private ClientDatabaseEvents() {}

    private static ClientSession session;
    private static Connection connection;
    private static BakeHud hud;

    @SubscribeEvent(priority = EventPriority.LOW)
    private static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            startClient(DatabaseEvents.configDirectory(), FileWatchEvents.files(), FileWatchEvents.watcher(),
                    Minecraft.getInstance());
            hud = graphics -> currentTask().ifPresent(task ->
                    graphics.drawString(Minecraft.getInstance().font, "烘焙 " + task, 6, 6, 0xFFFFFF));
        });
    }

    @SubscribeEvent
    private static void login(ClientPlayerNetworkEvent.LoggingIn event) {
        if (session != null) session.close();
        connection = event.getConnection();
        session = connectClient(
                part -> PacketDistributor.sendToServer(new DatabaseEvents.Payload(part)));
    }

    static void receive(Connection source, Part part) {
        if (source == connection && session != null) session.receive(part);
    }

    @SubscribeEvent
    private static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        if (event.getConnection() != null && event.getConnection() != connection) return;
        if (session != null) session.close();
        session = null;
        connection = null;
    }

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        if (session != null) session.tick();
    }

    @SubscribeEvent
    private static void draw(RenderGuiEvent.Post event) {
        if (hud != null) hud.render(event.getGuiGraphics());
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    private static void stop(GameShuttingDownEvent event) {
        var current = session;
        session = null;
        connection = null;
        hud = null;
        var game = Minecraft.getInstance();
        try {
            stopClient(current, game.isSameThread() ? game::managedBlock : null);
        } catch (CompletionException failure) {
            System.getLogger(ClientDatabaseEvents.class.getName()).log(System.Logger.Level.ERROR,
                    "退出游戏时保存客户端配置失败", failure);
        }
    }
}
