package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.html.HtmlStorage;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;

/** 每页一份授权和脏状态。已发布的节点持有原始文件根，刷新不会就地替换引用。 */
final class PageSource {
    private final DataHandle handle;
    private final String page;
    private final BooleanSupplier dirty;
    private final BooleanSupplier access;
    final BiFunction<String, luaRef, DataHandle> script;
    private volatile FileRoot loaded;

    PageSource(HtmlStorage.Grant grant, String page) {
        handle = grant.source();
        script = grant.script();
        var owner = grant.access();
        this.page = page;
        var read = handle.getBridges().get("read");
        if (read == null) throw new IllegalArgumentException("无法签发 HTML 文件句柄 " + handle.key().orElse(""));
        dirty = read.getDirtyMark();
        access = () -> owner.getAsBoolean() && (!(read instanceof GuardedBridge<?> bridge) || bridge.authorized());
    }

    boolean changed() { return loaded == null || dirty.getAsBoolean(); }
    boolean isCurrent(FileRoot root) { return loaded == root; }
    boolean valid() { return access.getAsBoolean(); }

    /** 只在本页串行更新任务中等待句柄。别名严格限于本次获准的文件网。 */
    FileRoot read() throws ExecutionException, InterruptedException {
        if (!changed()) return loaded;
        loaded = null;
        return accept(handle.get("read", null).toCompletableFuture().get());
    }

    FileRoot accept(DataObject reply) {
        var error = reply.get("errorCode");
        if (error.isPresent()) throw new IllegalStateException("HTML 文件网读取失败 " + error.get().toJava(String.class));
        Object raw = reply.get(FileWebHandle.ROOT).orElseThrow(
                () -> new IllegalArgumentException("HTML 入口没有文件网")).toJava(Object.class);
        FileWebImport node = raw instanceof FileWebHandle web ? web.root() : (FileWebImport) raw;
        String alias = page == null && !(node instanceof FileRoot) ? declaredPage(node.data()) : page;
        if (alias != null) node = node.getNickname(alias).orElseThrow(
                () -> new IllegalArgumentException("HTML 页面别名不存在 " + alias));
        if (!(node instanceof FileRoot root)) throw new IllegalArgumentException("入口不是 HTML 文件 " + node.path());
        loaded = root;
        return root;
    }

    /** GUI 清单只认显式声明的 html 层。没有指定页面时不猜路径，也不任取一个导入。 */
    private static String declaredPage(DataObject data) {
        if (data.get("layers").isEmpty()) return null;
        List<?> layers = data.get("layers").orElseThrow().toJava(List.class);
        String page = null;
        for (var item : layers) {
            if (!(item instanceof ValueContainer container)) throw new IllegalArgumentException("无效的 GUI 层声明");
            var layer = container.toJava(DataObject.class);
            if (layer.get("key").map(v -> v.toJava(String.class)).filter(HtmlRegistry.KEY::equals).isEmpty()) continue;
            if (page != null) throw new IllegalArgumentException("GUI 清单中有多个 HTML 层");
            page = layer.get("data").map(v -> v.toJava(DataObject.class)).flatMap(d -> d.get("page"))
                    .map(v -> v.toJava(String.class)).orElseThrow(() -> new IllegalArgumentException("HTML 层缺少 page"));
        }
        return page;
    }
}
