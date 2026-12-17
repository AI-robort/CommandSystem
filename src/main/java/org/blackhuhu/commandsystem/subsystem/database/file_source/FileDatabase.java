package org.blackhuhu.commandsystem.subsystem.database.file_source;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.cache.Cache;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 文件数据库的通用基类。普通根直接声明注册键和 folder，原文、监听和烘焙共用 Database 的分派。
 * 处理方法使用已初始化的存储实例。外部视图按调用方的绑定访问下属模块和文件，
 * 内部预热及读取则固定在请求开始时的文件根。
 */
public class FileDatabase implements FileModule {
    public interface Children {
        boolean has(String key, Class<?> type, Class<?>... required);
        <T> Optional<T> get(String key, Class<T> type, Class<?>... required);
        boolean release(String key);
    }

    private final Supplier<RootFiles> selected;
    private final DatabaseRegistry registry;
    private final Children children;

    /** 声明实例只承载模块状态和处理方法，不在构造阶段捕获账号或文件根。 */
    protected FileDatabase() {
        this(null, null, null);
    }

    protected FileDatabase(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        this.selected = selected;
        this.registry = registry;
        this.children = children;
    }

    /** 带专属查询接口的模块可重写此方法以返回实现该接口的授权视图。 */
    public FileDatabase bound(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        return new FileDatabase(selected, registry, children);
    }

    /** 预热和文件分派只持有当前一代根，不跟随存储切换，也无权查找子项。 */
    public final FileDatabase bound(RootFiles selected) {
        return new FileDatabase(() -> selected, null, null);
    }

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
        return registry == null ? root.readFile(key, dirty) : registry.readFile(root.fullKey(key), dirty);
    }

    @Override public final <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker,
                                                           DirtyMarkTransfer dirty) {
        RootFiles root = root();
        return registry == null ? root.bakeFile(key, baker, dirty) : registry.bakeFile(root.fullKey(key), baker, dirty);
    }

    @Override public final void unwatchFile(String key, DirtyMarkTransfer dirty) {
        RootFiles root = root();
        if (registry == null) root.unwatchFile(key, dirty);
        else registry.unwatchFile(root.fullKey(key), dirty);
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        return children != null && children.has(key, type, required);
    }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        return children == null ? Optional.empty() : children.get(key, type, required);
    }
    @Override public void saveOnRelease() {}
    @Override public boolean release(String key) { return children != null && children.release(key); }
}
