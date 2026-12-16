package org.blackhuhu.commandsystem.auto_register.database.test;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaSession;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.BuildGameProbe;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 在专用单人世界验证真实登录、数据库载荷和文件通知。每个阶段在后续客户端 tick 检查异步结果。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class DatabaseClientCheck {
    private enum Step {
        TITLE, WORLD, KEYS, DRONE, PACK_SCREEN, BIND, NESTED, CHAIN, REBUILD, PACK, PACK_READ, UNPACK,
        PRELOAD, READ, DIRTY, REFRESH, REMOTE, SIGNAL, VERIFY, LUA_FILES, HTML, DASHBOARD, BAKE_HUD, IMPORTS, STOP
    }

    private static final String REPORT = System.getProperty("commandsystem.databaseCheck");
    private static final String MAIN = "test:pages/main.probe";
    private static final String HEALTH = TestDatabase.HealthQuery.PATH;
    private static final List<Long> LUA_HEALTH = List.of(90L, 75L, 60L);
    private static final String CHILD_PATH = "chain/0042.txt";
    private static final Set<String> EXPECTED = Set.of("index.probe", "pages/main.probe",
            "docs/intro.probe", "docs/help/deep/index.probe");
    private static final UUID ACCOUNT = TestDatabase.ServerHealthQuery.ACCOUNT;
    private static final DirtyMarkTransfer fileMark = new DirtyMarkTransfer();
    private static final DirtyMarkTransfer webMark = new DirtyMarkTransfer();
    private static final AtomicInteger serverCallbacks = new AtomicInteger();
    private static final DirtyMarkTransfer serverMark = new DirtyMarkTransfer(serverCallbacks::incrementAndGet);
    private static final LuaProbe clientLua = new LuaProbe("client", TestDatabase.HealthQuery.calls);
    private static final LuaProbe serverLua = new LuaProbe("server", TestDatabase.ServerHealthQuery.calls);
    private static int round;
    private static LuaFileGameCheck luaFiles;
    private static HtmlGameCheck html;
    private static DashboardGameCheck dashboard;
    private static BakeHudGameCheck hud;
    private static ImportGameCheck imports;
    private static PackGameCheck packCheck;
    private static DroneGameCheck drone;
    private static KeyBindingsGameCheck keys;

    @SubscribeEvent
    public static void levelFrame(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) {
        if (step == Step.DRONE) drone.frame(event);
    }

    @SubscribeEvent
    public static void living(net.neoforged.neoforge.client.event.RenderLivingEvent.Post<?, ?> event) {
        if (step == Step.DRONE) drone.living(event);
    }

    @SubscribeEvent
    public static void observeBakeHud(net.neoforged.neoforge.client.event.RenderGuiLayerEvent.Post event) {
        if (step == Step.BAKE_HUD) hud.observe(event);
    }

    @SubscribeEvent
    public static void draw(net.neoforged.neoforge.client.event.RenderGuiEvent.Post event) {
        if (step == Step.HTML && html != null) html.render(event.getGuiGraphics());
        if (step == Step.IMPORTS && imports != null) imports.render(event.getGuiGraphics());
    }
    private static Step step = Step.TITLE;
    private static int ticks, since;
    private static Path root;
    private static TestDatabase.Client source;
    private static FileWebReader web;
    private static CompletableFuture<WebNode<String>> entry;
    private static CompletableFuture<DataObject> childRead;
    private static DataObject empty;
    private static UUID player;
    private static String serverThread;
    private static CompletableFuture<?> pending = CompletableFuture.completedFuture(null);

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || step == Step.STOP) return;
        var game = Minecraft.getInstance();
        try {
            if (++ticks - since > 1800) throw new AssertionError("timeout " + step + ", screen=" + game.screen);
            if (!pending.isDone()) return;
            pending.join();
            run(game);
        } catch (Throwable failure) {
            var text = new StringWriter();
            failure.printStackTrace(new PrintWriter(text));
            try { log("FAIL step=" + step + "\n" + text); }
            finally {
                step = Step.STOP;
                if (luaFiles != null) luaFiles.close();
                if (html != null) html.close();
                if (hud != null) hud.close();
                if (imports != null) imports.close();
                clientLua.close();
                serverLua.close();
                game.stop();
            }
        }
    }

    private static void run(Minecraft game) throws IOException {
        var client = DatabaseNetwork.client();
        var server = game.getSingleplayerServer();
        switch (step) {
            case TITLE -> {
                if (!(game.screen instanceof TitleScreen) || game.getOverlay() != null) return;
                PackGameCheck.beforeWorld(DatabaseClientCheck::log);
                if (Boolean.getBoolean("commandsystem.droneCheck")) DroneGameCheck.beforeWorld();
                if (Boolean.getBoolean("commandsystem.keyBindingsCheck")) KeyBindingsGameCheck.beforeWorld();
                var project = DatabasePaths.root();
                check(Files.isDirectory(project.resolve("local_probe/checks/inner")) && Files.isDirectory(project.resolve("local_probe/relocated/override"))
                        && Files.isDirectory(project.resolve("server_startup")) && Files.notExists(project.resolve("local_probe/checks/override"))
                        && Files.notExists(project.resolve("chain")) && Files.notExists(project.resolve("command_system")),
                        "注册目录未继承上级、重写未生效或误建包内目录");
                check(Files.isDirectory(project.resolve("local_probe/templates"))
                        && Files.isDirectory(project.resolve("local_probe/icons")) && Files.isDirectory(project.resolve("test")),
                        "附属目录或独立文件根未创建");
                check(client.has("command_system", Module.class) && !client.has("CustomGuiSetting", FileModule.class)
                        && filesOf(client).has("CustomGuiSetting", FileModule.class)
                        && filesOf(client).has("shared", FileModule.class) && filesOf(client).has("components", FileModule.class)
                        && filesOf(client).has("common", FileModule.class), "文件来源未归属 command_system");
                check(TestDatabase.ConfigChild.created.get() == 0 && TestDatabase.Nested.created.get() == 0
                        && TestDatabase.IdleChild.created.get() == 0 && TestDatabase.PackChild.created.get() == 0,
                        "创建目录提前实例化了业务模块");
                Files.writeString(project.resolve("local_probe/checks/inner/leaf.txt"), "nested", UTF_8);
                log("DIRECTORY_TREE title=true inherited=local_probe/checks/inner override=local_probe/relocated/override extras=true oldRoot=false server=true lazy=true virtualPack=true");
                check(filesOf(client).has("test", FileSource.Indexed.class), "FML did not register test");
                empty = AutoRegistryHandler.createDataObjects().builder().build();
                root = DatabasePaths.root().resolve("test");
                for (String path : EXPECTED) write(path, path);
                write("pages/manual.probe", "manual");
                write("pages/main.probe.bak", "ignore");
                write("pages/extra/wrong.probe", "ignore");
                if (!Boolean.getBoolean("commandsystem.controlPackCheck") && !PackGameCheck.CUSTOM
                        && !Boolean.getBoolean("commandsystem.droneCheck") && !Boolean.getBoolean("commandsystem.keyBindingsCheck")) {
                    check(BuildGameProbe.read(filesOf(client)).values().containsKey("client_build"), "项目默认 Build 未加载");
                    write(project.resolve("shared/build-probe.json"), "{\"import\":\"missing.txt\"}");
                    write(project.resolve("shared/build-probe.lua"), "return {}");
                    write(project.resolve(Build.FILE_NAME), """
                            {"owner":"project","extra":5,"client_build":{"gui":{"selector":"CustomGuiSetting:gui.json"}},
                             "common_build":{"settings":{"probe":{"path":"shared:build-probe.json","params":{"limit":7}}}},
                             "server_build":{"lua":{"main":"shared:build-probe.lua"}}}
                            """);
                    var pack = project.resolve("custom/probe");
                    write(pack.resolve("plain.json"), "{\"import\":\"missing.txt\"}");
                    write(pack.resolve(Build.FILE_NAME), """
                            {"owner":"pack","import":"missing.lua","manifest":{},
                             "common_build":{"settings":{"probe":{"path":"plain.json","params":{"limit":7}}}},
                             "client_build":{"gui":{"drone":"drone_selector/gui.json"},
                               "settings":{"child":"%s","extra":"ui/main.html"}},
                             "server_build":{"lua":{"main":"rules.lua"}}}
                            """.formatted(CHILD_PATH));
                    log("BUILD title=true beforeAccount=true");
                    write(pack.resolve("drone_selector/gui.json"), "{\"import\":{\"main\":\"pages/main.html\"},\"layers\":[{\"key\":\"html\",\"data\":{\"page\":\"main\"}}]}");
                    write(pack.resolve("drone_selector/pages/main.html"), "<template><text text='probe'/></template>");
                    write(pack.resolve("ui/main.html"), "<template/>");
                    write(pack.resolve(CHILD_PATH), "pack child");
                    write(pack.resolve("rules.lua"), "return {}");
                }
                advance(Step.WORLD, "STARTING registered=test files=" + root);
                game.createWorldOpenFlows().createFreshLevel("database_check",
                        new LevelSettings("Database check", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                                true, new GameRules(), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(733L, false, false),
                        registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                                .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), game.screen);
            }
            case WORLD -> {
                if (server == null || game.player == null || game.level == null || game.screen != null) return;
                player = game.player.getUUID();
                if (Boolean.getBoolean("commandsystem.keyBindingsCheck")) {
                    keys = new KeyBindingsGameCheck(DatabaseClientCheck::log);
                    advance(Step.KEYS, "IN_WORLD keybindings");
                    return;
                }
                if (Boolean.getBoolean("commandsystem.droneCheck")) {
                    drone = new DroneGameCheck(game, DatabaseClientCheck::log);
                    advance(Step.DRONE, "IN_WORLD drone");
                    return;
                }
                if (Boolean.getBoolean("commandsystem.controlPackCheck") || PackGameCheck.CUSTOM) {
                    packCheck = new PackGameCheck(game, DatabaseClientCheck::log);
                    advance(Step.PACK_SCREEN, "IN_WORLD control_pack");
                    return;
                }
                pending = server.submit(() -> {
                    serverThread = Thread.currentThread().getName();
                    var database = DatabaseNetwork.server(server);
                    var build = BuildGameProbe.read(filesOf(database));
                    check(build.getInt("extra") == 5 && build.getString("owner").equals("project"),
                            "项目 Build 提前解析了字段或借用了客户端实例");
                    check(database.accountByPlayer(player).isEmpty(), "world is not fresh");
                    database.putAccount(ACCOUNT, empty.with("playerId", player).with("accountId", ACCOUNT));
                });
                advance(Step.BIND, "IN_WORLD integrated=true dimension=" + game.level.dimension().location());
            }
            case DRONE, PACK_SCREEN, KEYS -> {
                boolean finished = switch (step) {
                    case DRONE -> drone.tick(game);
                    case KEYS -> keys.tick(game);
                    default -> packCheck.tick(game);
                };
                if (!finished) return;
                step = Step.STOP;
                game.level.disconnect();
                game.disconnect();
                check(game.getSingleplayerServer() == null, "server still attached");
                log("PASS");
                game.stop();
            }
            case BIND -> {
                if (client.accountTag() == null || !ACCOUNT.equals(client.accountTag().account())) return;
                web = client.get(FileWeb.KEY, FileWebReader.class).orElseThrow();
                check(filesOf(client).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().isEmpty(),
                        "unexpected control pack in fresh world");
                check(client.get(ConstructionView.KEY, ConstructionView.class).orElseThrow().visible(null).isEmpty(),
                        "unexpected construction in fresh world");
                // 在 test: 文件代理取得监听前，直接从业务路径触发父子链，再释放整个配置模块。
                check(TestDatabase.ConfigChild.created.get() == 0 && !filesOf(client).release("localProbe"),
                        "configuration loaded before first read");
                pending = childRead = client.read("localProbe:checks/inner/leaf.txt", empty).toCompletableFuture();
                advance(Step.NESTED, "BOUND account=true fileWeb=true controlPack=true construction=true");
            }
            case NESTED -> {
                check(childRead.join().getString("text").equals("nested") && TestDatabase.Nested.created.get() == 1
                        && TestDatabase.ConfigChild.created.get() == 1 && TestDatabase.IdleChild.created.get() == 0,
                        "注册路径未按父子顺序读取");
                pending = childRead = client.read("localProbe:" + CHILD_PATH, empty).toCompletableFuture();
                advance(Step.CHAIN, "DIRECTORY_READ inherited=true parentFirst=true businessKeyUnchanged=true");
            }
            case CHAIN -> {
                verifyConfigChild(1);
                check(filesOf(client).release("localProbe") && TestDatabase.ConfigChild.saved.get() == 1,
                        "releasing parent did not save its child");
                pending = childRead = client.read("localProbe:" + CHILD_PATH, empty).toCompletableFuture();
                advance(Step.REBUILD, "CHAIN firstRead=1 sameInstance=true siblingLazy=true parentReleased=true");
            }
            case REBUILD -> {
                verifyConfigChild(2);
                pending = server.submit(() -> {
                    var account = DatabaseNetwork.server(server).forPlayer(player);
                    account.selectControlPack("custom:probe");
                    var pack = filesOf(account).get(ControlPack.KEY, ControlPack.class).orElseThrow();
                    var data = BuildGameProbe.read(pack);
                    check("pack".equals(data.getString("owner")) && "missing.lua".equals(data.getString("import")),
                            "包内 Build 数据丢失或提前解析了 import");
                });
                advance(Step.PACK, "CHAIN_REBUILT instance=2");
            }
            case PACK -> {
                if (!client.fileRoot(ControlPack.KEY).available()) return;
                check(TestDatabase.PackChild.created.get() == 0, "pack child loaded before demand");
                check(BuildGameProbe.read(filesOf(client)).values().containsKey("client_build")
                        && !filesOf(client).get(ControlPack.KEY, ControlPack.class).orElseThrow().has(Build.KEY, Module.class),
                        "客户端收到原始包配置或本地配置被覆盖");
                log("BUILD integrated=true projectAndPackSeparate=true rawImport=true clientPrivateDenied=true");
                pending = childRead = client.read(ControlPack.KEY + ":" + CHILD_PATH, empty).toCompletableFuture();
                advance(Step.PACK_READ, "CHAIN_PACK selected=custom:probe");
            }
            case PACK_READ -> {
                if (!BuildGameProbe.verified()) return;
                log("BUILD_PROBE projectAndPack=true logicalSides=2 params=true directRead=true noImplicitGraph=true");
                var pack = filesOf(client).get(ControlPack.KEY, ControlPack.class).orElseThrow();
                var child = (TestDatabase.PackChild) pack.get("probe", Module.class).orElseThrow();
                check(childRead.join().getString("body").equals("pack child")
                        && TestDatabase.PackChild.created.get() == 1 && child.calls.get() == 1,
                        "pack file and direct access did not share the child");
                pending = server.submit(() -> DatabaseNetwork.server(server).forPlayer(player).selectControlPack(null));
                advance(Step.UNPACK, "CHAIN_PACK_READ sharedChild=true fileBakes=1");
            }
            case UNPACK -> {
                if (client.fileRoot(ControlPack.KEY).available()) return;
                var config = filesOf(client).get("localProbe", FileModule.class).orElseThrow();
                check(((TestDatabase.ConfigChild) config.get("probe", Module.class).orElseThrow()).instance == 2
                        && TestDatabase.IdleChild.created.get() == 0, "pack selection affected config children");
                source = (TestDatabase.Client) filesOf(client).get("test", FileSource.Indexed.class).orElseThrow();
                advance(Step.PRELOAD, "CHAIN_ISOLATED packCleared=true configInstance=2 siblingLazy=true");
            }
            case PRELOAD -> {
                if (!source.baked.containsAll(EXPECTED) || ticks - since < 10 || client.bakeProgress("test").isPresent()) return;
                check(source.baked.equals(EXPECTED) && source.calls.get() == 4, "unexpected preload " + source.baked);
                var completed = ((CacheImpl) client.cache()).monitor().read(null);
                check(completed.total() == 4 && completed.completed() == 4 && completed.modules().equals(List.of("test")),
                        "文件预热和底层缓存重复计数 " + completed);
                log("BAKE_HUD preload=4/4 forwardedRootCountedOnce=true");
                entry = web.retainRoot("test:index.probe", String.class, webMark).toCompletableFuture();
                pending = CompletableFuture.allOf(
                        entry,
                        client.readFile("testFiles:pages/extra/wrong.probe", null).thenAccept(file ->
                                check(new String(file.bytes(), UTF_8).equals("ignore"), "嵌套原文要求额外处理方法")).toCompletableFuture(),
                        reject(client.readFile("command_system:test/index.probe", null), IllegalArgumentException.class),
                        reject(client.readFile("testFiles:../shared/index.probe", null), IllegalArgumentException.class),
                        page("test:index.probe", "index", "index.probe", null),
                        page(MAIN, "single", "pages/main.probe", fileMark),
                        page("test:docs/intro.probe", "recursive", "docs/intro.probe", null),
                        page("test:docs/help/deep/index.probe", "recursive", "docs/help/deep/index.probe", null),
                        client.readFile(MAIN, null).thenAccept(file -> check(new String(file.bytes(), UTF_8)
                                .equals("pages/main.probe"), "readFile did not return raw content")).toCompletableFuture(),
                        client.read("test:owners/007/tag", empty.with("extra", true)).thenAccept(data ->
                                check(data.getBoolean("local") && data.getBoolean("extra")
                                        && data.getString("id").equals("007"), "client parameters")).toCompletableFuture(),
                        reject(client.read("test:owners/007/tag", empty.with("id", "fake")), IllegalArgumentException.class),
                        reject(client.read("test:pages/../main.probe", empty), IllegalArgumentException.class),
                        reject(client.read("test:pages/extra/wrong.probe", empty), IllegalArgumentException.class),
                        reject(client.read("test:pages/main.probe.bak", empty), IllegalArgumentException.class));
                advance(Step.READ, "PRELOAD calls=4 paths=" + new TreeSet<>(source.baked));
            }
            case READ -> {
                check(entry.join().read(webMark).data().equals("index.probe") && !webMark.isDirty()
                        && web.getNode(MAIN).orElseThrow().read(webMark).data().equals("pages/main.probe"),
                        "missing file web dependency");
                check(source.calls.get() == 4 && !fileMark.isDirty(), "cache miss or premature notification");
                write("pages/main.probe", "changed");
                advance(Step.DIRTY, "CACHE hits=4 raw=true localId=007 invalidRejected=4");
            }
            case DIRTY -> {
                if (!fileMark.isDirty() || !webMark.isDirty() || ticks - since < 5) return;
                check(!client.markCleanIfCurrent(webMark), "stale graph was confirmed");
                check(source.calls.get() == 4 && !client.markCleanIfCurrent(fileMark), "stale read was confirmed");
                write("pages/late.probe", "added");
                pending = CompletableFuture.allOf(page(MAIN, "single", "changed", fileMark),
                        web.read(entry.join(), webMark).toCompletableFuture(),
                        page("test:pages/late.probe", "single", "added", null),
                        page("test:pages/manual.probe", "manual", "manual", null));
                advance(Step.REFRESH, "FILE_DIRTY automaticRebakes=0 staleConfirmation=false");
            }
            case REFRESH -> {
                check(client.markCleanIfCurrent(fileMark) && !fileMark.isDirty() && source.calls.get() == 7,
                        "refresh or bake count " + source.calls.get());
                client.unwatchFile(MAIN, fileMark);
                check(web.getNode(MAIN).orElseThrow().read(webMark).data().equals("changed")
                        && client.markCleanIfCurrent(webMark), "graph did not refresh");
                web.releaseRoot(entry.join(), webMark);
                check(web.getNode(MAIN).isEmpty() && web.getNode("test:index.probe").isEmpty(),
                        "released root still visible");
                log("FILE_WEB dependencyChanged=true refreshed=true released=true");
                var backend = DatabaseNetwork.clientBackend();
                clientLua.start(LuaSession.open(backend, null, null), LuaSession.open(backend, null, null));
                var startServerLua = server.submit(() -> {
                    var owner = server.getPlayerList().getPlayer(player);
                    check(owner != null, "server Lua player missing");
                    serverLua.start(DatabaseNetwork.serverLua(owner, null), DatabaseNetwork.serverLua(owner, null));
                });
                pending = CompletableFuture.allOf(startServerLua, health(90),
                        reject(client.read("test:admin/health", empty), SecurityException.class));
                advance(Step.REMOTE, "REFRESH changed=true added=true fixedLazy=true totalCalls=7");
            }
            case REMOTE -> {
                if (round == 0) {
                    if (!luaReady(1)) return;
                    check(TestDatabase.ParallelHost.allStates.size() == 2, "client and server shared a LuaState");
                    log("COMMAND_INTEGRATED C2S=2 S2C=2 mainThread=true repliesMatched=true");
                    log("LUA_PARALLEL sides=2 states=2 concurrentWorkersPerSide=2 isolatedCoroutines=true");
                }
                check(!serverMark.isDirty() && serverCallbacks.get() == round, "early network signal");
                round++;
                int nextHealth = 90 - 15 * round;
                pending = server.submit(() -> {
                    var db = DatabaseNetwork.server(server).forPlayer(player);
                    ((TestDatabase.Server) db.get("test", Module.class).orElseThrow()).update(nextHealth);
                });
                advance(Step.SIGNAL, "COMMON key=" + HEALTH + " thread=" + serverThread + " round=" + round);
            }
            case SIGNAL -> {
                if (serverCallbacks.get() < round) return;
                check(serverCallbacks.get() == round && serverMark.markClean(), "expected one callback per round");
                pending = health(90 - 15 * round);
                advance(Step.VERIFY, "NETWORK_DIRTY callbacks=" + serverCallbacks.get());
            }
            case VERIFY -> {
                if (ticks - since < 5) return;
                check(game.level != null && game.player != null && server != null, "disconnected during check");
                check(!serverMark.isDirty() && serverCallbacks.get() == round, "duplicate notification");
                // 60 时脚本退订。再实际更新到 45，验证普通读取仍能前进，脚本没有第四次读取或回调。
                if (!luaReady(Math.min(round + 1, LUA_HEALTH.size()))) return;
                if (round < 3) {
                    advance(Step.REMOTE, "VERIFIED health=" + (90 - 15 * round) + " callbacks=" + round
                            + " privateDenied=true clientLuaReplies=" + 2 * (round + 1) + " serverLuaReplies=" + 2 * (round + 1));
                    return;
                }
                var issued = TestDatabase.ServerHealthQuery.issued;
                check(issued.size() == 6 && issued.stream().allMatch(handle -> handle.isClosed()),
                        "server handles leaked after stop");
                log("DATA_HANDLES serverThread=true playerBound=true filtered=true watched=6 closed=6");
                log("LUA_CALLBACKS listenersPerSide=2 rounds=3 parallel=true tickResume=true mainThread=true");
                log("VERIFIED health=45 callbacks=3 luaHealth=" + LUA_HEALTH
                        + " clientLuaReads=" + clientLua.calls.get() + " serverLuaReads=" + serverLua.calls.get()
                        + " accountVerified=true unsubscribed=true serverTicks="
                        + server.getTickCount());
                clientLua.close();
                serverLua.close();
                luaFiles = new LuaFileGameCheck(server, player, DatabaseClientCheck::log);
                advance(Step.LUA_FILES, "LUA_FILES starting");
            }
            case LUA_FILES -> {
                if (!luaFiles.tick()) return;
                html = new HtmlGameCheck(empty, DatabaseClientCheck::log);
                advance(Step.HTML, "HTML starting");
            }
            case HTML -> {
                if (!html.tick()) return;
                html.close();
                dashboard = new DashboardGameCheck(empty, BuildGameProbe.projectWeb(), DatabaseClientCheck::log);
                advance(Step.DASHBOARD, "DASHBOARD starting");
            }
            case DASHBOARD -> {
                if (!dashboard.tick(game)) return;
                hud = new BakeHudGameCheck(DatabaseClientCheck::log);
                advance(Step.BAKE_HUD, "BAKE_HUD starting");
            }
            case BAKE_HUD -> {
                if (!hud.tick()) return;
                hud.close();
                imports = new ImportGameCheck(server, player, empty, web, DatabaseClientCheck::log);
                advance(Step.IMPORTS, "IMPORTS starting");
            }
            case IMPORTS -> {
                if (!imports.tick(game)) return;
                imports.close();
                step = Step.STOP;
                game.level.disconnect();
                game.disconnect();
                check(game.getSingleplayerServer() == null, "server still attached");
                log("DISCONNECTED");
                log("PASS");
                game.stop();
            }
        }
    }

    private static boolean luaReady(int expected) {
        if (!clientLua.ready(expected) || !serverLua.ready(expected)) return false;
        clientLua.advance();
        serverLua.advance();
        return true;
    }

    /** 每端两个会话订阅同一条指令。每次回执都要并行会合，再跨游戏刻及主线程恢复原回调。 */
    private static final class LuaProbe {
        private final String side;
        private final AtomicInteger calls;
        private final List<Listener> listeners = new java.util.ArrayList<>();

        LuaProbe(String side, AtomicInteger calls) {
            this.side = side;
            this.calls = calls;
        }

        void start(LuaSession session, LuaSession peer) {
            listeners.add(new Listener(session, "first"));
            listeners.add(new Listener(peer, "second"));
        }

        boolean ready(int expected) {
            for (var listener : listeners) if (!listener.ready(expected)) return false;
            check(listeners.size() == 2 && calls.get() == 2 * expected, side + " Lua reads " + calls.get());
            return true;
        }

        void advance() {
            for (var listener : listeners) listener.frame = null;
        }

        void close() {
            for (var listener : listeners) listener.session.close();
            listeners.clear();
        }

        private final class Listener {
            private final LuaSession session;
            private final LuaFrame worker;
            private LuaFrame frame;

            Listener(LuaSession session, String slot) {
                this.session = session;
                worker = session.run("slot='" + slot + "' local id=schedule.meet() joined=true return id");
                frame = session.run("""
                        assert(joined and slot == '%s')
                        local target = '%s'
                        local receipt = command.exec('probe ' .. target .. ' ' .. slot)
                        assert(receipt.code == 'SUCCESS', receipt.code)
                        assert(receipt.data.executed == target and receipt.data.slot == slot)
                        samples, stopped = {}, false
                        local stop
                        stop = command.exec('probe health', function(reply)
                            local index = #samples + 1
                            local ok, result = pcall(function()
                                assert(reply and reply.code == 'SUCCESS' and reply.message == '')
                                assert(reply.data.id == '0042' and reply.data.extra)
                                local health = reply.data.health
                                local id = schedule.meet(health)
                                flow.sleep(1, "ticks")
                                assert(schedule.mainThread() == id)
                                assert(slot == '%s')
                                return health
                            end)
                            samples[index] = ok and result or tostring(result)
                            if index == 3 then
                                stop()
                                stop()
                                stopped = true
                            end
                        end)
                        assert(type(stop) == 'function')
                        return samples, stopped
                        """.formatted(slot, side.equals("server") ? "client" : "server", slot));
            }

            boolean ready(int expected) {
                if (!worker.isDone()) return false;
                if (worker.state() != LuaFrame.State.DONE || !worker.callId().toString().equals(worker.result().toJava())) {
                    throw new AssertionError(side + " parallel Lua frame " + worker.state(), worker.error());
                }
                if (frame == null) frame = session.run("return samples, stopped");
                if (!frame.isDone()) return false;
                if (frame.state() != LuaFrame.State.DONE) {
                    throw new AssertionError(side + " Lua health probe " + frame.state(), frame.error());
                }
                var samples = (List<?>) frame.result().toJava();
                var stopped = frame.results().get(1).toJava();
                check(samples.size() <= expected && samples.equals(LUA_HEALTH.subList(0, samples.size())),
                        side + " unexpected Lua health replies " + samples);
                if (samples.size() < expected) {
                    frame = session.run("return samples, stopped");
                    return false;
                }
                check(Boolean.valueOf(expected == LUA_HEALTH.size()).equals(stopped),
                        side + " Lua listener state " + samples + " stopped=" + stopped);
                return true;
            }
        }
    }

    private static void verifyConfigChild(int expected) {
        var client = DatabaseNetwork.client();
        var result = childRead.join();
        var config = filesOf(client).get("localProbe", FileModule.class).orElseThrow();
        var child = (TestDatabase.ConfigChild) config.get("probe", Module.class).orElseThrow();
        var again = filesOf(client).get("localProbe", FileModule.class).orElseThrow();
        check(result.getString("id").equals("0042") && result.getInt("instance") == expected
                && child.instance == expected && TestDatabase.ConfigChild.created.get() == expected
                && again.get("probe", Module.class).orElseThrow() == child, "configuration child identity");
        check(config.has("idle", Module.class) && TestDatabase.IdleChild.created.get() == 0,
                "unused sibling missing or initialized");
    }

    private static void write(String path, String text) throws IOException {
        write(root.resolve(path), text);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static CompletableFuture<Void> page(String path, String route, String body, DirtyMarkTransfer dirty) {
        return DatabaseNetwork.client().read(path, empty, dirty).thenAccept(data ->
                check(route.equals(data.getString("route")) && body.equals(data.getString("body")), path))
                .toCompletableFuture();
    }

    private static CompletableFuture<Void> health(int expected) {
        return DatabaseNetwork.client().read(HEALTH, empty.with("extra", true), serverMark).thenAccept(data ->
                check(data.getInt("health") == expected && data.getString("id").equals("0042")
                        && data.getBoolean("extra") && serverThread.equals(data.getString("thread")),
                        "incorrect server response")).toCompletableFuture();
    }

    private static CompletableFuture<Void> reject(CompletionStage<?> stage, Class<? extends Throwable> expected) {
        return stage.<Void>handle((value, failure) -> {
            while (failure instanceof CompletionException) failure = failure.getCause();
            if (!expected.isInstance(failure)) throw new AssertionError("expected " + expected, failure);
            return null;
        }).toCompletableFuture();
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void advance(Step next, String line) {
        since = ticks;
        step = next;
        log(line);
    }

    private static void log(String line) {
        try {
            String prefix = line.equals("PASS") ? "" : "tick=" + ticks + " ";
            Files.writeString(Path.of(REPORT), prefix + line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) { throw new UncheckedIOException(error); }
    }
}
