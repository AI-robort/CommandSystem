package org.blackhuhu.commandsystem.event;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.util.thread.SidedThreadGroups;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.register_list.FileCodecRegister;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatchServiceImpl;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 跟随逻辑端启停文件服务。提交到无端别的后台线程前，先在本端取得所需实例。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class FileWatchEvents {
    private FileWatchEvents() {}

    private record Services(FileWatchService watcher, DataFileReader files) {}
    private static final Map<Side, Services> ACTIVE = new ConcurrentHashMap<>();

    /** 当前逻辑端共享的文件监听服务，启停由生命周期事件统一管理。 */
    public static FileWatchService watcher() {
        return current().watcher();
    }

    /** 数据库异步回调使用管理器捕获的逻辑端，不从工作线程反推。 */
    public static FileWatchService watcher(Side side) {
        Services services = ACTIVE.get(side);
        if (services == null) throw new IllegalStateException(side + " 文件服务未运行");
        return services.watcher();
    }

    /** 当前逻辑端共享的文件读写器，带脏标记的读取使用本端的监听服务。 */
    public static DataFileReader files() {
        return current().files();
    }

    private static Services current() {
        Side side = Side.current();
        Services services = ACTIVE.get(side);
        if (services == null) throw new IllegalStateException(side + " 文件服务未运行");
        return services;
    }

    static void start(Side side) {
        ACTIVE.computeIfAbsent(side, key -> {
            var watcher = new FileWatchServiceImpl(switch (key) {
                case CLIENT -> SidedThreadGroups.CLIENT;
                case SERVER -> SidedThreadGroups.SERVER;
                case COMMON -> throw new IllegalArgumentException("文件服务需要具体逻辑端");
            });
            var files = new DataFileReaderImpl(watcher);
            FileCodecRegister.install(files);
            watcher.start();
            return new Services(watcher, files);
        });
    }

    static void stop(Side side) {
        Services services = ACTIVE.remove(side);
        if (services != null) services.watcher().close();
    }

    @SubscribeEvent
    public static void startServer(ServerStartingEvent event) {
        start(Side.SERVER);
    }

    @SubscribeEvent
    public static void stopServer(ServerStoppedEvent event) {
        stop(Side.SERVER);
    }

    @EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
    public static final class Client {
        private Client() {}

        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> start(Side.CLIENT));
        }

        @SubscribeEvent(priority = EventPriority.LOW)
        public static void shutdown(GameShuttingDownEvent event) {
            stop(Side.CLIENT);
        }
    }
}
