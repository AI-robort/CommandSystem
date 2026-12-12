package org.blackhuhu.commandsystem.subsystem.database.file_web;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 同端共享文件图。每次对外提供的视图固定使用请求时的数据库绑定。 */
@Version("1.0.0")
@RegisterDatabase(key = FileWeb.KEY, side = Side.COMMON)
public final class FileWebImpl implements FileWebReader {
    private final FileWebRuntime web;
    final DatabaseRegistryImpl.FileSession database;
    final BooleanSupplier valid;
    final Object scope;

    /** 注册表中持有的无状态实例，不授予文件访问权限。 */
    public FileWebImpl() {
        web = null;
        database = null;
        valid = () -> false;
        scope = null;
    }

    private FileWebImpl(FileWebRuntime web, DatabaseRegistryImpl database) {
        this.web = web;
        this.database = database.new FileSession();
        valid = this.database.valid;
        scope = this.database.scope;
        checkAccess();
    }

    public FileWebImpl bound(FileWebRuntime runtime, DatabaseRegistryImpl database) {
        if (runtime == null) throw new IllegalStateException("数据库尚未装配文件网");
        return new FileWebImpl(runtime, database);
    }

    void checkAccess() {
        if (!valid.getAsBoolean()) throw new SecurityException("文件网绑定已失效");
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
