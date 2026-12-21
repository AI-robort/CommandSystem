package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.util.thread.SidedThreadGroups;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry.VersionedRegistryHandler;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientFixture;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFileHandle;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFileStorage;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatchServiceImpl;

import java.io.File;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 走真实扫描规则，通过只读接口验证声明归属、按账号加载和路径解析。 */
final class FileRegistryCheck {
    private static final String ROOT = "root_file";
    private static final String PACK = "fixture_pack";
    private static final AtomicInteger constructed = new AtomicInteger();
    private static final AtomicInteger initialized = new AtomicInteger();
    private static final AtomicInteger resolutions = new AtomicInteger();

    @Version("1.9") @RegisterFileModule(PACK)
    static class Local implements FileModule {
        Local() { constructed.incrementAndGet(); }
        @Override public void init(DataObject data, Runnable load) {
            initialized.incrementAndGet();
            load.run();
        }
        @Override public Optional<File> resolve(String request) {
            resolutions.incrementAndGet();
            return Optional.of(new File("local", request));
        }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public boolean release(String key) { return false; }
        @Override public void saveOnRelease() {}
    }

    @Version("1.10") @RegisterFileModule(value = PACK, side = Side.SERVER)
    static final class Pack extends Local {
        String selection;
        @Override public Optional<File> resolve(String request) {
            resolutions.incrementAndGet();
            return Optional.ofNullable(selection).map(name -> new File("packs/" + name, request));
        }
        @Override public void load(Reader input) {
            input.world().ifPresent(data -> selection = text(data, "controlPackKey"));
        }
        @Override public void save(Writer output) {
            if (selection != null) output.world(object("controlPackKey", selection));
        }
    }

    @Version("1.1") @RegisterFileModule(PACK)
    static class LosingInvalidClass {}

    @RegisterFileModule("no_version")
    static class MissingVersion extends Local {}

    @Version("1") @RegisterFileModule(value = "local_only", side = Side.CLIENT)
    static class OnlyClient extends Local {}

    static class NoDefaultConstructor extends Local {
        NoDefaultConstructor(int ignored) {}
    }

    static class Outside extends Local {
        @Override public Optional<File> resolve(String request) {
            return Optional.of(new File("../outside.json"));
        }
    }

    static void scan(Map<String, VersionedRegistryHandler> rules) throws Exception {
        check(rules.containsKey(RegisterFileModule.class.getName()), "文件模块没有接入自动扫描");
        RegistryScan.scan(VersionRegistrationCheck.read(RootFileHandle.class, RootFileStorage.class,
                Local.class, Pack.class, LosingInvalidClass.class, MissingVersion.class, OnlyClient.class),
                Dist.CLIENT, "file-test", rules);
    }

    private static DataObject request(String path) { return object("request", path); }

    private static String read(DataHandle handle) throws Exception {
        return text(await(handle.get("read", null)), "theme");
    }

    private static void invalid(Runnable action) {
        try {
            action.run();
            throw new AssertionError("未拒绝非法登记");
        } catch (IllegalArgumentException expected) {}
    }

    private static void put(Path root, String file, String value) throws Exception {
        var path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, "{\"theme\":\"" + value + "\"}");
    }

    static void run(DataFileReader files) throws Exception {
        var base = Files.createTempDirectory("file-registry-");
        var root = base.resolve("config/command_system");
        put(base.resolve("config"), "outside.json", "outside");
        put(root, "ui/theme.json", "raw");
        put(root, "local/ui/theme.json", "client");
        put(root, PACK + "/ui/theme.json", "must-not-fall-back");
        put(root, "packs/A/ui/theme.json", "A");
        put(root, "packs/B/ui/theme.json", "B");
        var saved = new AccountSavedData();
        UUID p = UUID.randomUUID(), q = UUID.randomUUID();
        PlayerIdentity one = () -> p, two = () -> q;
        ClientFixture.start(root, files);
        try (var watcher = new FileWatchServiceImpl(SidedThreadGroups.SERVER)) {
            watcher.start();
            ServerFixture.start(saved, root, files, watcher);
            try {
                var client = ClientManager.getInstance();
                var server = ServerAccountManager.getInstance();
                FileRegistry local = client.getPlayerAccount().fileRegistry();
                FileRegistry remote = server.getSystemAccount().fileRegistry();
                check(local != remote && local.has("local_only") && !remote.has("local_only"), "分端登记");
                check(!local.has("no_version") && local.has(PACK) && remote.has(PACK), "自动登记与版本过滤");
                check(!remote.has("FIXTURE_PACK") && !remote.has(PACK + "/ui"), "只查区分大小写的直属键");
                invalid(() -> remote.register(" ", Local.class));
                invalid(() -> remote.register("a/b", Local.class));
                invalid(() -> remote.register(PACK, Local.class));
                invalid(() -> remote.register("bad", FileModule.class));
                invalid(() -> remote.register("bad", NoDefaultConstructor.class));
                check(!remote.has("bad"), "不能残留无效登记");
                check(server.createAccount(one) && server.createAccount(two), "创建账号");
                var table = server.getDataTable(server.getAccountUuid(one));
                check(table.fileRegistry() == remote && table.has(ROOT, DataStorage.class, FileRegistry.class), "根目录声明");
                check(!table.has(PACK, FileModule.class), "文件模块错误登记到数据库顶层");
                expectFailure(server.get(PACK));
                var input = request(PACK + "/ui/theme.json");
                var first = server.call(one, ROOT, input);
                var second = server.call(two, ROOT, input);
                var clientHandle = client.call(ROOT, input);
                input.put("request", "ui/theme.json");
                check(table.getInstance().isEmpty() && constructed.get() == 0 && initialized.get() == 0,
                        "登记、查表、签发句柄不应加载实例");
                var storage = await(table.getDataStorage(ROOT));
                FileRegistry declarations = (FileRegistry) storage;
                declarations.register("outside", Outside.class);
                check(remote.has("outside") && !local.has("outside") && storage.has(PACK, FileModule.class, DataStorage.class)
                        && !storage.has(PACK, FileRegistry.class) && constructed.get() == 0, "根目录必须使用本端同一份声明");
                check(read(clientHandle).equals("client"), "客户端没有使用 COMMON 声明或路径未绑定");
                await(first.getBridges().get("read").prepare());
                check(constructed.get() == 2 && initialized.get() == 2 && resolutions.get() == 1, "预加载不得提前解析文件");
                check(code(await(first.get("read", null))).equals("FILE_NOT_FOUND"), "未选包时回退到了公共文件");
                registerSelection();
                select(one, "A");
                select(two, "B");
                check(read(first).equals("A") && read(second).equals("B"), "账号选包必须隔离");
                check(constructed.get() == 3 && initialized.get() == 3, "同一账号不应重复构造");
                check(storage.release(PACK) && read(first).equals("A") && constructed.get() == 4, "下属释放、存档与重建");
                check(table.release(ROOT) && read(first).equals("A"), "根目录释放后原句柄不能复用");
                check(!storage.release(PACK), "旧根实例不应能释放新树的模块");
                paths(root, one);
                var mark = first.getBridges().get("read").getDirtyMark();
                check(!mark.getAsBoolean(), "刷新完毕应为净");
                put(root, "packs/A/ui/theme.json", "new");
                DatabaseBakeCheck.until(mark);
                check(read(first).equals("new") && !mark.getAsBoolean(), "公共文件监听与刷新");
                check(!second.getBridges().get("read").getDirtyMark().getAsBoolean(), "误通知了另一账号");
                var observed = server.call(one, ROOT, request("packs/A/ui/theme.json"));
                check(read(observed).equals("new"), "旧控制包文件应存在");
                select(one, "B");
                check(read(first).equals("B") && !mark.getAsBoolean(), "切换控制包后未重新定位");
                put(root, "packs/A/ui/theme.json", "old-pack-changed");
                DatabaseBakeCheck.until(observed.getBridges().get("read").getDirtyMark());
                check(!mark.getAsBoolean(), "上一个控制包的文件变化不应使当前读取桥变脏");
                check(server.setAccount(one, server.getAccountUuid(two)), "切换账号");
                check(code(await(first.get("read", null))).equals("REAPPLY"), "旧授权未撤销");
                check(read(server.call(one, ROOT, request(PACK + "/ui/theme.json"))).equals("B"), "新账号路径");
            } finally {
                ServerFixture.stop();
            }
            ServerFixture.start(AccountSavedData.load(saved.save(new CompoundTag(), null)), root, files, watcher);
            try {
                var server = ServerAccountManager.getInstance();
                FileRegistry modules = server.getSystemAccount().fileRegistry();
                check(modules.has(PACK) && !modules.has("outside"), "重启应重新装配自动声明，清除手动登记");
                check(read(server.call(two, ROOT, request(PACK + "/ui/theme.json"))).equals("B"), "重启后丢失账号存档");
            } finally {
                ServerFixture.stop();
            }
        } finally {
            ClientFixture.stop();
        }
        System.out.println("FileRegistryCheck passed: auto scan, versions, sides, lazy children, accounts, watch and paths");
    }

    private static void registerSelection() {
        ServerAccountManager.getInstance().registerHandle("select", (table, key, req) -> {
            var child = table.bridges(ROOT, RootFileStorage.class).child(PACK, Pack.class);
            return table.handle(Map.of("set", child.write((pack, data) -> {
                Supplier<DataObject> commit = () -> {
                    pack.selection = text(data, "pack");
                    return data;
                };
                return CompletableFuture.completedFuture(commit);
            }, () -> true, data -> data != null)));
        });
    }

    private static void select(PlayerIdentity player, String name) throws Exception {
        var result = await(ServerAccountManager.getInstance().call(player, "select", null).get("set", object("pack", name)));
        check(text(result, "pack").equals(name), "选择控制包");
    }

    private static void paths(Path root, PlayerIdentity player) throws Exception {
        var server = ServerAccountManager.getInstance();
        check(read(server.call(player, ROOT, request("ui/theme.json"))).equals("raw"), "根目录直接读取");
        check(code(await(server.call(player, ROOT, request("outside/ui.json")).get("read", null))).equals("INVALID_PATH"),
                "模块返回的越界路径被接受");
        for (var path : new String[]{"", "../outside.json", "a/../outside.json", "/outside.json", "C:\\outside.json",
                "\\\\server\\share\\a.json", "control_pack/../../outside.json", root.resolve("ui/theme.json").toString()}) {
            check(rejected(server.call(player, ROOT, request(path))), "未拒绝非法路径 " + path);
        }
        check(rejected(server.call(player, ROOT, object("request", 42L))) && rejected(server.call(player, ROOT, null)),
                "路径必须是字符串");
        check(code(await(server.call(player, ROOT, request("ui/missing.json")).get("read", null))).equals("FILE_NOT_FOUND"),
                "文件缺失应保留读取器错误码");
        check(code(await(server.call(player, ROOT, request("ui/unknown.ext")).get("read", null))).equals("NO_READER"),
                "没有后缀读取器");
        var outside = root.resolveSibling("external");
        put(outside, "secret.json", "private");
        linkOutside(root);
        check(code(await(server.call(player, ROOT, request("alias/secret.json")).get("read", null))).equals("INVALID_PATH"),
                "目录链接不能将读取范围扩大到根外");
        System.out.println("External link check passed");
    }

    static void linkOutside(Path root) throws Exception {
        var outside = Files.createDirectories(root.resolveSibling("external"));
        var link = root.resolve("alias");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (FileSystemException unavailable) {
            if (File.separatorChar != '\\') throw unavailable;
            // 未开启开发者模式的 Windows 通常只能创建目录联接。两个目录都在本轮临时目录下。
            var junction = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                    "-Command", "New-Item -ItemType Junction -Path alias -Target (Resolve-Path -LiteralPath ../external).Path -ErrorAction Stop")
                    .directory(root.toFile()).redirectErrorStream(true).start();
            if (junction.waitFor() != 0) throw new AssertionError(new String(junction.getInputStream().readAllBytes()), unavailable);
        }
        check(Files.isSameFile(link, outside), "越界链接测试目录未生效");
    }
}
