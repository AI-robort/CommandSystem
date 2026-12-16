package org.blackhuhu.commandsystem.auto_register.database.test;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaCallable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry.Context;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunThread;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaThread;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.function.LibFunction;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 仅供独立开发客户端使用。两端各自通过 FML 注册同一前缀。 */
public abstract class TestDatabase implements Module {
    DataObject empty;

    @Override public void init(DataObject data) { empty = data; }
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}

    /** 每端各有一对脚本。只有两个不同工作线程同时进入同一个 VM，屏障才会放行。 */
    @Version("1")
    @LuaApiHost(prefix = "schedule")
    public static final class ParallelHost {
        static final Set<LuaState> allStates = ConcurrentHashMap.newKeySet();
        private LuaModule owner;

        private static final class Pair {
            final CyclicBarrier barrier = new CyclicBarrier(2);
            final Set<Thread> workers = ConcurrentHashMap.newKeySet();
            final Set<LuaThread> coroutines = ConcurrentHashMap.newKeySet();
        }

        @LuaCallable(runThread = RunThread.MINECRAFT)
        public String mainThread(Context caller) {
            boolean correctThread = caller.source() == RunSide.CLIENT
                    ? net.minecraft.client.Minecraft.getInstance().isSameThread()
                    : net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer().isSameThread();
            if (!correctThread || owner.executor().currentFrame() != null) {
                throw new IllegalStateException("宿主未切换到对应游戏主线程或携带了 Lua 帧");
            }
            return caller.callId().toString();
        }

        @LuaCallable(factory = true)
        public LuaFunctionContainer meet(LuaModule module) {
            owner = module;
            return new LuaFunctionContainer() {
                private final ConcurrentHashMap<Integer, Pair> rounds = new ConcurrentHashMap<>();
                private final Set<LuaState> states = ConcurrentHashMap.newKeySet();
                private final Set<UUID> ids = ConcurrentHashMap.newKeySet();

                @Override public String name() { return "meet"; }
                @Override public RunSide runSide() { return RunSide.BOTH; }
                @Override public LuaValue luaFunction() {
                    return LibFunction.createV((vm, args) -> {
                        var frame = module.executor().currentFrame();
                        var coroutine = vm.getCurrentThread();
                        if (frame == null || coroutine == vm.getMainThread()) throw LuaValues.utf8Error("缺少活动帧");
                        if (!ids.add(frame.callId())) throw LuaValues.utf8Error("回调复用了前一帧的调用 ID");
                        int round = args.count() == 0 ? 0 : args.first().checkInteger();
                        var pair = rounds.computeIfAbsent(round, ignored -> new Pair());
                        pair.workers.add(Thread.currentThread());
                        pair.coroutines.add(coroutine);
                        states.add(vm);
                        allStates.add(vm);
                        try {
                            pair.barrier.await(5, TimeUnit.SECONDS);
                        } catch (Exception failure) {
                            throw LuaValues.utf8Error(module.side() + " Lua 并行屏障失败 " + failure);
                        }
                        if (pair.workers.size() != 2 || pair.coroutines.size() != 2 || states.size() != 1
                                || vm.getCurrentThread() != coroutine || module.executor().currentFrame() != frame) {
                            throw LuaValues.utf8Error(module.side() + " Lua 帧或协程隔离失败");
                        }
                        return LuaValues.toValue(frame.callId().toString());
                    });
                }
            };
        }
    }

    /** 与客户端直接读取共享同一条远端订阅，分别持有本地标记。 */
    @Version("1")
    @BackendMethod(key = "healthProbe", side = Side.CLIENT)
    public static final class HealthQuery extends TestDatabase {
        static final String PATH = "test:0042/health";
        static final AtomicInteger calls = new AtomicInteger();

        @Command(template = "probe client <slot:string>", side = Side.SERVER)
        private DataObject fromServer(CommandFrame frame, DataObject args) {
            if (frame.source().side() != Side.SERVER || frame.player().isPresent()
                    || !net.minecraft.client.Minecraft.getInstance().isSameThread()) throw new SecurityException();
            return args.with("executed", "client");
        }

        @Command(template = "probe health", side = Side.CLIENT)
        private CompletionStage<DataObject> health(DataObject args, DirtyMarkTransfer dirty) {
            if (dirty == null) throw new IllegalArgumentException("missing Lua watch mark");
            calls.incrementAndGet();
            return DatabaseNetwork.client().read(PATH, args.with("extra", true), dirty);
        }
    }

    /** 服务端脚本只通过宿主为当前玩家注入的账号视图读取。每次刷新都复核账号。 */
    @Version("1")
    @BackendMethod(key = "healthProbe", side = Side.SERVER)
    public static final class ServerHealthQuery extends TestDatabase {
        static final UUID ACCOUNT = UUID.randomUUID();
        static final List<DataHandle> issued = new java.util.concurrent.CopyOnWriteArrayList<>();
        static final AtomicInteger calls = new AtomicInteger();

        @Command(template = "probe server <slot:string>", side = Side.CLIENT)
        private DataObject fromClient(CommandFrame frame, DataObject args) {
            if (frame.source().side() != Side.CLIENT || !frame.server().orElseThrow().isSameThread()
                    || !frame.player().orElseThrow().getUUID().equals(frame.source().id())
                    || !ACCOUNT.equals(frame.source().accountId().orElseThrow())) throw new SecurityException();
            return args.with("executed", "server");
        }

        @Command(template = "probe health", side = Side.SERVER)
        private DataObject health(CommandFrame frame, DataObject args, DirtyMarkTransfer dirty) {
            if (dirty == null) throw new IllegalArgumentException("missing server Lua watch mark");
            if (!ACCOUNT.equals(frame.source().accountId().orElseThrow()) || !frame.server().orElseThrow().isSameThread()
                    || !frame.player().orElseThrow().getUUID().equals(frame.source().id())) {
                throw new SecurityException("wrong server Lua account");
            }
            calls.incrementAndGet();
            var handle = frame.database().open("test:selection", args.with("entities", List.of("0042", "hidden")));
            if (!handle.scope("health").getList("entities").equals(args.with("ids", List.of("0042")).getList("ids")))
                throw new AssertionError("wrong handle scope");
            issued.add(handle);
            return handle.call("health", args.with("extra", true), dirty);
        }
    }

    @Version("1")
    @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "serverStartup", side = Side.SERVER)
    public static final class ServerStartup extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "server_startup");
            }
        }
    }

    @Version("1")
    @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "localProbe", side = Side.CLIENT)
    public static final class LocalFiles extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "local_probe") {
                    @Override public java.util.List<RegistrationPath> directories() {
                        return java.util.List.of(
                            new RegistrationPath(this, "templates"),
                            new RegistrationPath(this, "icons"));
                    }
                };
            }
        }
    }

    @Version("1")
    @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "testFiles", side = Side.CLIENT)
    public static final class ProbeFiles extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "test");
            }
        }
    }

    @Version("1")
    @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "htmlProbe", side = Side.CLIENT)
    public static final class HtmlFiles extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "html_probe");
            }
        }
    }

    @Version("1")
    @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "luaProbe", side = Side.COMMON)
    public static final class LuaFiles extends FileDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "lua_probe");
            }
        }
    }

    /** 两个根使用相同的子模块键和路径，分别验证业务参数和文件快照。 */
    @Version("1")
    @RegisterFileMethod(parent = "localProbe", key = "probe", side = Side.CLIENT)
    public static final class ConfigChild extends TestDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "checks");
            }
        }

        static final AtomicInteger created = new AtomicInteger();
        static final AtomicInteger saved = new AtomicInteger();
        final int instance = created.incrementAndGet();

        @DataGetter(key = "chain/<id>.txt", side = Side.CLIENT)
        private DataObject read(DataObject args) { return args.with("instance", instance); }

        @Override public void saveOnRelease() { saved.incrementAndGet(); }
    }

    @Version("1")
    @RegisterFileMethod(key = "nested", parent = "localProbe:probe", side = Side.CLIENT)
    public static final class Nested extends TestDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "inner");
            }
        }

        static final AtomicInteger created = new AtomicInteger();

        public Nested() {
            if (ConfigChild.created.get() == 0) throw new AssertionError("子项先于上级加载");
            created.incrementAndGet();
        }

        @DataGetter(key = "leaf.txt", side = Side.CLIENT)
        DataObject leaf(FileSource.Snapshot file) { return empty.with("text", new String(file.bytes(), UTF_8)); }
    }

    @Version("1")
    @RegisterFileMethod(key = "idle", parent = "localProbe:probe", side = Side.CLIENT)
    public static final class IdleChild extends TestDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "override") {
                    @Override public String rootPath() { return "local_probe/relocated/"; }
                };
            }
        }

        static final AtomicInteger created = new AtomicInteger();

        public IdleChild() { created.incrementAndGet(); }

        @DataGetter(key = "idle/<id>", side = Side.CLIENT)
        private DataObject read(DataObject args) { throw new AssertionError("unexpected sibling call"); }
    }

    @Version("1")
    @RegisterFileMethod(parent = "controlPack", key = "probe", side = Side.CLIENT)
    public static final class PackChild extends TestDatabase {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "chain");
            }
        }

        static final AtomicInteger created = new AtomicInteger();
        final AtomicInteger calls = new AtomicInteger();

        public PackChild() { created.incrementAndGet(); }

        @Bake(preload = false, persistent = false)
        @DataGetter(key = "<id>.txt", side = Side.CLIENT)
        private DataObject read(FileSource.Snapshot file) {
            calls.incrementAndGet();
            return empty.with("body", new String(file.bytes(), UTF_8));
        }
    }

    /** 测试页用一条固定依赖验证文件网沿引用通知入口。 */
    @Version("1")
    @RegisterWebNodeFactory(suffix = "probe", side = Side.CLIENT)
    public static final class Pages implements WebNodeFactory.WithImports<String> {
        @Override public Class<String> type() { return String.class; }
        @Override public String parse(String path, byte[] bytes) { return new String(bytes, UTF_8); }
        @Override public List<String> imports(String data) {
            return data.equals("index.probe") ? List.of("pages/main.probe") : List.of();
        }
    }

    @Version("1")
    @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "test", side = Side.CLIENT)
    public static final class Client extends TestDatabase implements FileSource.Indexed {
        private static final String PREFIX = "testFiles:";
        final Set<String> baked = ConcurrentHashMap.newKeySet();
        final AtomicInteger calls = new AtomicInteger();

        @DataGetter(key = "owners/<id>/tag", side = Side.CLIENT)
        private DataObject tag(DataObject args) {
            return args.with("local", true);
        }

        @Bake
        @DataGetter(key = "index.probe", side = Side.CLIENT)
        private DataObject index(Snapshot file) { return page("index", file); }

        @Bake
        @DataGetter(key = "<folder>/<name>.probe", side = Side.CLIENT)
        private DataObject single(Snapshot file) { return page("single", file); }

        @Bake
        @DataGetter(key = "docs/**/<name>.probe", side = Side.CLIENT)
        private DataObject recursive(Snapshot file) { return page("recursive", file); }

        @Bake(preload = false)
        @DataGetter(key = "pages/manual.probe", side = Side.CLIENT)
        private DataObject manual(Snapshot file) { return page("manual", file); }

        private DataObject page(String route, Snapshot file) {
            calls.incrementAndGet();
            return empty.with("route", route).with("body", new String(file.bytes(), UTF_8));
        }

        // 通过另一个真实注册的文件根转发，验证转发时预热进度和监听不会重复计数。
        @Override public Iterable<String> fileKeys() {
            return DatabaseNetwork.client().fileRoot("testFiles").files().toCompletableFuture().join();
        }

        @Override public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
            return DatabaseNetwork.client().readFile(PREFIX + key, dirty);
        }

        @Override public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker, DirtyMarkTransfer dirty) {
            return DatabaseNetwork.client().bakeFile(PREFIX + key, baker, dirty).thenApply(value -> {
                baked.add(key);
                return value;
            });
        }

        @Override public void unwatchFile(String key, DirtyMarkTransfer dirty) {
            DatabaseNetwork.client().unwatchFile(PREFIX + key, dirty);
        }
    }

    @Version("1")
    @RegisterDatabase(key = "test", side = Side.SERVER)
    public static final class Server extends TestDatabase {
        private final DirtyListeners listeners = new DirtyListeners();
        private volatile int health = 90;

        @RegisterDataHandle(key = "selection")
        private DataHandle selection(CommandFrame frame, DataObject request) {
            if (!frame.source().accountId().orElseThrow().equals(ServerHealthQuery.ACCOUNT)
                    || request.getList("entities").size() != 2) throw new SecurityException();
            return frame.database().handle().bind("health", empty.with("entities", List.of("0042")),
                    (data, dirty) -> health(data.with("id", "0042"), dirty)).build();
        }

        @DataGetter(key = "<id>/health", side = Side.COMMON)
        private DataObject health(DataObject args, DirtyMarkTransfer dirty) {
            listeners.add(dirty);
            return args.with("health", health).with("thread", Thread.currentThread().getName());
        }

        @DataGetter(key = "admin/health", side = Side.SERVER)
        private DataObject admin(DataObject args) {
            throw new AssertionError("客户端调用了服务端私有路径");
        }

        void update(int nextHealth) {
            health = nextHealth;
            listeners.markDirty();
        }
    }
}
