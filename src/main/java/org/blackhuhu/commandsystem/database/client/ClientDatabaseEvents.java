package org.blackhuhu.commandsystem.database.client;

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
import org.blackhuhu.commandsystem.database.DatabaseEvents;
import org.blackhuhu.commandsystem.database.network.ClientSession;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.jetbrains.annotations.ApiStatus;

/** 所有涉及客户端类的事件只在物理客户端加载。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class ClientDatabaseEvents {
    private ClientDatabaseEvents() {}

    private static ClientSession session;
    private static Connection connection;
    private static BakeHud hud;

    @SubscribeEvent(priority = EventPriority.LOW)
    private static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            ClientManager.start(DatabaseEvents.cacheDirectory(), FileWatchEvents.files(), FileWatchEvents.watcher());
            hud = graphics -> ClientManager.current().currentTask().ifPresent(task ->
                    graphics.drawString(Minecraft.getInstance().font, "烘焙 " + task, 6, 6, 0xFFFFFF));
            ClientManager.current().baking().warmUp();
        });
    }

    @SubscribeEvent
    private static void login(ClientPlayerNetworkEvent.LoggingIn event) {
        if (session != null) session.close();
        connection = event.getConnection();
        session = ClientManager.current().connect(
                part -> PacketDistributor.sendToServer(new DatabaseEvents.Payload(part)));
    }

    @ApiStatus.Internal
    public static void receive(Connection source, Part part) {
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
        if (session != null) session.close();
        session = null;
        connection = null;
        hud = null;
        ClientManager.stop();
    }
}
