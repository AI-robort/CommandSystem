package org.blackhuhu.commandsystem.subsystem.file_save;

import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 每张表一个根节点。注册声明属于本端，子模块的实例和释放顺序属于当前表。 */
@Version("1.0")
@RegisterDatabase(RootFileStorage.KEY)
public final class RootFileStorage implements DataStorage.Parent, FileRegistry {
    public static final String KEY = "root_file";
    private FileRegistryImpl modules;
    private Predicate<String> releaseChild;

    @Override public void attach(DataTable table, Predicate<String> releaseChild) {
        if (modules != null) throw new IllegalStateException("文件根目录已绑定");
        this.modules = FileRegistryImpl.of(table);
        this.releaseChild = releaseChild;
    }

    @Override public void register(String key, Class<? extends FileModule> type) {
        modules.register(key, type);
    }

    @Override public boolean has(String key) {
        return modules.has(key);
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        return modules.matches(key, type, required);
    }

    @Override public Supplier<? extends FileModule> childFactory(String key) {
        return modules.factory(key);
    }

    CompletionStage<DataObject> read(String request, DirtyMarkTransfer dirty) {
        return modules.files().read(request, dirty);
    }

    @Override public boolean release(String key) {
        return releaseChild.test(key);
    }

    @Override public void saveOnRelease() {}
}
