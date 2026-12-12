package org.blackhuhu.commandsystem.subsystem.database.command_system;

import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemData;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackChoice;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRuntime;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.html.file.CssFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlFileNodeFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.api.database.command_system.CommandSystemData.PREPARE;
import static org.blackhuhu.commandsystem.util.Side.CLIENT;

/** 经过数据库调度与真实 HTML 文件网，核对临时持有、接管及选择周期。 */
public final class CommandSystemPrepareCheck {
    private static final String KEY = "pack://ui/page.html";
    private static final String PAGE = """
            <import>theme.css</import>
            <lua>
            import helper.lua as helper
            </lua>
            <template><text text="hello"/></template>
            """;

    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory("command-system-prepare").toRealPath();
        var codec = DataObjectTypeRegister.builtins().create();
        var params = codec.builder().put("key", KEY).build();
        try (var cache = new ResourceCacheRegistryImpl(CLIENT, root, codec);
             var db = new ClientDatabaseRegistryImpl(codec, ignored -> { throw new AssertionError("请求不应出端"); })) {
            Path dir = Files.createDirectories(root.resolve("custom/base/ui"));
            Files.writeString(dir.getParent().resolve("pack.json"), "{}");
            Files.writeString(dir.resolve("page.html"), PAGE);
            Files.writeString(dir.resolve("theme.css"), "text {color: white}");
            Files.writeString(root.resolve("local.txt"), "原文\r\n");
            zip(root);
            Function<String, WebNodeFactory<?>> factories = suffix -> switch (suffix) {
                case "html" -> new HtmlFileNodeFactory();
                case "css" -> new CssFileNodeFactory();
                case "lua" -> new LuaFileNodeFactory();
                default -> null;
            };
            var graph = new FileWebRuntime(root, () -> ResourceProvider.EMPTY, factories);
            db.attachFileWeb(graph);
            var registry = new ControlPackRegistryImpl(CLIENT);
            registry.freeze();
            var packs = new ControlPackRuntime(root, () -> ResourceProvider.EMPTY, registry, codec);
            db.attachControlPacks(packs);
            cache.freeze();
            var routes = new CommandSystemDataRegistryImpl();
            routes.freeze(registry, cache, factories);
            db.attachCommandSystem(new CommandSystemRuntime(routes, packs, graph, codec));
            db.registerDatabaseMethod(FileWeb.KEY, new ModuleHandle<>(FileWebImpl.class));
            db.registerDatabaseMethod(CommandSystemData.KEY, new ModuleHandle<>(CommandSystemDataImpl.class));
            db.registerAsyncDataGetter(PREPARE, CommandSystemData.KEY, CommandSystemDataImpl::prepare);
            db.init(codec.builder().build());
            var data = db.get(CommandSystemData.KEY, CommandSystemData.class).orElseThrow();
            var web = db.get(FileWeb.KEY, FileWeb.class).orElseThrow();
            check(data.readText("local.txt").equals("原文\r\n"), "未选包也能取本地原文");
            check(!ready(db.read(PREPARE, params)), "未选包");
            var tag = new Tag(UUID.randomUUID(), 1);
            db.receive(new PackChoice("custom.base", 1).binding(codec, tag));
            reject(db.read(PREPARE, params.with("key", "pack://../other/page.html")));
            reject(db.read(PREPARE, params.with("controlPackKey", "custom.other")));
            reject(db.read(PREPARE, params, new DirtyMarkTransfer()));
            check(!ready(db.read(PREPARE, params)) && web.getNode(KEY).isEmpty()
                    && web.getNode("custom/base/ui/theme.css").isEmpty(), "缺依赖时整图回滚");
            Files.writeString(dir.resolve("helper.lua"), "label = 'ok'");
            var first = db.read(PREPARE, params);
            var second = db.read(PREPARE, params);
            check(ready(first) && ready(second), "并发准备");
            var prepared = web.getNode(KEY).orElseThrow();
            check(prepared instanceof ImportWebNode<?> node && node.read().children().size() == 2, "CSS 和 Lua 须已进入图");
            try {
                web.retainRoot(KEY, DataObject.class);
                throw new AssertionError("错误类型不能接管");
            } catch (IllegalArgumentException expected) {
                check(web.getNode(KEY).isPresent(), "接管失败不得释放临时持有");
            }
            var page = web.retainRoot(KEY, ParsedFile.class);
            var other = web.retainRoot(KEY, ParsedFile.class);
            check(page == prepared && page == other, "页面必须复用同一节点");
            web.releaseRoot(page);
            check(web.getNode(KEY).isPresent(), "另一个页面仍在使用");
            web.releaseRoot(other);
            check(web.getNode(KEY).isEmpty() && web.getNode("custom/base/ui/helper.lua").isEmpty(), "最后一次归还回收依赖");

            check(ready(db.read(PREPARE, params)), "重建");
            for (int i = 0; i < 199; i++) graph.tick();
            check(web.getNode(KEY).isPresent(), "临时持有提前失效");
            graph.tick();
            check(web.getNode(KEY).isEmpty() && web.getNode("custom/base/ui/page.html").isEmpty(), "未接管时泄漏");

            var allow = new CountDownLatch(1);
            packs.submit(() -> allow.await(10, TimeUnit.SECONDS));
            var pending = db.read(PREPARE, params);
            db.receive(new PackChoice("custom.other", 2).binding(codec, tag));
            db.receive(new PackChoice("custom.base", 3).binding(codec, tag));
            allow.countDown();
            check(!ready(pending) && web.getNode(KEY).isEmpty(), "A 到 B 再到 A 不能接管旧请求");
            check(ready(db.read(PREPARE, params)), "新选择重新准备");
            db.receive(new PackChoice("custom.other", 4).binding(codec, tag));
            check(web.getNode(KEY).isEmpty(), "切包后旧别名失效");
            unavailable(web);
            check(ready(db.read(PREPARE, params)), "ZIP 外层目录");
            var zipped = web.retainRoot(KEY, ParsedFile.class);
            check(zipped.path().contains("!/wrapper/ui/page.html"), "选包实际路径错误");
            db.disconnect();
            unavailable(web);
            graph.tick();
            check(zipped.read().data() != null, "不能提前释放使用者手里的图");
            web.releaseRoot(zipped);
            check(web.getNode(zipped.path()).isEmpty(), "断开后归还");
            System.out.println("CommandSystemPrepareCheck passed");
        } finally {
            try (var files = Files.walk(root)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    private static void zip(Path root) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(root.resolve("custom/other.zip")))) {
            for (var name : List.of("pack.json", "ui/page.html", "ui/theme.css", "ui/helper.lua")) {
                out.putNextEntry(new ZipEntry("wrapper/" + name));
                out.write((switch (name) {
                    case "pack.json" -> "{}";
                    case "ui/page.html" -> PAGE;
                    case "ui/theme.css" -> "text {color: blue}";
                    default -> "label = 'other'";
                }).getBytes(UTF_8));
                out.closeEntry();
            }
        }
    }

    private static boolean ready(CompletionStage<DataObject> stage) throws Exception {
        var result = stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
        check(result.values().size() == 1, "回执不能返回正文或路径");
        return result.getBoolean("success");
    }

    private static void reject(CompletionStage<DataObject> stage) throws Exception {
        try {
            ready(stage);
            throw new AssertionError("非法请求没有被拒绝");
        } catch (ExecutionException expected) {
            check(expected.getCause() instanceof IllegalArgumentException
                    || expected.getCause() instanceof UnsupportedOperationException, "异常类型 " + expected.getCause());
        }
    }

    private static void unavailable(FileWeb web) throws IOException {
        try {
            web.retainRoot(KEY, ParsedFile.class);
            throw new AssertionError("未授权的页面仍可接管");
        } catch (IOException expected) {
            check(web.getNode(KEY).isEmpty(), "旧入口未失效");
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
