package org.blackhuhu.commandsystem.database.file;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.util.file_reader_write.ResourceFileReader;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 只提供资源根清单和资源文件。实际复制由相应文件模块的 Config 入口决定。 */
@Version("1.0")
@RegisterDatabase(DefaultBuild.KEY)
public final class DefaultBuild implements DataStorage {
    public static final String KEY = "build";
    static final String RESOURCE_HANDLE = "resource";
    public static final ResourceLocation RESOURCE =
            ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "defaults/build.json");
    private BuildReaderImpl builds;

    @Override public void init(DataObject shared) {
        shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class).watchResources();
        builds = shared.get(BUILD_READER).orElseThrow().toJava(BuildReaderImpl.class);
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> read(DataTable table, DataObject request) {
        var id = request == null ? RESOURCE : location(request);
        if (id == null) return IssuedHandle.failure("INVALID_PATH");
        if (RESOURCE.equals(id)) return CompletableFuture.completedStage(builds.manifest());
        var current = builds.sources();
        if (current == null) return IssuedHandle.failure("BUILD_UNAVAILABLE");
        return CompletableFuture.supplyAsync(() -> {
            try {
                var file = current.resources().getResource(id);
                if (file.isEmpty()) return IssuedHandle.error("FILE_NOT_FOUND");
                return ResourceFileReader.read(current.files(), file.get(), id.getPath());
            } catch (IOException | RuntimeException failure) {
                return IssuedHandle.error("READ_FAILED");
            }
        });
    }

    CompletionStage<DataObject> readKey(GetBuildHandle lookup, DirtyMarkTransfer dirty) {
        return lookup.read(builds, dirty);
    }

    static DataHandle manifestHandle(DataTable table) {
        var root = table.bridges(KEY, DefaultBuild.class);
        return table.handle(Map.of("read", root.wrap("read", () -> true, input -> input == null)));
    }

    private static ResourceLocation location(DataObject input) {
        String path = CommandSystemFiles.request(input);
        ResourceLocation id = path == null ? null : ResourceLocation.tryParse(path);
        return id != null && id.toString().equals(path) && BuildFiles.relativeFile(id.getNamespace())
                && BuildFiles.relativeFile(id.getPath()) ? id : null;
    }

    @Version("1.0")
    @RegisterDataHandle(value = RESOURCE_HANDLE, localOnly = true)
    public static final class ResourceHandle {
        public static DataHandle getHandle(DataTable table, DataObject input) {
            if (location(input) == null) return table.handle(Map.of());
            var root = table.bridges(KEY, DefaultBuild.class);
            return table.handle(Map.of("read", root.watch((storage, view, mark) -> storage.read(view, input), () -> true)));
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }
}
