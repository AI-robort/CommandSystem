package org.blackhuhu.commandsystem.subsystem.database;

import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** 独立数据库检查也经真实目录、资格计算与服务端连接进入选包，不绕过权限。 */
public final class PackFixtures implements AutoCloseable {
    private final Path root;
    private final String[] names;

    public PackFixtures(String... names) {
        this.names = names;
        try { root = Files.createTempDirectory("eligible-packs-"); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    public void install(ServerDatabaseRegistryImpl server) { install(server, root, names); }

    public static void install(ServerDatabaseRegistryImpl server, Path base, String... names) {
        try {
            Files.createDirectories(base.resolve("builtin"));
            for (var name : names) {
                var pack = Files.createDirectories(base.resolve("custom").resolve(name));
                Files.writeString(pack.resolve("pack.json"), "{}");
                Files.writeString(Files.createDirectories(pack.resolve("client/drone_selector/pages"))
                        .resolve("main.html"), "<template/>");
                Files.writeString(Files.createDirectories(pack.resolve("server")).resolve("rules.lua"), "return {}");
            }
            server.installPacks(PackIndex.scan(base, ResourceManager.Empty.INSTANCE,
                    DataObjectTypeRegister.builtins().create(), List.of(
                            new Registration("dronePage", Side.CLIENT, true, List.of("drone_selector/pages/main.html")),
                            new Registration("rules", Side.SERVER, true, List.of("rules.lua")))));
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    public static DatabaseSession connect(ServerDatabaseRegistryImpl server, UUID player) {
        return new DatabaseSession(server, player, DataObjectTypeRegister.builtins().create(), ignored -> {});
    }

    @Override public void close() {
        try (var paths = Files.walk(root)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
}
