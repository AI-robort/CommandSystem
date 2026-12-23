package org.blackhuhu.commandsystem.subsystem.file_save;

import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildResources;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildWriter;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** 本端的文件模块和索引。配置重载与正常访问使用同一份模块，账号选择归各自的表。 */
public final class FileRegistryImpl implements FileRegistry {
    private record Entry(Class<? extends FileModule> type, Lazy<? extends FileModule> module) {}

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final RootFiles files;
    private final ChangeSignal reloaded = new ChangeSignal();
    private BuildResources current = new BuildResources(ResourceManager.Empty.INSTANCE);

    public FileRegistryImpl(Side side, Path root, DataFileReader files, FileWatchService watcher) {
        this.files = new RootFiles(side, root, files, watcher);
    }

    public static FileRegistryImpl of(DataTable table) {
        return (FileRegistryImpl) table.fileRegistry();
    }

    public RootFiles files() { return files; }

    /** 全部回调完成后才发布新资源。已加载的索引收到通知，下次查询按需重建。 */
    public void reload(ResourceManager manager) {
        synchronized (this) {
            current = configure(manager);
        }
        reloaded.changed();
    }

    public synchronized BuildResources resources(DirtyMarkTransfer dirty) {
        reloaded.watch(dirty);
        return current;
    }

    /** 逐项执行已选版的 Config。使用本轮声明快照，既不创建账号节点，也不唤醒纯读取模块。 */
    private BuildResources configure(ResourceManager manager) {
        var resources = new BuildResources(manager);
        new TreeMap<>(entries).forEach((key, entry) -> {
            if (!matches(entry, Config.class)) return;
            try (var writer = new BuildWriter(files, resources, key)) {
                ((Config) entry.module().get()).create(writer);
            } catch (RuntimeException failure) {
                System.getLogger(FileRegistryImpl.class.getName()).log(System.Logger.Level.WARNING,
                        "文件模块配置失败 " + key, failure);
            }
        });
        resources.finish();
        return resources;
    }

    @Override public void register(String key, Class<? extends FileModule> type) {
        checkKey(key);
        var entry = new Entry(type, RegistrationFactory.lazy(type.asSubclass(FileModule.class)));
        if (entries.putIfAbsent(key, entry) != null) throw new IllegalArgumentException("重复的文件模块键 " + key);
    }

    @Override public boolean has(String key) {
        return entries.containsKey(key);
    }

    boolean matches(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank()) throw new IllegalArgumentException("文件模块键为空");
        var entry = entries.get(key);
        boolean matches = matches(entry, type);
        for (Class<?> contract : required) matches &= matches(entry, contract);
        return matches;
    }

    private static boolean matches(Entry entry, Class<?> contract) {
        if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return entry != null && contract.isAssignableFrom(entry.type());
    }

    FileModule get(String key) {
        checkKey(key);
        var entry = entries.get(key);
        return entry == null ? null : entry.module().get();
    }

    private static void checkKey(String key) {
        Objects.requireNonNull(key);
        if (!RootFiles.relative(key) || key.contains("/") || key.contains("\\"))
            throw new IllegalArgumentException("无效的直属文件模块键 " + key);
    }
}
