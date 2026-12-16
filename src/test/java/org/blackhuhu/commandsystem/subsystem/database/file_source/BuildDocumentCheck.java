package org.blackhuhu.commandsystem.subsystem.database.file_source;

import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.auto_register.command_system.ProjectBuild;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackBuild;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.PackFixtures;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 由 FileRootCheck 在临时游戏目录、真实分端注册表上调用。 */
public final class BuildDocumentCheck {
    private static final List<Registration> RULES = List.of(
            new Registration("ui", Side.CLIENT, true, List.of("a.txt")),
            new Registration("logic", Side.SERVER, true, List.of("b.txt")));

    public static void run(Path root, DatabaseRegistryImpl client, ServerDatabaseRegistryImpl server,
                           DataObject empty) throws Exception {
        var config = root.resolve(Build.FILE_NAME);
        check(Files.readString(config).trim().equals("{}"), "没有准备项目配置");
        var local = filesOf(client);
        check(!local.has(Build.KEY, FileSource.class), "不能导出 build: 前缀");
        Files.writeString(config, """
                {"a.b":[true,null,3],"modules":42,"import":"does-not-exist.lua","custom":{"名字":"示例"}}
                """);
        // 文件在 init 后才改动。首次 get 不得按需读取新内容。
        var initial = (BuildDocument) local.get(Build.KEY, Module.class).orElseThrow();
        check(initial instanceof ProjectBuild && initial.snapshot().values().isEmpty(), "项目配置必须随 init 取得");
        client.init(empty);
        var document = (BuildDocument) local.get(Build.KEY, Module.class).orElseThrow();
        var state = document.snapshot();
        check(List.copyOf(state.values().keySet()).equals(List.of("a.b", "modules", "import", "custom"))
                && state.getList("a\\.b").get(1).isNull() && state.getInt("modules") == 42
                && state.getString("custom.名字").equals("示例"), "配置被提前解释或原始字段丢失");
        try {
            state.markChanged("modules");
            throw new AssertionError("配置快照可被外部提交修改");
        } catch (UnsupportedOperationException expected) {}
        check(((BuildDocument) filesOf(server).get(Build.KEY, Module.class).orElseThrow())
                .snapshot().values().isEmpty(), "单机两端共用了可变配置");
        Files.writeString(config, "{\"bad\":1,\"bad\":2}");
        client.init(empty);
        check(local.get(Build.KEY, Module.class).orElseThrow() == document
                && Files.readString(config).contains("bad"), "无效配置覆盖了有效数据或原件");
        Files.writeString(config, "{}");
        client.init(empty);
        check(client.packBuildType() == null && server.packBuildType() == ControlPackBuild.class, "包内配置注册端错误");

        var base = Files.createDirectory(root.resolveSibling("build-check"));
        var custom = Files.createDirectory(base.resolve("custom"));
        Files.createDirectory(base.resolve("builtin"));
        Path dir = Files.createDirectory(custom.resolve("direct"));
        Files.writeString(dir.resolve("pack.json"), "{\"name\":\"public\"}");
        Files.writeString(dir.resolve(Build.FILE_NAME), "{\"private\":\"directory\"}");
        Files.writeString(Files.createDirectory(dir.resolve("server")).resolve("b.txt"), "");
        Files.writeString(Files.createDirectory(dir.resolve("client")).resolve("a.txt"), "");
        Files.writeString(Files.createDirectory(custom.resolve("alone")).resolve(Build.FILE_NAME), "{\"raw\":true}");
        Files.writeString(Files.createDirectory(custom.resolve("bad")).resolve(Build.FILE_NAME), "[]");
        Files.writeString(Files.createDirectories(custom.resolve("ignored/nested")).resolve(Build.FILE_NAME), "{}");
        zip(custom, "flat", "");
        zip(custom, "wrapped", "one/");
        zip(custom, "direct", "");
        var res = Files.createDirectories(base.resolve("data/example/control_pack/packs/direct"));
        Files.writeString(res.resolve(Build.FILE_NAME), "{\"private\":\"resource\"}");
        var info = new PackLocationInfo("test", Component.literal("test"), PackSource.DEFAULT, Optional.empty());
        var codec = DataObjectContents.codecOf(empty).orElseThrow();
        try (var rm = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(new PathPackResources(info, base)))) {
            var index = PackIndex.scan(base, rm, codec, RULES, server.packBuildType());
            check(index.build("custom:alone").snapshot().getBoolean("raw")
                    && index.build("custom:bad") == null && index.build("custom:ignored") == null, "只认包根 JSON 对象");
            for (var key : List.of("flat", "wrapped")) {
                check(index.build("custom:" + key).snapshot().getString("private").equals(key), "ZIP 配置丢失");
            }
            check(index.build("resource:example:direct").snapshot().getString("private").equals("resource"),
                    "同名资源包混用磁盘数据");
            check(index.catalog().getList("entries").size() == 1 && index.selectable("custom:direct"),
                    "原始配置改变了选包资格或清单");
            check(!new String(codec.encode(index.catalog()), UTF_8).contains("directory"), "私有配置进入清单");
            server.installPacks(index);
            var player = UUID.randomUUID();
            var account = UUID.randomUUID();
            try (var session = PackFixtures.connect(server, player)) {
                server.putAccount(account, empty.with("playerId", player).with("accountId", account)
                        .with(ControlPack.ACCOUNT_FIELD, "custom:direct"));
                var db = server.forPlayer(player);
                var pack = filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow();
                Files.writeString(dir.resolve(Build.FILE_NAME), "{\"private\":\"reload\"}");
                var first = (BuildDocument) pack.get(Build.KEY, Module.class).orElseThrow();
                check(first instanceof ControlPackBuild && first.snapshot().getString("private").equals("directory"),
                        "配置没有随扫描加载，或错误借用了同名 ZIP");
                server.installPacks(PackIndex.scan(base, rm, codec, RULES, server.packBuildType()));
                var next = (BuildDocument) pack.get(Build.KEY, Module.class).orElseThrow();
                check(next != first && next.snapshot().getString("private").equals("reload"), "重载未替换配置");
                db.selectControlPack(null);
                check(pack.get(Build.KEY, Module.class).isEmpty(), "解除选包后仍可取得原配置");
            }
            BuildPipelineCheck.run(base, rm, empty, client.cache());
        }
        System.out.println("BuildDocumentCheck OK: init, per-side registration, raw JSON, ZIP, resource, reload, isolation");
    }

    private static void zip(Path custom, String name, String prefix) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(custom.resolve(name + ".zip")))) {
            zip.putNextEntry(new ZipEntry(prefix + Build.FILE_NAME));
            zip.write(("{\"private\":\"" + name + "\"}").getBytes(UTF_8));
            zip.closeEntry();
        }
    }

    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
