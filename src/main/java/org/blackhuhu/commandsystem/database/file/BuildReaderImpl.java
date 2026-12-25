package org.blackhuhu.commandsystem.database.file;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.database.file.BuildReader;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildResources;
import org.blackhuhu.commandsystem.util.file_reader_write.ResourceFileReader;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/** 每个存储持有自己的资源依赖，实际清单与文件服务取自同一端的最新一轮发布。 */
@ApiStatus.Internal
public final class BuildReaderImpl implements BuildReader {
    public record Sources(Path root, DataFileReader files, BuildResources resources, DataObject section) {}

    private final StorageChanges changes;
    private final Supplier<Sources> active;
    private final Supplier<Set<String>> keys;
    private final BiFunction<String, DataObject, DataHandle> issue;

    public BuildReaderImpl(StorageChanges changes, Supplier<Sources> active, Supplier<Set<String>> keys,
                           BiFunction<String, DataObject, DataHandle> issue) {
        this.changes = changes;
        this.active = active;
        this.keys = keys;
        this.issue = issue;
    }

    public Sources sources() { return active.get(); }

    /** 按与 command_system 读取桥相同的根目录和链接规则定位公共监听目标。 */
    public Path publicFile(String path) throws IOException {
        var current = sources();
        if (current == null) throw new IllegalStateException("本端文件服务尚未就绪");
        return BuildFiles.checkedFile(current.root(), path);
    }

    /** 建网只在已有资源包内判断包根，不加载目标文件的内容。 */
    public boolean hasResource(ResourceLocation id) {
        var current = sources();
        return current != null && current.resources().getResource(id).isPresent();
    }

    public boolean inMemory(String suffix) {
        var current = sources();
        return current != null && ResourceFileReader.inMemory(current.files(), suffix);
    }

    @Override public DataObject manifest() {
        changes.watchResources();
        var current = sources();
        return current == null ? IssuedHandle.error("BUILD_UNAVAILABLE") : current.section().copy();
    }

    record Reference(String handle, String path) {
        DataObject request() {
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("request", path));
        }
    }

    /** 默认文件、烘焙和玩家查键共用同一种引用语法。这里只拆分地址，不选择账号。 */
    Reference resolve(String reference) {
        if (reference == null || reference.indexOf('\0') >= 0) return null;
        int separator = reference.indexOf(':');
        if (separator < 1) return null;
        // resource:namespace:path 要保留 namespace:path。普通键未命中时也支持已有的带命名空间句柄。
        String key = reference.substring(0, separator);
        if (reference.indexOf(':', separator + 1) >= 0) {
            var registered = keys.get();
            if (!registered.contains(key)) {
                for (String candidate : registered) {
                    if (candidate.length() > key.length() && reference.startsWith(candidate + ":")) key = candidate;
                }
            }
        }
        String path = reference.substring(key.length() + 1);
        if (key.isBlank() || path.isBlank() || !key.equals(key.strip()) || !path.equals(path.strip())) return null;
        return new Reference(key, path);
    }

    @Override public CompletionStage<DataObject> read(String reference) {
        var target = resolve(reference);
        if (target == null) return IssuedHandle.failure("INVALID_REFERENCE");
        if (target.handle().equals(DefaultBuild.RESOURCE_HANDLE)
                || target.handle().equals(CommandSystemFiles.KEY) && target.path().equals("build.json"))
            changes.watchResources();
        return issue.apply(target.handle(), target.request()).get("read", null);
    }
}
