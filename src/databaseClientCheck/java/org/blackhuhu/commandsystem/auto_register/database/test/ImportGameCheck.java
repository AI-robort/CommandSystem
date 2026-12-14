package org.blackhuhu.commandsystem.auto_register.database.test;

import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.file_web.*;
import org.blackhuhu.commandsystem.api.sub_system.html.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.network.database.DatabaseNetwork.client;

/** 真实客户端的选包、跨根文件监听、资源覆盖与原件读取。所有写入均位于隔离开发世界。 */
final class ImportGameCheck implements AutoCloseable {
    private static final Path CONFIG = DatabasePaths.root();
    private static final Path SHARED = CONFIG.resolve("shared/import_probe");
    private static final String PAGE = "controlPack:ui/main.html";
    private static final String ASSET = "commandsystem:controlpacks/shared/title.html";
    private static final String ASSET_PACK = "resource:commandsystem:import_probe";
    private static final String FIXED_PACK = "builtin:commandsystem:import_probe";
    private static final String MAIN = """
            <import path="shared:import_probe/card.html" as="card"/>
            <import path="shared:import_probe/theme.css"/>
            <import path="resource:commandsystem:controlpacks/shared/title.html" as="live"/>
            <import path="builtin:commandsystem:controlpacks/shared/title.html" as="fixed"/>
            <lua>
              import "shared:import_probe/calc.lua" as calc
              count = 0
              function add() count = count + calc.amount() return count end
            </lua>
            <template>
              <text id="counter" text="{{count}}"/>
              <card style="height: 16px"/>
              <live style="height: 16px"/>
              <fixed style="height: 16px"/>
            </template>
            """;

    private final MinecraftServer server;
    private final UUID player;
    private final FileWebReader web;
    private final DataObject empty;
    private final Consumer<String> log;
    private final DirtyMarkTransfer live = new DirtyMarkTransfer(), fixed = new DirtyMarkTransfer();
    private final DirtyMarkTransfer held = new DirtyMarkTransfer();
    private GuiVM vm;
    private HtmlPage page;
    private HtmlLua lua;
    private RenderTreeBuffer.View beforeScript;
    private RenderRoot.Identity identity;
    private LuaFrame frame;
    private long generation;
    private boolean invoked;
    private CompletableFuture<?> task;
    private CompletableFuture<FileSource.Snapshot> active, original;
    private WebNode<?> root;
    private int step, ticks;
    private Throwable error;

    ImportGameCheck(MinecraftServer server, UUID player, DataObject empty, FileWebReader web,
                    Consumer<String> log) throws IOException {
        this.server = server;
        this.player = player;
        this.empty = empty;
        this.web = web;
        this.log = log;
        put(CONFIG, "controlpacks/probe/ui/main.html", MAIN);
        put(SHARED, "card.html", card("first"));
        put(SHARED, "nested/card.css", ".child { color: #345678; }");
        put(SHARED, "theme.css", "#counter { color: #ff0000; }");
        put(SHARED, "calc.lua", calc(1));
        put(SHARED, "nested/value.lua", "function get() return 1 end");
        task = select("probe");
    }

    private static void put(Path dir, String path, String text) throws IOException {
        Files.createDirectories(dir.resolve(path).getParent());
        Files.writeString(dir.resolve(path), text);
    }
    private static String card(String label) {
        return "<import path='nested/card.css'/><template><text class='child' text='" + label + "'/></template>";
    }
    private static String calc(int amount) {
        return "import 'nested/value.lua' as child\nfunction amount() return " + amount + " + child.get() end";
    }
    private CompletableFuture<Void> select(String key) {
        return server.submit(() -> DatabaseNetwork.server(server).forPlayer(player).selectControlPack(key));
    }
    private static boolean selected(String key) {
        return client().get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().filter(key::equals).isPresent();
    }
    private void open(String path) {
        var gui = DatabaseNetwork.ClientEvents.gui();
        var options = empty.with("path", path).with("data", empty.with("title", "original-title"));
        vm = gui.create(List.of("html", "html-check"), empty.with("html", options));
        page = gui.get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow().page(HtmlGameCheck.captured).orElseThrow();
    }
    void render(GuiGraphics graphics) {
        if (vm == null) return;
        try { vm.render(graphics, 0, 0, 0); }
        catch (Throwable failure) { error = failure; }
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static String value(RenderRoot root, int child, String key) {
        return (child < 0 ? root : root.rootList().get(child)).nodes().getFirst().values().get(key);
    }
    private static String body(FileSource.Snapshot file) {
        return new String(file.bytes(), StandardCharsets.UTF_8);
    }
    private boolean result(long expected) {
        if (!frame.isDone()) return false;
        if (frame.error() != null) throw new AssertionError("跨根 Lua 失败", frame.error());
        check(frame.result().toJava().equals(expected), "Lua 版本或计数不符 " + frame.result().toJava());
        return true;
    }

    private CompletableFuture<Void> overrideResources(Minecraft game) throws IOException {
        Path pack = game.getResourcePackDirectory().resolve("import_probe");
        int format = SharedConstants.getCurrentVersion().getPackVersion(PackType.CLIENT_RESOURCES);
        put(pack, "pack.mcmeta", "{\"pack\":{\"pack_format\":" + format + ",\"description\":\"File web test\"}}");
        var assets = pack.resolve("assets/commandsystem/controlpacks");
        put(assets, "shared/title.html", "<import path='title.css'/><template><text class='pack-title' text='override'/></template>");
        put(assets, "shared/title.css", ".pack-title { color: #456789; }");
        put(assets, "import_probe/main.html", "<import path='local.css'/><template><text id='asset' text='pack-override'/></template>");
        put(assets, "import_probe/local.css", "#asset { color: #987654; }");
        var repo = game.getResourcePackRepository();
        repo.reload();
        check(repo.addPack("file/import_probe"), "测试资源包未启用");
        return game.reloadResourcePacks();
    }

    boolean tick(Minecraft game) throws IOException {
        if (error != null) throw new AssertionError("渲染失败", error);
        if (++ticks > 600) throw new AssertionError("跨根刷新超时 " + step + " " + (page == null ? "" : page.progress()));
        if (!task.isDone()) return false;
        task.join();
        if (step == 0) {
            if (!selected("probe")) return false;
            open(PAGE);
            active = client().readFile("resource:" + ASSET, live).toCompletableFuture();
            original = client().readFile("builtin:" + ASSET, fixed).toCompletableFuture();
            var textureMark = new DirtyMarkTransfer();
            var texture = web.retainRoot("resource:neoforge:textures/white.png", byte[].class, textureMark).thenAccept(node -> {
                try {
                    byte[] png = node.read(textureMark).data();
                    check(png.length > 8 && png[0] == (byte) 0x89 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G',
                            "其他模组的贴图读取失败");
                    png[0] = 0;
                    check(node.read(textureMark).data()[0] == (byte) 0x89, "资源原文未隔离");
                } finally { web.releaseRoot(node, textureMark); }
            });
            task = CompletableFuture.allOf(active, original, texture.toCompletableFuture(), client().readFile("resource:minecraft:lang/en_us.json", null)
                    .thenAccept(file -> check(body(file).contains("menu.singleplayer"), "其他命名空间未读取")).toCompletableFuture());
        } else if (step == 7 || step == 9) {
            String key = step == 7 ? ASSET_PACK : FIXED_PACK;
            if (!selected(key)) return false;
            if (step == 9) {
                check(held.isDirty() && web.getNode("controlPack:main.html").isEmpty(), "换包未撤销旧根");
                web.releaseRoot(root, held);
            }
            open("controlPack:main.html");
            var serverFile = server.submit(() -> DatabaseNetwork.server(server).forPlayer(player)
                    .readFile("controlPack:test.lua", null).toCompletableFuture()).thenCompose(f -> f);
            task = CompletableFuture.allOf(serverFile.thenAccept(file -> check(body(file).contains("42"), "服务端 data 文件未读取")),
                    client().fileRoot(ControlPack.KEY).files().thenAccept(files -> check(files.contains("main.html")
                            && files.contains("local.css") && !files.contains("shared/title.html"), "资源包目录越界 " + files))
                            .toCompletableFuture());
        } else if (step == 6) {
            if (game.getOverlay() != null) return false;
            check(live.isDirty() && !fixed.isDirty(), "资源重载没有区分活动资源与固定资源");
            try (var view = page.acquire()) {
                var current = view.current().orElseThrow();
                if (!"override".equals(value(current, 1, "text"))) return false;
                check("#456789".equals(value(current, 1, "color")) && "original-title".equals(value(current, 2, "text"))
                        && "#70dfbd".equals(value(current, 2, "color")), "固定资源被覆盖或资源相对引用异常");
                check("7".equals(value(current, -1, "text")) && current.lua().sharesRefWith(lua), "资源刷新丢失私有状态");
            }
            log.accept("IMPORT_RESOURCES override=true builtinOriginal=true vanillaNamespace=true neoforgePng=true relativeCss=true");
            release();
            task = select(ASSET_PACK);
        } else if (step == 11) {
            if (client().fileRoot(ControlPack.KEY).available()) return false;
            log.accept("IMPORTS_COMPLETE unselected=true");
            return true;
        } else {
            try (var view = page.acquire()) {
                if (view.lastError().isPresent()) throw new AssertionError("页面加载失败 " + step, view.lastError().get());
                var current = view.current().orElse(null);
                if (current == null) return false;
                if (step > 1 && step <= 5) check(current.identity() == identity && current.lua().sharesRefWith(lua), "原 Ref 未复用");
                switch (step) {
                    case 1 -> {
                        check(body(active.join()).equals(body(original.join())), "初始资源不一致");
                        check("first".equals(value(current, 0, "text")) && "#345678".equals(value(current, 0, "color"))
                                && "#ff0000".equals(value(current, -1, "color")), "跨根 HTML 或 CSS 未装配");
                        check("original-title".equals(value(current, 1, "text")) && "original-title".equals(value(current, 2, "text")),
                                "缺少命名空间模板");
                        lua = current.lua();
                        identity = current.identity();
                        frame = lua.call("add");
                    }
                    case 2 -> {
                        if (!result(2) || !"2".equals(value(current, -1, "text"))) return false;
                        put(SHARED, "card.html", card("second"));
                    }
                    case 3 -> {
                        if (!"second".equals(value(current, 0, "text"))) return false;
                        log.accept("IMPORT_HTML hot=true relativeChild=true");
                        put(SHARED, "theme.css", "#counter { color: #00ff00; }");
                    }
                    case 4 -> {
                        if (!"#00ff00".equals(value(current, -1, "color"))) return false;
                        log.accept("IMPORT_CSS hot=true color=green");
                        generation = current.generation();
                        beforeScript = page.acquire();
                        put(SHARED, "calc.lua", calc(4));
                    }
                    case 5 -> {
                        if (current.generation() == generation) return false;
                        if (!invoked) {
                            lua = current.lua();
                            beforeScript.close();
                            beforeScript = null;
                            frame = current.lua().call("add");
                            invoked = true;
                            return false;
                        }
                        if (!result(7) || !"7".equals(value(current, -1, "text"))) return false;
                        log.accept("IMPORT_LUA hot=true nested=true count=2->7 sameRef=true");
                        task = overrideResources(game);
                    }
                    case 8 -> {
                        check("pack-override".equals(value(current, -1, "text")) && "#987654".equals(value(current, -1, "color")),
                                "普通资源包未按优先级读取");
                        log.accept("IMPORT_PACK resource=true selectedRoot=true serverData=true");
                        root = web.getNode("controlPack:main.html").orElseThrow();
                    }
                    case 10 -> {
                        check("original".equals(value(current, -1, "text")) && "#123456".equals(value(current, -1, "color")),
                                "内置控制包未读取原件");
                        log.accept("IMPORT_PACK builtin=true selectedRoot=true oldRootRevoked=true serverData=true");
                    }
                    default -> throw new AssertionError("未知阶段 " + step);
                }
            }
            if (step == 8) {
                task = web.retainRoot("controlPack:main.html", held).thenCompose(r -> {
                    check(r == root, "同一入口重复创建节点");
                    return game.submit(this::release);
                }).thenCompose(nothing -> select(FIXED_PACK)).toCompletableFuture();
            }
            if (step == 10) { release(); task = select(null); }
        }
        step++;
        ticks = 0;
        return false;
    }

    private void release() {
        if (beforeScript != null) beforeScript.close();
        if (vm != null) vm.close();
        vm = null;
        page = null;
    }

    @Override public void close() {
        release();
        if (root != null) web.releaseRoot(root, held);
        client().unwatchFile("resource:" + ASSET, live);
        client().unwatchFile("builtin:" + ASSET, fixed);
    }
}
