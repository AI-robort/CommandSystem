package org.blackhuhu.commandsystem.subsystem.database.file_source;

import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BuildModule;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackBuild;
import org.blackhuhu.commandsystem.auto_register.file_web.JsonFileNodeFactory;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable;
import org.blackhuhu.commandsystem.subsystem.database.cache.RenderProducts;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.JsonData;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

import static org.blackhuhu.commandsystem.api.database.command_system.build_config.Build.Scope.*;
import static org.blackhuhu.commandsystem.util.Side.*;

public final class BuildPipelineCheck {
    public static final class Consumer implements BuildModule {
        Build previous;
        int calls;
        boolean client;
        CompletableFuture<Void> gate = new CompletableFuture<>();

        @Override public CompletionStage<Void> build(Build view, Cache cache) {
            calls++;
            previous = view;
            check(view.scope() == LOCAL && view.read("other").isEmpty() && view.read("server_build").isEmpty()
                    && view.read("manifest").isEmpty(), "查询泄露分区");
            var field = view.read("config", "entry.with.dot").orElseThrow();
            check(field.path().equals("shared:" + (client ? "view" : "logic") + ".json"), "选错端");
            check(field.params().getInt("limit") == 7, "读取参数丢失");
            try {
                field.params().markChanged("limit");
                throw new AssertionError("可修改 Build 参数");
            } catch (UnsupportedOperationException expected) {}
            var table = view.read("config").orElseThrow();
            check(List.copyOf(table.values().keySet()).equals(List.of("both","entry.with.dot")), "合并顺序错误");
            check(view.read("config", "both").orElseThrow().params().values().isEmpty(), "简写没有空参数");
            check(view.read("lua").isPresent() != client && view.read("gui").isPresent() == client, "读取到对端入口");
            view.read("pending", "missing");
            return gate;
        }

        @Override public void init(DataObject data) {}
        @Override public void saveOnRelease() {}
        @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
    }

    private static void check(boolean yes, String reason) { if (!yes) throw new AssertionError(reason); }
    @FunctionalInterface interface Task { void run() throws Exception; }
    private static void deny(Task action) throws Exception {
        try { action.run(); throw new AssertionError("非法操作通过"); }
        catch (SecurityException | IllegalStateException | IllegalArgumentException | java.io.IOException expected) {}
    }

    static void run(Path base, ResourceManager resources, DataObject empty, Cache cache) throws Exception {
        var codec = DataObjectContents.codecOf(empty).orElseThrow();
        String json = """
                {"manifest":{"private":42},"common_build":{"config":{"both":"shared:both.json"}},
                 "server_build":{"lua":{"main":"shared:s.lua"},"config":{"entry.with.dot":{"path":"shared:logic.json","params":{"limit":7}}}},
                 "client_build":{"gui":{"window":"shared:w.json"},"config":{"entry.with.dot":{"path":"shared:view.json","params":{"limit":7}}}}}
                """;
        for (var side : List.of(CLIENT, SERVER)) {
            try (var session = new BuildSession(side, LOCAL, cache, null, () -> true)) {
                var handle = new ModuleHandle<>(Consumer.class);
                var consumer = handle.get();
                consumer.client = side == CLIENT;
                var table = BuildTable.of(LOCAL, side, JsonData.parse(json, codec));
                var first = session.update(side, table, List.of(handle), ignored -> {});
                var second = session.update(side, table, List.of(handle), ignored -> {});
                check(consumer.calls == 1 && !first.toCompletableFuture().isDone(), "未合并在途构建");
                consumer.gate.complete(null);
                CompletableFuture.allOf(first.toCompletableFuture(),second.toCompletableFuture()).join();
                deny(() -> consumer.previous.read("config"));
                var unrelated = BuildTable.of(LOCAL, side, JsonData.parse(json.replace("\"common_build\":{",
                        "\"common_build\":{\"unused\":{\"new\":\"shared:unused.json\"},"), codec));
                session.update(side, unrelated, List.of(handle), ignored -> {}).toCompletableFuture().join();
                check(consumer.calls == 1, "未读的键触发重建");
                var added = BuildTable.of(LOCAL, side, JsonData.parse(json.replace("\"common_build\":{",
                        "\"common_build\":{\"pending\":{\"missing\":\"shared:new.json\"},"), codec));
                session.update(side, added, List.of(handle), ignored -> {}).toCompletableFuture().join();
                check(consumer.calls == 2, "空查询没有跟踪新增项");
                deny(() -> session.update(side == SERVER ? CLIENT : SERVER, table, List.of(handle), ignored -> {}));
                deny(() -> BuildTable.of(LOCAL, side, JsonData.parse(json.replace("\"both\":","\"entry.with.dot\":"), codec)));
                if (side == CLIENT) products(session);
            }
        }
        var dir = Files.createDirectories(base.resolve("custom/flat_build"));
        var rules = List.of(new Build.Registration("gui", CLIENT, true, "drone","json",true),
                new Build.Registration("lua", SERVER,true,"main","lua",true),
                new Build.Registration("config", CLIENT,false,"main","",false),
                new Build.Registration("config", SERVER,false,"main","",false));
        var schema = new PackSchema(rules, Map.of("CLIENT/json", new JsonFileNodeFactory(),
                "SERVER/lua", new LuaFileNodeFactory(), "CLIENT/lua", new LuaFileNodeFactory()));
        Files.writeString(dir.resolve("build.json"), """
                {"manifest":{"name":"tested"},"common_build":{"config":{"main":"plain.json"}},
                 "client_build":{"gui":{"drone":{"path":"ui.json","params":{"tint":4}}}},
                 "server_build":{"lua":{"main":"private.lua"},"config":{"api":"secret.txt"}}}
                """);
        Files.writeString(dir.resolve("ui.json"), "{\"import\":{\"part\":\"child.json\"}}");
        Files.writeString(dir.resolve("child.json"), "{\"import\":{\"leaf\":\"leaf.txt\"}}");
        Files.writeString(dir.resolve("leaf.txt"), "one");
        Files.writeString(dir.resolve("plain.json"), "{\"import\":\"unread.txt\"}");
        Files.writeString(dir.resolve("unread.txt"), "undeclared");
        Files.writeString(dir.resolve("private.lua"), "import 'inner.lua' as inner\nreturn {}");
        Files.writeString(dir.resolve("inner.lua"), "return {}");
        Files.writeString(dir.resolve("secret.txt"), "secret");
        String key = "custom:flat_build";
        var index = PackIndex.scan(base, resources, codec, List.of(), ControlPackBuild.class,schema);
        check(index.selectable(key), "合法分端包不可选");
        var v1 = index.clientBuild(key);
        check(v1.getObject("client_build").getInt("gui.drone.params.tint") == 4 && !v1.values().containsKey("server_build"),
                "公开入口丢参数或包含私有分区");
        check(index.files(key,"client").equals(List.of("child.json","leaf.txt","plain.json","ui.json"))
                        && index.files(key,"server").equals(List.of("inner.lua","plain.json","private.lua","secret.txt")),
                "公开范围与声明或多级依赖不符");
        for (String file : List.of("inner.lua", "private.lua", "secret.txt", "unread.txt", "build.json",
                "preview/leaf.txt", "../leaf.txt", "client/leaf.txt"))
            deny(() -> index.read(key, "client", file));
        deny(() -> index.read(key,"server","ui.json"));
        Files.writeString(dir.resolve("secret.txt"), "new");
        index.invalidateBuild(key);
        var v2 = index.clientBuild(key);
        check(v1.get("revision", UUID.class).equals(v2.get("revision", UUID.class)), "私有变化泄露到公开版本");
        Files.writeString(dir.resolve("leaf.txt"), "two");
        index.invalidateBuild(key);
        var v3 = index.clientBuild(key);
        check(!v2.get("revision", UUID.class).equals(v3.get("revision", UUID.class)), "依赖变化没有更新版本");
        // 复现服务端算完版本、监听尚未安装时文件正好被删除和重建。
        var old = index.clientVersion(key, "leaf.txt");
        Files.delete(dir.resolve("leaf.txt"));
        deny(() -> index.watchPublished(key, "leaf.txt", old.revision()));
        Files.writeString(dir.resolve("leaf.txt"), "restored");
        var restored = index.clientVersion(key, "leaf.txt");
        check(!restored.revision().equals(old.revision()) && restored.size() == 8, "恢复后沿用了旧文件版本");
        deny(() -> index.watchPublished(key, "leaf.txt", old.revision()));
        var config = Files.readString(dir.resolve("build.json"));
        var published = index.publishedRevision(key);
        Files.writeString(dir.resolve("build.json"), config.replace("secret.txt","other.txt"));
        Files.writeString(dir.resolve("other.txt"), "private");
        index.prepareUpdate(key, () -> { throw new AssertionError("不应重新绑定整个目录"); }).run();
        check(published.equals(index.publishedRevision(key)) && index.files(key, "server").contains("other.txt"),
                "仅服务端改入口时公开版本也随之变化");
        Files.writeString(dir.resolve("build.json"), config.replace("\"tint\":4", "\"tint\":7"));
        index.prepareUpdate(key, () -> { throw new AssertionError("不应重新绑定整个目录"); }).run();
        check(!published.equals(index.publishedRevision(key)) && index.clientBuild(key)
                .getObject("client_build").getInt("gui.drone.params.tint") == 7, "只改参数没有重新发布");
        Files.writeString(dir.resolve("child.json"), "{\"import\":{\"bad\":\"inner.lua\"}}");
        index.invalidateBuild(key);
        deny(() -> index.clientBuild(key));
        System.out.println("BuildPipelineCheck OK: read params, visibility, invalidation, graph authorization, render snapshots");
    }

    private static void products(BuildSession owner) throws Exception {
        int[] released = {0};
        try (var store = new RenderProducts<String>()) {
            store.bind(LOCAL, owner);
            store.prepare(LOCAL,"page","shared:one",CompletableFuture.completedFuture("first"),() -> true, () -> released[0]++);
            var mark = new DirtyMarkTransfer();
            try (var a = store.open(LOCAL, "page", mark); var b = store.open(LOCAL, "page", new DirtyMarkTransfer())) {
                deny(() -> store.open(LOCAL,"page",mark));
                var oldA = a.read().toCompletableFuture().join();
                var oldB = b.read().toCompletableFuture().join();
                check(!a.markCleanIfCurrent(oldB) && a.markCleanIfCurrent(oldA), "视图之间可以互相确认");
                var stale = new CompletableFuture<String>();
                store.prepare(LOCAL,"page","shared:late",stale,() -> true,() -> released[0]++);
                var wait = store.open(LOCAL, "page", new DirtyMarkTransfer());
                var waiting = wait.read().toCompletableFuture();
                wait.close();
                check(waiting.isCancelled() && !stale.isCancelled(), "关闭视图必须只取消自己的等待");
                check(!b.markCleanIfCurrent(oldB) && mark.isDirty() && released[0] == 0, "在用结果提前回收");
                store.prepare(LOCAL,"page","shared:two",CompletableFuture.completedFuture("second"),() -> true,() -> released[0]++);
                stale.complete("late");
                var next = a.read().toCompletableFuture().join();
                check(next.data().equals("second") && a.markCleanIfCurrent(next) && !mark.isDirty(), "迟到结果覆盖新结果");
                b.discard(oldB);
                check(released[0] == 2, "未归还过期成品");
            }
        }
        check(released[0] == 3, "渲染资源未释放");
    }
}
