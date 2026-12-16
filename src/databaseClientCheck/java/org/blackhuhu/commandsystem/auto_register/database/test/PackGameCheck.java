package org.blackhuhu.commandsystem.auto_register.database.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlPage;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.dashboard.ControlPackScreen;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.lwjgl.glfw.GLFW;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 在空存档按 H，按绘制到屏幕上的文字定位真实按钮，检查首次建号和再次切包。 */
final class PackGameCheck {
    static final boolean CUSTOM = Boolean.getBoolean("commandsystem.customPackCheck");
    private static final String FIRST = CUSTOM ? "custom:harbor" : "resource:commandsystem:frontier";
    private static final String SECOND = CUSTOM ? "custom:雪原 补给" : "resource:commandsystem:skyline";
    private static final String FIRST_NAME = CUSTOM ? "潮汐港湾" : "边境前哨";
    private static final String SECOND_NAME = CUSTOM ? "雪原补给" : "云端航线";
    private final Consumer<String> log;
    private final UUID player;
    private final MinecraftServer server;
    private final ControlPackCatalog catalog;
    private int step, waited;
    private CompletableFuture<?> check;
    private UUID account;
    private boolean scrolled, checkedDisabled;
    private RenderContext context;
    private HtmlPage page;
    private HtmlLua lua;
    private RenderRoot.Identity identity;
    private ControlPackScreen screen;
    private int guiId;

    private static Path copy() {
        return DatabasePaths.root().resolve("builtin/commandsystem/skyline");
    }

    private static void checkCopy() throws java.io.IOException {
        require(Files.readString(copy().resolve("build.json")).contains("云端航线"), "清单未从模组资源刷新");
        require(Files.readString(copy().resolve("drone_selector/pages/main.html")).contains("云端航线"),
                "import 的页面未从模组资源刷新");
        require(!Files.exists(copy().resolve("rules.lua")) && !Files.readString(copy().resolve("build.json")).contains("server_build") && !Files.exists(copy().resolve("preview")),
                "展示副本包含服务端或未请求的预览内容");
    }

    static void beforeWorld(Consumer<String> log) throws java.io.IOException {
        var root = DatabasePaths.root();
        for (String name : java.util.List.of("custom", "builtin", "custom_gui_setting", "shared", "common",
                "components", "cache/local", "cache/client", "cache/server")) {
            require(Files.isDirectory(root.resolve(name)), "进入世界前缺少项目目录 " + name);
        }
        log.accept("PROJECT_DIRS title=true beforeServer=true custom=true builtin=true gui=true shared=true cache=true");
        checkCopy();
        require(Files.isRegularFile(root.resolve("builtin/commandsystem/frontier/build.json")), "标题页缺少第二个包");
        require(Files.notExists(copy().resolve("drone_selector/pages/retired.html")), "未清理过期的展示文件");
        if (Boolean.getBoolean("commandsystem.mirrorRestart")) {
            require(Files.readString(copy().resolve("notes.txt")).equals("keep"), "刷新覆盖了非托管文件");
            log.accept("BUILTIN_RESTART editsReset=true removedStale=true keptNotes=true");
        }
        log.accept("BUILTIN_TITLE manifests=2 nestedClient=true server=false preview=false");
        // 核实集成服务端也会按当前世界的资源重新导出。
        Files.writeString(copy().resolve("build.json"), "{}");
        // 沿用游戏检查专用的透明层，核对真实 GuiVM 的上下文与页面，不在生产代码暴露测试入口。
        var entry = root.resolve("custom_gui_setting/gui.json");
        var gui = JsonParser.parseString(Files.readString(entry)).getAsJsonObject();
        var monitor = new JsonObject();
        monitor.addProperty("key", "html-check");
        gui.getAsJsonArray("layers").add(monitor);
        Files.writeString(entry, gui.toString());
        if (!CUSTOM) return;
        // 只创建包本身。ridge 刻意缺少服务端入口，用于验证玩家目录的禁用状态。
        for (String name : java.util.List.of("harbor", "ridge", "雪原 补给")) {
            var folder = Files.createDirectory(root.resolve("custom").resolve(name));
            try (var in = PackGameCheck.class.getResourceAsStream("/custom-fixture/" + name + "/pack.json")) {
                var manifest = new String(java.util.Objects.requireNonNull(in, name).readAllBytes(), StandardCharsets.UTF_8);
                Files.writeString(folder.resolve("build.json"), """
                        {"manifest":%s,"client_build":{"gui":{"drone":"drone_selector/gui.json"}}%s}
                        """.formatted(manifest, name.equals("ridge") ? "" : ",\"server_build\":{\"lua\":{\"main\":\"rules.lua\"}}"));
            }
            Files.writeString(Files.createDirectories(folder.resolve("drone_selector/pages")).resolve("main.html"),
                    "<template><text text='test'/></template>");
            Files.writeString(folder.resolve("drone_selector/gui.json"), "{\"import\":{\"main\":\"pages/main.html\"},\"layers\":[{\"key\":\"html\",\"data\":{\"page\":\"main\"}}]}");
            if (!name.equals("ridge")) Files.writeString(folder.resolve("rules.lua"), "return {}");
        }
        log.accept("CUSTOM_SEED count=3 complete=2 clientOnly=1");
    }

    PackGameCheck(Minecraft game, Consumer<String> log) {
        this.log = log;
        player = game.player.getUUID();
        server = game.getSingleplayerServer();
        catalog = DatabaseNetwork.client().get(ControlPackCatalog.KEY, ControlPackCatalog.class).orElseThrow();
    }

    boolean tick(Minecraft game) throws java.io.IOException {
        if (check != null) {
            if (!check.isDone()) return false;
            check.join();
            check = null;
        }
        var snapshot = catalog.snapshot(null);
        var probe = new DashboardGameCheck.TextProbe(game);
        if (game.screen instanceof ControlPackScreen screen) screen.render(probe, 0, 0, 0);
        if (++waited > 320) throw new AssertionError("选包超时 " + step + " " + probe.lines + " " + snapshot);
        if (waited == 40) log.accept("WAIT step=" + step + " text=" + probe.lines);
        switch (step) {
            case 0 -> {
                if (!snapshot.ready()) return false;
                if (CUSTOM) {
                    var keys = snapshot.entries().stream().map(ControlPackCatalog.Entry::key).toList();
                    require(keys.equals(java.util.List.of(FIRST, "custom:ridge", SECOND,
                            "resource:commandsystem:frontier", "resource:commandsystem:skyline")), "清单不完整 " + keys);
                    for (var entry : snapshot.entries()) {
                        require(entry.selectable() != entry.key().equals("custom:ridge"), "选包资格错误 " + entry.key());
                    }
                    log.accept("PACK_CUSTOM keys=" + keys + " clientOnlyDisabled=true");
                }
                require(snapshot.entries().stream().anyMatch(e -> e.key().equals(FIRST)) &&
                        snapshot.entries().stream().anyMatch(e -> e.key().equals(SECOND)), "未扫描到待测控制包");
                checkCopy();
                log.accept("BUILTIN_SERVER refreshed=true");
                if (!CUSTOM) {
                    Files.writeString(copy().resolve("build.json"), "{\"name\":\"modified-on-disk\"}");
                    Files.writeString(copy().resolve("drone_selector/pages/main.html"), "modified-on-disk");
                    Files.writeString(copy().resolve("drone_selector/pages/extra.html"), "disk-only");
                }
                if (Boolean.getBoolean("commandsystem.legacyPackPage")) {
                    var folder = DatabasePaths.root().resolve("custom_gui_setting");
                    require(Files.readString(folder.resolve("main.html")).endsWith("<!-- keep-edits -->")
                            && Files.readString(folder.resolve("theme.css")).equals("/* keep-edits */")
                            && Files.isRegularFile(folder.resolve("packs.html")), "旧页面被覆盖");
                    log.accept("PACK_LEGACY originalPreserved=true newPage=packs.html");
                }
                require(DatabaseNetwork.client().accountTag() == null && snapshot.currentKey().isEmpty(), "提前绑定账号");
                KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_H));
                log.accept("PACK_LIST beforeAccount=true entries=" + snapshot.entries().size());
            }
            case 1 -> {
                if (!probe.lines.contains(FIRST_NAME) || !probe.lines.contains(SECOND_NAME)) return false;
                int left = probe.lines.indexOf(SECOND_NAME);
                int button = probe.lines.indexOf("选择");
                require(button >= 0 && probe.centers.get(left) < game.screen.width / 2f &&
                        probe.centers.get(button) < game.screen.width / 2f &&
                        probe.middleY.get(button) > probe.middleY.get(left), "按钮不在列表左下方");
                log.accept("PACK_OPEN size=" + game.screen.width + "x" + game.screen.height
                        + " lines=" + probe.lines + " clipped=" + probe.clipped);
                require(onlyScrollClipping(probe), "初始内容被裁剪");
                click(game, probe, CUSTOM ? probe.lines.indexOf("群山哨站") : left);
            }
            case 2 -> {
                if (CUSTOM && !checkedDisabled) {
                    int disabled = probe.lines.indexOf("不可选择");
                    if (disabled < 0) return false;
                    float x = probe.centers.get(disabled), y = probe.middleY.get(disabled);
                    require(!game.screen.mouseClicked(x, y, 0), "客户端单端包未禁用选择按钮");
                    game.screen.mouseReleased(x, y, 0);
                    require(DatabaseNetwork.client().accountTag() == null, "单端包触发建号");
                    log.accept("PACK_CLIENT_ONLY preview=true disabled=true account=false");
                    checkedDisabled = true;
                    click(game, probe, probe.lines.indexOf(SECOND_NAME));
                    return false;
                }
                if (!inDetails(probe, SECOND_NAME)) return false;
                require(snapshot.currentKey().isEmpty(), "预览改变了选包");
                if (!CUSTOM) {
                    require(probe.lines.stream().noneMatch(line -> line.contains("modified-on-disk"))
                            && Files.readString(copy().resolve("build.json")).contains("modified-on-disk"),
                            "页面读取了磁盘清单或展示副本并未被修改");
                    log.accept("BUILTIN_PAGE changedCopy=true originalList=true originalDetails=true");
                }
                check = server.submit(() -> require(DatabaseNetwork.server(server).accountByPlayer(player).isEmpty(),
                        "预览建立了账号"));
                log.accept("PACK_DETAIL right=true beforeAccount=true lines=" + probe.lines);
            }
            case 3 -> {
                screen = (ControlPackScreen) game.screen;
                context = HtmlGameCheck.captured;
                guiId = context.guiVmId();
                page = currentPage();
                try (var tree = page.acquire()) {
                    var root = tree.current().orElseThrow();
                    identity = root.identity();
                    lua = root.lua();
                }
                log.accept("PACK_ANONYMOUS gui=" + guiId);
                click(game, probe, probe.lines.indexOf("选择"));
            }
            case 4 -> {
                if (!SECOND.equals(snapshot.currentKey().orElse(null)) || !probe.lines.contains("已选择")) return false;
                checkContinuity(game);
                account = DatabaseNetwork.client().accountTag().account();
                verify(SECOND);
                if (!CUSTOM) {
                    var db = DatabaseNetwork.client();
                    check = CompletableFuture.allOf(check,
                            db.readFile("controlPack:drone_selector/pages/main.html", null).thenAccept(file -> {
                                String text = new String(file.bytes(), StandardCharsets.UTF_8);
                                require(text.contains("云端航线") && !text.contains("modified-on-disk"),
                                        "客户端读取了磁盘展示文件");
                            }).toCompletableFuture(),
                            db.fileRoot(ControlPack.KEY).files().thenAccept(files ->
                                    require(files.contains("drone_selector/pages/main.html") && !files.contains("drone_selector/pages/extra.html"),
                                            "包内枚举混入磁盘副本 " + files)).toCompletableFuture(),
                            db.readFile("controlPack:drone_selector/pages/extra.html", null).handle((file, failure) -> {
                                require(failure != null, "资源缺失时回退到了磁盘展示副本");
                                return null;
                            }).toCompletableFuture());
                }
                log.accept("PACK_SELECT firstAccount=true synced=true lines=" + probe.lines);
                click(game, probe, probe.lines.indexOf(FIRST_NAME));
            }
            case 5 -> {
                if (!inDetails(probe, FIRST_NAME) || !probe.lines.contains("选择")) return false;
                checkContinuity(game);
                if (!CUSTOM) log.accept("BUILTIN_ACCESS resourceBody=true filesFromResources=true diskFallback=false");
                require(SECOND.equals(snapshot.currentKey().orElse(null)), "浏览覆盖旧包");
                click(game, probe, probe.lines.indexOf("选择"));
            }
            case 6 -> {
                if (!FIRST.equals(snapshot.currentKey().orElse(null)) || !probe.lines.contains("已选择")) return false;
                checkContinuity(game);
                log.accept("PACK_CONTINUITY gui=" + guiId + " sameContext=true sameLayer=true sameRoot=true sameLuaRef=true detailWatch=true");
                verify(FIRST);
                log.accept("PACK_SWITCH sameAccount=true oldSelectionKeptWhileBrowsing=true");
                game.screen.onClose();
            }
            case 7 -> {
                if (game.screen != null) return false;
                require(!context.isOpen(), "真正关屏后仍保留旧上下文");
                game.options.guiScale().set(1);
                game.resizeDisplay();
                KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_H));
            }
            case 8 -> {
                if (!probe.lines.contains("已选择") || !probe.lines.contains(SECOND_NAME)) return false;
                if (CUSTOM && !scrolled) {
                    int row = probe.lines.indexOf(SECOND_NAME);
                    require(game.screen.mouseScrolled(probe.centers.get(row), probe.middleY.get(row), 0, -5),
                            "自定义包增加后列表无法滚动");
                    scrolled = true;
                    return false;
                }
                if (CUSTOM && (!probe.lines.contains("云端航线") || probe.clipped.stream()
                        .anyMatch(line -> line.startsWith("云端航线 [")))) return false;
                if (CUSTOM) log.accept("PACK_SCROLL lastEntryVisible=true");
                require(probe.clipped.stream().allMatch(line -> CUSTOM && line.contains(FIRST_NAME))
                        && probe.lines.contains("Esc 返回游戏"), "大窗口控件被裁剪");
                log.accept("PACK_LARGE size=" + game.screen.width + "x" + game.screen.height
                        + " clipped=" + probe.clipped);
                require(DatabaseNetwork.clientBackend().unregisterCommand("control_pack select <pack:string>"),
                        "后端没有注册选包指令");
                click(game, probe, probe.lines.indexOf(SECOND_NAME));
            }
            case 9 -> {
                if (!inDetails(probe, SECOND_NAME)) return false;
                click(game, probe, probe.lines.indexOf("选择"));
            }
            case 10 -> {
                if (probe.lines.stream().noneMatch(line -> line.contains("选择失败"))) return false;
                require(FIRST.equals(snapshot.currentKey().orElse(null)), "按钮绕过后端更改选包");
                verify(FIRST);
                log.accept("PACK_COMMAND reopen=true disabledRejected=true serverUnchanged=true");
                game.screen.onClose();
            }
            case 11 -> { return game.screen == null; }
        }
        waited = 0;
        step++;
        return false;
    }

    private HtmlPage currentPage() {
        return DatabaseNetwork.ClientEvents.gui().get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow()
                .page(context).orElseThrow();
    }

    private void checkContinuity(Minecraft game) {
        require(game.screen == screen && context.isOpen() && HtmlGameCheck.captured == context
                && context.guiVmId() == guiId, "首次选包或换包时重建了 GuiVM");
        require(currentPage() == page, "选包后替换了原 HTML 层");
        try (var tree = page.acquire()) {
            var current = tree.current().orElseThrow();
            require(current.identity() == identity && current.lua().sharesRefWith(lua), "选包后丢失渲染树身份或 Lua Ref");
        }
    }

    private static boolean onlyScrollClipping(DashboardGameCheck.TextProbe probe) {
        return probe.clipped.stream().allMatch(line -> CUSTOM && (line.startsWith("边境前哨 [") || line.startsWith("云端航线 [")));
    }

    private static boolean inDetails(DashboardGameCheck.TextProbe probe, String name) {
        int button = probe.lines.indexOf("选择");
        if (button < 0) return false;
        for (int i = 0; i < probe.lines.size(); i++) {
            if (name.equals(probe.lines.get(i)) && probe.centers.get(i) > probe.centers.get(button) + 50) return true;
        }
        return false;
    }

    private void verify(String expected) {
        require(DatabaseNetwork.client().fileRoot(ControlPack.KEY).available(), "客户端控制包未挂载");
        check = server.submit(() -> {
            var view = DatabaseNetwork.server(server).forPlayer(player);
            require(account.equals(view.account().get("accountId", UUID.class)), "账号被替换");
            require(expected.equals(view.account().getString(ControlPack.ACCOUNT_FIELD)), "服务端账号包键不符");
            require(view.fileRoot(ControlPack.KEY).available() &&
                    filesOf(view).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().filter(expected::equals).isPresent(),
                    "服务端控制包未加载");
        });
    }

    private static void click(Minecraft game, DashboardGameCheck.TextProbe frame, int line) {
        require(line >= 0, "找不到按钮 " + frame.lines);
        float x = frame.centers.get(line), y = frame.middleY.get(line);
        require(game.screen.mouseClicked(x, y, 0), "点击未命中 " + frame.lines.get(line));
        game.screen.mouseReleased(x, y, 0);
    }

    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
