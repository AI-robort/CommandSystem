package org.blackhuhu.commandsystem.util.file_web;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** 同端共享文件图。每次对外提供的视图固定使用请求时的数据库绑定。 */
public abstract class FileWebView implements FileWebReader {
    private final FileWebRuntime web;
    final FileWebRuntime.Session database;
    final Object scope;

    /** 注册表中持有的无状态实例，不授予文件访问权限。 */
    protected FileWebView() {
        web = null;
        database = null;
        scope = null;
    }

    protected FileWebView(FileWebRuntime web, FileWebRuntime.Session database) {
        if (web == null) throw new IllegalStateException("数据库尚未装配文件网");
        this.web = web;
        this.database = Objects.requireNonNull(database);
        scope = database.scope();
        checkAccess();
    }

    public abstract FileWebView bound(FileWebRuntime runtime, FileWebRuntime.Session database);

    final void checkAccess() {
        if (database == null || !database.valid()) throw new SecurityException("文件网绑定已失效");
    }

    @Override
    public Optional<WebNode<?>> getNode(String path) {
        checkAccess();
        return web.find(this, path);
    }

    @Override
    public CompletionStage<WebNode<?>> retainRoot(String path, DirtyMarkTransfer dirty) {
        checkAccess();
        return web.retain(this, path, null, dirty, root -> root);
    }

    @Override
    @SuppressWarnings("unchecked") // 文件网在读取前检查后缀工厂声明的类型。
    public <T> CompletionStage<WebNode<T>> retainRoot(String path, Class<T> type, DirtyMarkTransfer dirty) {
        checkAccess();
        return web.retain(this, path, Objects.requireNonNull(type), dirty, root -> (WebNode<T>) root);
    }

    @Override
    public <T> CompletionStage<WebNode.Snapshot<T>> read(WebNode<T> root, DirtyMarkTransfer dirty) {
        checkAccess();
        return web.read(this, root, dirty);
    }

    @Override
    public void releaseRoot(WebNode<?> root, DirtyMarkTransfer dirty) {
        checkAccess();
        web.release(this, root, dirty);
    }

    @Override public int collect() { checkAccess(); return web.collect(); }
    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
