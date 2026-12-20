package org.blackhuhu.commandsystem.event.backend;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.network.command.CommandSession;
import org.blackhuhu.commandsystem.network.command.CommandWire;

@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class ClientBackendEvents {
    private ClientBackendEvents() {}
    private static CommandDispatcher dispatcher;
    private static Connection connection;
    private static CommandSession session;

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> dispatcher = ClientBackend.Lifecycle.start(Minecraft.getInstance(), System::nanoTime));
    }

    @SubscribeEvent
    private static void login(ClientPlayerNetworkEvent.LoggingIn event) {
        connection = event.getConnection();
        session = dispatcher.connect(event.getPlayer().getUUID(), connection::isConnected,
                part -> PacketDistributor.sendToServer(new CommandWire(part)));
    }

    public static void receive(Connection source, Part part) {
        if (source == connection && session != null) session.receive(part);
    }

    @SubscribeEvent
    private static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        if (event.getConnection() != null && event.getConnection() != connection) return;
        if (dispatcher != null) dispatcher.disconnect(session);
        session = null;
        connection = null;
    }

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        if (dispatcher != null) dispatcher.tick();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    private static void stop(GameShuttingDownEvent event) {
        ClientBackend.Lifecycle.stop();
        session = null;
        connection = null;
        dispatcher = null;
    }
}
