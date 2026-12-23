package org.blackhuhu.commandsystem.database;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

/** 仅在隔离游戏检查中装配。不主动调用 bake，验证启动、重载、登录和关闭的真实次序。 */
@EventBusSubscriber(modid = Commandsystem.MODID)
public final class BakeGameCheck {
    private static final Map<Side, Fixture> active = new ConcurrentHashMap<>();
    private static final Path report = Path.of("bake-check.txt");
    private static boolean clientClosed;
    private static int serverRuns;

    static class Base implements DataStorage {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    }

    @Version("1") @RegisterDatabase("bake_fixture")
    public static final class Fixture extends Base implements Config, BakeFunction {
        private Side side;
        private Thread main, worker;
        private BakePort port;
        private int checks, children, writes;
        private boolean released;
        private Path target;
        private StorageChanges changes;

        @Override public void init(DataObject shared) {
            changes = shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class);
            if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) changes.watchResources();
        }

        @Override public void create(ConfigWriter writer) {
            side = writer.side();
            main = Thread.currentThread();
            target = build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve("test-" + side.directory() + ".txt");
            active.put(side, this);
        }

        @Override @Bake public void bake(BakePort input) {
            checks++;
            worker = Thread.currentThread();
            var source = build.CONTROL_PACK.resolve(FMLPaths.CONFIGDIR.get()).resolve("commandsystem_starter/build.json");
            if (worker == main || Side.current() != side || !Files.isRegularFile(source))
                throw new AssertionError("烘焙线程、执行端或默认文件时序错误");
            port = input;
            changes.watchBake(input, source, target, this::valid, this::generate);
        }

        private boolean valid() {
            try {
                return Files.exists(target) && Files.readString(target).equals(side.directory());
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }

        private void generate(BakePort input) {
            if (Thread.currentThread() != worker || port != input || released) throw new AssertionError("端口失效");
            try {
                Files.createDirectories(target.getParent());
                Files.writeString(target, side.directory(), StandardOpenOption.CREATE_NEW);
                writes++;
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }

        @Override public void saveOnRelease() { released = true; }
    }

    @Version("1") @RegisterFileModule("bake_child")
    public static final class Child extends Base implements FileModule {
        @Override public Optional<File> resolve(String request) { return Optional.empty(); }

        @Bake private void bakeChild(BakePort port) {
            port.submit(p -> active.get(Side.current()).children++);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void server(ServerStoppedEvent event) throws IOException {
        verify(Side.SERVER);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void client(GameShuttingDownEvent event) throws IOException {
        if (FMLEnvironment.dist == Dist.CLIENT) verify(Side.CLIENT);
    }

    private static synchronized void verify(Side side) throws IOException {
        var fixture = active.remove(side);
        int expected = side == Side.CLIENT || serverRuns == 0 ? 1 : 0;
        int expectedChecks = FMLEnvironment.dist == Dist.DEDICATED_SERVER ? 2 : 1;
        if (fixture == null || !fixture.released || fixture.checks != expectedChecks || fixture.children != 1
                || fixture.port == null || fixture.writes != expected || !Files.readString(fixture.target).equals(side.directory()))
            throw new AssertionError("未按逻辑端启动一次烘焙并在释放前生成或复用文件 " + side);
        try {
            fixture.port.submit(p -> {});
            throw new AssertionError("关闭后旧端口仍接受提交");
        } catch (RejectedExecutionException expectedFailure) {}
        if (side == Side.CLIENT) clientClosed = true;
        else serverRuns++;
        String line = side + " checks=" + fixture.checks + " child=1 writes=" + expected + " worker=" + fixture.worker.getName()
                + " released, old port rejected\n";
        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER ? serverRuns == 1 : clientClosed && serverRuns == 2)
            line += "PASS\n";
        Files.writeString(report, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
