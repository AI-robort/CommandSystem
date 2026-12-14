package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.subsystem.database.PackFixtures;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.auto_register.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.auto_register.lua.LuaRefIndex;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_web.FileWebRuntime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;

import static java.util.concurrent.TimeUnit.SECONDS;

final class LuaFileRuntimeCheck {
    private static final String ENTRY = "controlPack:main.lua";
    private static final String MAIN = """
            import "%s.lua" as dep
            total = 0
            function read()
                total = total + 1
                return total, dep.increment()
            end
            function echo(...) return ... end
            """;
    private static final String DEP = """
            local shared = %d
            function increment() shared = shared + 1 return shared end
            """;

    static void run() throws Exception {
        var game = Files.createTempDirectory("lua-file-check-");
        try {
            FMLPaths.loadAbsolutePaths(game);
            try (var server = new ServerDatabaseRegistryImpl();
                 var module = new LuaModuleImpl(List.of(), null)) {
                var codec = DataObjectTypeRegister.builtins().create();
                var empty = codec.builder().build();
                server.registerDatabaseMethod(ControlPack.KEY, () -> ControlPackImpl.class);
                server.registerDatabaseMethod(FileWeb.KEY, () -> FileWebImpl.class);
                server.registerDatabaseMethod(LuaRefIndex.KEY, () -> LuaRefIndex.class);
                var factory = new LuaFileNodeFactory();
                server.attachFileWeb(new FileWebRuntime(suffix -> suffix.equals("lua") ? factory : null));
                server.init(empty);
                var player = UUID.randomUUID();
                var account = UUID.randomUUID();
                PackFixtures.install(server, DatabasePaths.root(), "A", "B");
                PackFixtures.connect(server, player);
                server.putAccount(account, empty.with("accountId", account).with("playerId", player)
                        .with(ControlPack.ACCOUNT_FIELD, "custom:A"));
                var view = server.forPlayer(player);
                var backend = new BackendRegistryImpl(Side.SERVER, codec, () -> Side.SERVER, () -> view);
                backend.init(empty);
                module.init(empty);
                module.bind(Side.SERVER, backend);
                var root = DatabasePaths.root().resolve("custom");
                for (String name : List.of("A", "B")) {
                    Path pack = Files.createDirectories(root.resolve(name).resolve("server"));
                    Files.writeString(pack.resolve("main.lua"), MAIN.formatted("one"));
                    Files.writeString(pack.resolve("one.lua"), DEP.formatted(10));
                }
                try (var source = new LuaSession(module, null, null, view, () -> true)) {
                    var web = view.get(FileWeb.KEY, FileWebReader.class).orElseThrow();
                    var a = open(source);
                    var b = source.instantiateFile(ENTRY, null).toCompletableFuture().get(5, SECONDS);
                    check(a != b && !a.refKey().equals(b.refKey()), "空 refKey 未创建独立实例");
                    check(reuse(source, a.refKey()) == a && reuse(source, b.refKey()) == b, "相同 refKey 没有复用已有实例");
                    var database = (DatabaseRegistryImpl) view;
                    check(database.luaRefs().find(a.refKey()).orElseThrow().path().equals(ENTRY), "数据库未记录入口");
                    reject(source, ENTRY, UUID.randomUUID());
                    reject(source, "controlPack:one.lua", a.refKey());
                    var otherPlayer = UUID.randomUUID();
                    var otherId = UUID.randomUUID();
                    PackFixtures.connect(server, otherPlayer);
                    server.putAccount(otherId, empty.with("accountId", otherId).with("playerId", otherPlayer)
                            .with(ControlPack.ACCOUNT_FIELD, "custom:A"));
                    try (var other = new LuaSession(module, null, null, server.forPlayer(otherPlayer), () -> true)) {
                        reject(other, ENTRY, a.refKey());
                    }
                    check(a.version() == b.version() && a.rootValue() != b.rootValue(), "同账号未复用页或串用私有树");
                    expect(a, 1, 11);
                    expect(b, 1, 12);
                    var echo = a.call("echo", ValueContainer.ofJava("ok"), ValueContainer.nil(), ValueContainer.ofJava(9));
                    done(echo);
                    check(echo.results().size() == 3 && echo.results().get(1).isNil()
                            && echo.results().get(2).toJava().equals(9L), "参数或返回值位置改变");
                    var pack = root.resolve("A/server");
                    var version = a.version();
                    Files.writeString(pack.resolve("one.lua"), "import 'main.lua' as root\n");
                    until(server, module, () -> a.updateError() != null && b.updateError() != null, "未拒绝循环导入");
                    check(a.version() == version && b.version() == version, "错误版本已发布");
                    expect(a, 2, 13);
                    Files.writeString(pack.resolve("main.lua"), MAIN.formatted("two"));
                    until(server, module, () -> a.updateError() != null && !a.updateError().toString().contains("循环"),
                            "未发现缺少的新依赖");
                    Files.writeString(pack.resolve("two.lua"), DEP.formatted(20));
                    until(server, module, () -> a.version() != version && b.version() != version,
                            "补齐依赖后没有自动恢复 " + a.updateError());
                    check(a.version() == b.version() && web.getNode("controlPack:one.lua").isEmpty(), "旧边没有撤销");
                    expect(a, 3, 21);
                    expect(b, 2, 22);
                    check(reuse(source, a.refKey()) == a, "热更新后原 refKey 失效");
                    a.close();
                    until(server, module, a::isClosed, "首个 Ref 没有释放");
                    reject(source, ENTRY, a.refKey());
                    var old = b.version();
                    Files.writeString(pack.resolve("two.lua"), DEP.formatted(30));
                    until(server, module, () -> b.version() != old, "另一 Ref 的订阅被提前撤销");
                    expect(b, 3, 31);
                    view.selectControlPack("custom:B");
                    until(server, module, b::isClosed, "换包后旧 Ref 没有失效");
                    reject(source, ENTRY, b.refKey());
                    var fresh = open(source);
                    expect(fresh, 1, 11);
                    var savedKey = fresh.refKey();
                    module.closeFiles();
                    until(server, module, () -> fresh.isClosed() && web.getNode(ENTRY).isEmpty(), "关闭后仍持有文件网");
                    view.saveOnRelease();
                    check(view.release(LuaRefIndex.KEY), "测试没有实际释放索引模块");
                    check(database.luaRefs().find(savedKey).isPresent(), "重新读取数据库未恢复 refKey");
                    var first = source.instantiateFile(ENTRY, savedKey).toCompletableFuture();
                    var second = source.instantiateFile(ENTRY, savedKey).toCompletableFuture();
                    var restored = first.get(5, SECONDS);
                    check(restored == second.get(5, SECONDS) && restored != fresh && restored.refKey().equals(savedKey),
                            "同一 refKey 的并发恢复创建了多个实例");
                    restored.close();
                    until(server, module, () -> restored.isClosed() && web.getNode(ENTRY).isEmpty(), "重复恢复多持有了文件网");
                } finally { backend.saveOnRelease(); }
            }
        } finally {
            try (var paths = Files.walk(game)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("LuaFileRuntimeCheck OK");
    }

    private static LuaRef open(LuaSession source) throws Exception {
        return source.instantiateFile(ENTRY).toCompletableFuture().get(5, SECONDS);
    }

    private static LuaRef reuse(LuaSession source, UUID key) throws Exception {
        return source.instantiateFile(ENTRY, key).toCompletableFuture().get(5, SECONDS);
    }

    private static void reject(LuaSession source, String path, UUID key) throws Exception {
        try {
            source.instantiateFile(path, key).toCompletableFuture().get(5, SECONDS);
            throw new AssertionError("无效的 refKey 不应成功 " + key);
        } catch (ExecutionException expected) {
            if (!(expected.getCause() instanceof IllegalArgumentException)) throw expected;
        }
    }

    private static void expect(LuaRef ref, long count, long shared) throws InterruptedException {
        var frame = ref.call("read");
        done(frame);
        var actual = frame.results().stream().map(ValueContainer::toJava).toList();
        check(actual.equals(List.of(count, shared)), "计数不匹配 " + actual + " / " + count + "," + shared);
    }

    private static void done(LuaFrame frame) throws InterruptedException {
        if (!frame.await(5, SECONDS) || frame.state() != LuaFrame.State.DONE) {
            throw new AssertionError("Lua 文件调用失败 " + frame.state(), frame.error());
        }
    }

    private static void until(ServerDatabaseRegistryImpl db, LuaModuleImpl module, BooleanSupplier test, String message)
            throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(6);
        while (!test.getAsBoolean() && System.nanoTime() < deadline) {
            db.pollFileChanges();
            module.executor().beat(new Object());
            Thread.sleep(10);
        }
        check(test.getAsBoolean(), message);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
