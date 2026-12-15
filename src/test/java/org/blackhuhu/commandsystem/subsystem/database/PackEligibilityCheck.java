package org.blackhuhu.commandsystem.subsystem.database;

import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 检查真实玩家选择、手工提交、AI 授权与目录换代，覆盖客户端和服务端文件严格分根。 */
final class PackEligibilityCheck {
    private static final String PAGE = "drone_selector/pages/main.html";
    private static final String RULE = "rules.lua";
    private static final String FULL = "custom:full";
    private static final String AI = "custom:ai";
    private static final String FRONT = "custom:client";
    private static final List<Registration> RULES = List.of(
            new Registration("page", Side.CLIENT, true, List.of(PAGE)),
            new Registration("keys", Side.CLIENT, false, List.of("drone_selector/keybindings.json")),
            new Registration("logic", Side.SERVER, true, List.of(RULE, "logic/<name>.lua")));

    private static Path folder(Path root, String name, String... files) throws IOException {
        var dir = Files.createDirectories(root.resolve("custom").resolve(name));
        Files.writeString(dir.resolve("pack.json"), "{\"selectable\":true,\"hasServer\":true,\"aiSelectable\":true}");
        for (var file : files) {
            var path = dir.resolve(file);
            Files.createDirectories(path.getParent());
            Files.writeString(path, "资格检查不解析正文");
        }
        return dir;
    }

    static void run(Path root) throws Exception {
        Files.createDirectory(root.resolve("builtin"));
        var codec = DataObjectTypeRegister.builtins().create();
        var empty = codec.builder().build();
        var full = folder(root, "full", "client/" + PAGE, "server/" + RULE);
        folder(root, "client", "client/" + PAGE, "client/" + RULE);
        folder(root, "ai", "server/logic/worker.lua", "preview/card.html");
        folder(root, "partial", "client/drone_selector/keybindings.json", "server/" + RULE);
        var blank = folder(root, "blank", "client/unrelated.txt", "preview/" + PAGE);
        Files.createDirectories(blank.resolve("server/rules.lua"));
        try (var zip = new ZipOutputStream(Files.newOutputStream(root.resolve("custom/server.zip")))) {
            zip.putNextEntry(new ZipEntry("pack.json"));
            zip.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("server/rules.lua"));
            zip.write(1);
        }
        var initial = PackIndex.scan(root, ResourceManager.Empty.INSTANCE, codec, RULES);
        var player = UUID.randomUUID();
        var sent = new ArrayList<DataObject>();
        try (var db = new ServerDatabaseRegistryImpl();
             var session = new DatabaseSession(db, player, codec, sent::add)) {
            db.registerFileSource(ControlPack.KEY, () -> ControlPackImpl.class);
            db.init(empty);
            var catalog = db.controlPacks();
            check(catalog.eligibility(FULL).isEmpty() && !catalog.canSelectForPlayer(player, FULL), "未就绪");
            db.installPacks(initial);
            check(catalog.registrations().equals(RULES), "注册声明");
            check(catalog.canSelectForPlayer(player, FULL) && !catalog.canSelectForPlayer(UUID.randomUUID(), FULL),
                    "真实连接与未登录身份");
            check(!catalog.canSelectForPlayer(player, FRONT) && !catalog.canSelectForPlayer(player, AI), "单端包被选择");
            var missing = catalog.eligibility("custom:partial").orElseThrow();
            check(missing.hasClient() && missing.hasServer() && missing.missingClient().equals(Set.of("page"))
                    && !missing.playerSelectable() && missing.aiSelectable(), "可选项不能代替必需项");
            var none = catalog.eligibility("custom:blank").orElseThrow();
            check(!none.hasClient() && !none.hasServer() && !none.aiSelectable(), "无关文件和空目录不应计入");
            var client = catalog.eligibility(FRONT).orElseThrow();
            check(client.missingServer().equals(Set.of("logic")) && !client.aiSelectable(), "客户端目录混入规则");
            var ai = catalog.eligibility(AI).orElseThrow();
            check(!ai.hasClient() && ai.aiSelectable() && !catalog.canUseForAi("worker", AI), "AI 未授权");
            db.setAiControlPacks("worker", Set.of(AI, FULL, FRONT, "custom:server"));
            check(catalog.canUseForAi("worker", AI) && catalog.canUseForAi("worker", FULL)
                    && catalog.canUseForAi("worker", "custom:server") && !catalog.canUseForAi("other", AI)
                    && !catalog.canUseForAi("worker", FRONT), "AI 使用范围错误");
            var limited = (ServerDatabaseRegistry.Host) db.forPlayer(player);
            denied(limited::controlPacks);
            session.tick();
            var entries = sent.getLast().getObject("packs").getList("entries").stream()
                    .map(item -> empty.with("entry", item).getObject("entry")).toList();
            check(entries.stream().noneMatch(item -> item.getString("key").equals(AI)
                    || item.getString("key").equals("custom:server")), "AI 专用包进入玩家列表");
            check(entries.stream().anyMatch(item -> item.getString("key").equals(FRONT)
                    && !item.getBoolean("selectable") && item.getObject("manifest").getBoolean("selectable")),
                    "清单覆盖了服务端资格");
            var request = empty.with("op", "pack.select").with("epoch", 0L)
                    .with("catalog", initial.catalog().revision()).with("packVersion", 0L);
            session.receive(request.with("request", 1L).with("key", AI).with("op", "pack.preview"));
            check(sent.getLast().get("data").isEmpty(), "直接预览绕过 AI 专用包隐藏");
            session.receive(request.with("request", 2L).with("key", FRONT));
            session.receive(request.with("request", 3L).with("key", AI));
            var id = UUID.randomUUID();
            denied(() -> db.putAccount(id, empty.with("playerId", player).with("accountId", id)
                    .with(ControlPack.ACCOUNT_FIELD, AI)));
            check(db.accountByPlayer(player).isEmpty() && db.account(id).isEmpty(), "非法选包建号");
            session.receive(request.with("request", 4L).with("key", FULL));
            var active = db.forPlayer(player);
            var record = active.account();
            var rootView = active.fileRoot(ControlPack.KEY);
            var stamp = rootView.stamp();
            denied(() -> active.selectControlPack(AI));
            denied(() -> db.putAccount(record.get("accountId", UUID.class), record.with(ControlPack.ACCOUNT_FIELD, FRONT)));
            check(active.account() == record && stamp.same(rootView.stamp()) && rootView.available(), "拒绝后污染旧包");

            Files.delete(full.resolve("server/" + RULE));
            db.installPacks(PackIndex.scan(root, ResourceManager.Empty.INSTANCE, codec, RULES));
            session.tick();
            check(!catalog.canSelectForPlayer(player, FULL) && !catalog.canUseForAi("worker", FULL)
                    && active.account() == record && !rootView.available() && !stamp.same(rootView.stamp())
                    && sent.getLast().get(ControlPack.ACCOUNT_FIELD).isEmpty(), "重载未撤销授权或抹掉了历史选择");
            denied(() -> active.selectControlPack(FULL));
            Files.writeString(full.resolve("server/" + RULE), "return {}");
            db.installPacks(PackIndex.scan(root, ResourceManager.Empty.INSTANCE, codec, RULES));
            check(rootView.available() && !rootView.stamp().same(stamp), "恢复后未建立新授权");
            db.setAiControlPacks("worker", Set.of());
            check(!catalog.canUseForAi("worker", AI), "未撤销 AI 授权");
            session.close();
            check(!catalog.canSelectForPlayer(player, FULL) && !rootView.available(), "断开后仍持有包");
        }

        var shadowed = new ArrayList<>(RULES);
        shadowed.add(new Registration("anyPage", Side.CLIENT, true, List.of("drone_selector/pages/<name>.html")));
        var result = PackIndex.scan(root, ResourceManager.Empty.INSTANCE, codec, shadowed).eligibility(FULL).orElseThrow();
        check(result.missingClient().equals(Set.of("anyPage")), "同一个主文件重复满足固定和通配注册项");
        check(!PackIndex.scan(root, ResourceManager.Empty.INSTANCE, codec, List.of()).selectable(FULL), "空规则误判双端完整");
        System.out.println("PackEligibilityCheck OK: four states, AI grants, forged requests, reload, template priority");
    }

    private static void denied(Runnable call) {
        try { call.run(); throw new AssertionError("应拒绝操作"); }
        catch (SecurityException expected) { }
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
