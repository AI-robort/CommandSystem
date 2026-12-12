package org.blackhuhu.commandsystem.subsystem.database.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaExecutorImpl;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaKernelImpl;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaSchedulerCheck;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** 在与 LuaRuntimeCheck 相同的 Cobalt 环境中，按两次世界启动验证真实数据库入口。 */
public final class LuaAccountCheck {
    private static final String SCRIPT = """
            local shared = 0
            score = 0
            function park() flow.sleep(1000) end
            function add(delta)
                shared = shared + 1
                score = score + delta
                return score, shared
            end
            function pause(delta)
                score = score + delta
                return accountProbe.waitForSave(score)
            end
            """;

    private record Visit(UUID account, UUID call, int score) {}

    private static final class World implements AutoCloseable {
        final DataObjectCodecImpl objects = DataObjectTypeRegister.builtins().create();
        final LuaKernelImpl kernel = new LuaKernelImpl();
        final AccountSavedData saved;
        final ServerDatabaseRegistryImpl database;
        final LinkedBlockingQueue<Visit> visits = new LinkedBlockingQueue<>();
        final CompletableFuture<List<DataValue>> resume = new CompletableFuture<>();

        World(Path directory, CompoundTag source) {
            saved = new AccountSavedData(objects, source);
            database = saved.database();
            database.registerDatabaseMethod(FileWeb.KEY, new ModuleHandle<>(FileWebImpl.class));
            database.registerDatabaseMethod(LuaCodeLibrary.KEY, new ModuleHandle<>(LuaCodeLibraryImpl.class));
            database.<LuaCodeLibrary>registerDataGetter("probe.saved", LuaCodeLibrary.KEY,
                    (library, data) -> data.with("count", library.snapshot().refs().size()));
            var lua = new LuaFileNodeFactory();
            database.attachFileWeb(new FileWebRuntime(directory, () -> ResourceProvider.EMPTY,
                    suffix -> suffix.equals("lua") ? lua : null));
            var empty = objects.builder().build();
            database.init(empty);
            kernel.bind(Side.SERVER, objects, (db, input) -> CompletableFuture.failedFuture(
                    new UnsupportedOperationException("测试不发送指令")));
            kernel.init(empty);
            kernel.functions().register("accountProbe", "waitForSave", Side.SERVER, LuaCallable.RunThread.LUA,
                    (context, args) -> {
                        var scope = (ServerDatabaseRegistry) context.database();
                        var id = scope.account().get(ServerDatabaseRegistry.ACCOUNT_ID, UUID.class);
                        visits.add(new Visit(id, context.callId(), number(args, 0)));
                        return resume;
                    });
            database.attachLua(kernel, objects);
        }

        LuaCodeLibrary library(UUID id) {
            return database.storageByAccount(id).orElseThrow().get(LuaCodeLibrary.KEY, LuaCodeLibrary.class)
                    .orElseThrow();
        }

        int number(List<DataValue> args, int index) {
            return objects.registry().toJava(args.get(index), Number.class).intValue();
        }

        void add(LuaRef ref, long value, int score, int shared) throws Exception {
            var frame = ref.call("add", objects.registry().fromJava(value));
            var values = frame.results().toCompletableFuture().get(10, TimeUnit.SECONDS);
            check(number(values, 0) == score && number(values, 1) == shared, "账号、私有字段或 local 隔离错误");
        }

        @Override public void close() {
            try { kernel.close(); } finally { database.close(); }
        }
    }

    public static void run() throws Exception {
        Path dir = Files.createTempDirectory("lua-account-");
        Path file = dir.resolve("main.lua");
        UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        CompoundTag tag;
        UUID running, idle, other, call, queued;
        try {
            Files.writeString(file, SCRIPT);
            try (var first = new World(dir, null)) {
                var master = first.database;
                var account = first.objects.builder().put("accountId", a).put("playerId", player).build();
                master.putAccount(a, account);
                master.putAccount(b, account.with("accountId", b));
                var old = master.forPlayer(player);
                var library = old.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
                check(library == first.library(a), "两条查询路径没有复用账号库");
                var ref = library.instantiate("main.lua");
                var sibling = library.instantiate("main.lua");
                running = ref.refKey();
                idle = sibling.refKey();
                first.add(ref, 1, 1, 1);
                first.add(sibling, 2, 2, 2);
                check(!old.release(LuaCodeLibrary.KEY), "还有 Ref 时错误释放库");
                master.bindAccount(player, b);
                var secondAccount = first.library(b);
                check(secondAccount != library, "两个账号共用代码库");
                LuaSchedulerCheck.capacity(first.kernel, library, secondAccount, dir);
                var separate = secondAccount.instantiate("main.lua");
                other = separate.refKey();
                first.add(separate, 3, 3, 1);
                first.saved.save(new CompoundTag(), null);
                check(!first.saved.isDirty(), "存档后仍置脏");
                var frame = ref.call("pause", first.objects.registry().fromJava(7L));
                call = frame.invocation().callId();
                check(new Visit(a, call, 8).equals(first.visits.poll(10, TimeUnit.SECONDS)),
                        "切号后原库访问了其他账号或丢失绑定");
                queued = ref.call("pause", first.objects.registry().fromJava(9L)).invocation().callId();
                check(first.saved.isDirty(), "未完成调用没有置脏");
                tag = first.saved.save(new CompoundTag(), null);
            }
            checkBackpressure(dir, tag, a, b, other, call, queued);
            try (var next = new World(dir, tag)) {
                var master = next.database;
                var selected = (ServerDatabaseRegistryImpl) master.forPlayer(player);
                check(selected.luaSnapshot() == null, "读档提前加载了账号库");
                master.replayLua();
                master.replayLua();
                check(new Visit(a, call, 15).equals(next.visits.poll(10, TimeUnit.SECONDS)),
                        "重跑应恢复私有值、沿用调用标识并从头执行");
                check(selected.luaSnapshot() == null, "启动重跑加载了没有待执行请求的账号");
                var count = selected.read("probe.saved", next.objects.builder().build())
                        .toCompletableFuture().get(10, TimeUnit.SECONDS).getInt("count");
                check(count == 1, "通过读取方法首次访问时没有绑定并恢复账号存档");
                var library = next.library(a);
                check(library.pendingCalls().stream().map(LuaRef.Invocation::callId).toList().equals(List.of(call, queued)),
                        "读档重跑时丢失、重复或重排了挂起和排队的调用");
                var same = library.ref(running).orElseThrow();
                next.resume.complete(List.of());
                check(new Visit(a, queued, 24).equals(next.visits.poll(10, TimeUnit.SECONDS)),
                        "排队请求未按原标识、账号、实参和顺序执行");
                next.add(same, 0, 24, 1);
                check(library.pendingCalls().isEmpty() && next.visits.isEmpty(), "重跑未正确结束或重复执行");
                var sibling = library.ref(idle).orElseThrow();
                next.add(sibling, 0, 2, 2);
                check(library.ref(other).isEmpty(), "另一账号的 Ref 可以按键读取");
                next.add(next.library(b).ref(other).orElseThrow(), 0, 3, 1);
                next.saved.save(new CompoundTag(), null);
                same.close();
                sibling.close();
                check(next.saved.isDirty(), "注销 Ref 没有置脏");
                check(master.storageByAccount(a).orElseThrow().release(LuaCodeLibrary.KEY), "空闲库未释放");
                var cleared = next.saved.save(new CompoundTag(), null);
                try (var last = new AccountSavedData(next.objects, cleared).database()) {
                    check(!last.snapshot().lua().containsKey(a) && last.snapshot().lua().get(b).refs().containsKey(other),
                            "已清空账号旧值复活或影响其他账号");
                }
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    /** B 先占满接收额度，A 的两个存档请求必须留在库中，等到有空位再重跑。 */
    private static void checkBackpressure(Path dir, CompoundTag tag, UUID a, UUID b, UUID other,
                                          UUID call, UUID queued) throws Exception {
        try (var world = new World(dir, tag)) {
            var executor = world.kernel.executor();
            var busy = world.library(b).ref(other).orElseThrow();
            for (int i = 0; i < 65_534; i++) busy.call("park");
            var one = busy.call("park");
            var two = busy.call("park");
            try {
                busy.call("park");
                throw new AssertionError("超过请求上限却未拒绝");
            } catch (LuaExecutorImpl.QueueFullException expected) {
                check(world.library(b).pendingCalls().size() == 65_536, "拒绝提交后污染队列");
            }
            world.database.replayLua();
            var saved = world.library(a).snapshot().pendingCalls();
            check(saved.stream().map(LuaRef.Invocation::callId).toList().equals(List.of(call, queued)),
                    "容量不足时丢失了重跑请求");
            for (var frame : List.of(one, two)) {
                check(executor.cancel(frame), "无法释放请求名额");
                frame.results().handle((v, e) -> e).toCompletableFuture().get(10, TimeUnit.SECONDS);
            }
            executor.tick();
            check(new Visit(a, call, 15).equals(world.visits.poll(10, TimeUnit.SECONDS)), "首条请求未恢复");
            world.resume.complete(List.of());
            check(new Visit(a, queued, 24).equals(world.visits.poll(10, TimeUnit.SECONDS)), "后续请求未按序恢复");
            check(executor.cancelFrames(busy) == 65_534, "批量取消遗漏请求");
        }
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}
