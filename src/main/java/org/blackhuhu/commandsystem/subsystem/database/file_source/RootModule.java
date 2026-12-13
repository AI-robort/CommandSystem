package org.blackhuhu.commandsystem.subsystem.database.file_source;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

/** 注册表只保存无权限的声明实例。对外视图走数据库入口，实际分派固定在一代文件根上。 */
public abstract class RootModule implements Module, FileSource.Indexed {
    private final String prefix;
    private final Supplier<RootFiles> selected;
    private final DatabaseRegistry registry;

    protected RootModule(String key, Supplier<RootFiles> selected, DatabaseRegistry registry) {
        this.prefix = key + ":";
        this.selected = selected;
        this.registry = registry;
    }

    public abstract RootModule bound(Supplier<RootFiles> selected, DatabaseRegistry registry);

    protected final RootFiles root() {
        if (selected == null) throw new IllegalStateException("文件来源未绑定数据库");
        return selected.get();
    }

    @Override public final Iterable<String> fileKeys() { return root().fileKeys(); }

    /** 预热按相对目录选择直接子项。根目录为空串，无指定集合时枚举当前层，空集合跳过该目录。 */
    public final Iterable<String> fileKeys(Function<String, Optional<Set<String>>> children) {
        return root().fileKeys(children);
    }

    @Override public final CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
        RootFiles root = root();
        return registry == null ? root.readFile(key, dirty) : registry.readFile(prefix + key, dirty);
    }

    @Override public final <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker,
                                                           DirtyMarkTransfer dirty) {
        RootFiles root = root();
        return registry == null ? root.bakeFile(key, baker, dirty) : registry.bakeFile(prefix + key, baker, dirty);
    }

    @Override public final void unwatchFile(String key, DirtyMarkTransfer dirty) {
        RootFiles root = root();
        if (registry == null) root.unwatchFile(key, dirty);
        else registry.unwatchFile(prefix + key, dirty);
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public void saveOnRelease() {}
    @Override public boolean release(String key) { return false; }
}
