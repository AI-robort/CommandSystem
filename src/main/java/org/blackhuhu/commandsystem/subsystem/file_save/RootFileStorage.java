package org.blackhuhu.commandsystem.subsystem.file_save;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.concurrent.CompletionStage;

/** 本端文件根目录。只持有共享的文件注册表，账号分支由各自的表释放。 */
@Version("1.0")
@RegisterDatabase(RootFileStorage.KEY)
public final class RootFileStorage implements DataStorage, FileRegistry {
    public static final String KEY = "root_file";
    private FileRegistryImpl modules;

    @Override public void init(DataObject shared) {
        modules = shared.get(FILE_REGISTRY).orElseThrow().toJava(FileRegistryImpl.class);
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

    @Override public FileModule child(String key) {
        return modules.get(key);
    }

    CompletionStage<DataObject> read(String request, DirtyMarkTransfer dirty) {
        return modules.files().read(request, dirty);
    }
}
