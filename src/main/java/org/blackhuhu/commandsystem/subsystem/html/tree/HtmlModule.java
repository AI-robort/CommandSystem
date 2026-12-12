package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterGuiModule;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.html.HtmlPage;
import org.blackhuhu.commandsystem.api.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

@Version("1.0.0")
@RegisterGuiModule(key = HtmlRegistry.KEY)
@BackendMethod(key = HtmlRegistry.KEY, side = Side.CLIENT)
public final class HtmlModule implements HtmlRegistry {
    final HtmlDocuments documents = new HtmlDocuments(this::drain);
    private final Map<RenderContext, HtmlPageImpl> pages = new IdentityHashMap<>();
    private final Queue<HtmlPageImpl> retiring = new ConcurrentLinkedQueue<>();

    @Override public synchronized Optional<HtmlPage> page(RenderContext context) {
        return context.isOpen() && context.hasLayer(KEY) ? Optional.ofNullable(pages.get(context)) : Optional.empty();
    }

    HtmlPageImpl open(RenderContext context, FileWeb files, String path, DataObject data,
                      Supplier<LuaCodeLibrary> library) throws IOException {
        Objects.requireNonNull(context);
        Objects.requireNonNull(data);
        Objects.requireNonNull(library);
        var entry = files.retainRoot(path, ParsedFile.class);
        try {
            var page = new HtmlPageImpl(this, context, files, entry, data, library);
            synchronized (this) {
                if (pages.putIfAbsent(context, page) != null) throw new IllegalStateException("此界面已有 HTML 层");
            }
            return page;
        } catch (RuntimeException | Error failure) {
            files.releaseRoot(entry);
            throw failure;
        }
    }

    void remove(HtmlPageImpl page) {
        synchronized (this) { pages.remove(page.context, page); }
        retiring.add(page);
        drain();
    }

    // 渲染回调可能关闭本页或另一个页面。最后一层读锁退出后才能释放资源。
    void drain() {
        var lock = documents.lock;
        if (retiring.isEmpty() || lock.getReadHoldCount() != 0 || lock.isWriteLockedByCurrentThread()) return;
        lock.writeLock().lock();
        try {
            HtmlPageImpl page;
            while ((page = retiring.poll()) != null) page.dispose();
        } finally { lock.writeLock().unlock(); }
    }

    static HtmlRegistry registry() {
        return DatabaseNetwork.ClientEvents.gui().get(KEY, HtmlRegistry.class).orElseThrow();
    }

    /** 后端与 GUI 注册表各自实例化模块，必须按发起方的上下文回查当前页面。 */
    @Command(template = "html data {fields}", side = Side.CLIENT)
    public DataObject submit(RenderContext context, DataObject args) {
        var fields = args.getObject("fields");
        registry().page(context).orElseThrow(() -> new IllegalStateException("当前界面没有 HTML 层")).submit(fields);
        return fields;
    }

    @Override public void init(DataObject data) { Objects.requireNonNull(data); }
    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("无效的模块查询");
        for (var extra : required) if (!extra.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        has(key, type, required);
        return Optional.empty();
    }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() { drain(); }
}
