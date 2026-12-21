package org.blackhuhu.commandsystem.subsystem.file_save;

import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 直属文件模块声明和本端共享的文件索引。模块实例、当前选择均归账号表。 */
public final class FileRegistryImpl implements FileRegistry {
    private record Entry(Class<? extends FileModule> type, Supplier<? extends FileModule> create) {}

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Map<Class<?>, Object> indexes = new ConcurrentHashMap<>();
    private final RootFiles files;

    public FileRegistryImpl(Side side, Path root, DataFileReader files, FileWatchService watcher) {
        this.files = new RootFiles(side, root, files, watcher);
    }

    public static FileRegistryImpl of(DataTable table) {
        return (FileRegistryImpl) table.fileRegistry();
    }

    RootFiles files() { return files; }

    /** 仅创建索引对象。扫描由所属模块的 init 触发。 */
    public <T> T index(Class<T> type, java.util.function.Function<RootFiles, T> create) {
        return type.cast(indexes.computeIfAbsent(type, ignored -> create.apply(files)));
    }

    @Override public void register(String key, Class<? extends FileModule> type) {
        checkKey(key);
        var entry = new Entry(type, RegistrationFactory.factory(type.asSubclass(FileModule.class)));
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

    Supplier<? extends FileModule> factory(String key) {
        checkKey(key);
        var entry = entries.get(key);
        return entry == null ? null : entry.create();
    }

    private static void checkKey(String key) {
        Objects.requireNonNull(key);
        if (!RootFiles.relative(key) || key.contains("/") || key.contains("\\"))
            throw new IllegalArgumentException("无效的直属文件模块键 " + key);
    }
}
