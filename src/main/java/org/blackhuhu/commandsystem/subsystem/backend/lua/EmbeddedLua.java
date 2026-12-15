package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaValueTable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.UpdateResult;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.*;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.squiddev.cobalt.LuaError;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 内嵌脚本共享当前端文件库，调用入口固定提交时的代码、依赖及值节点。 */
public final class EmbeddedLua implements AutoCloseable {
    private final LuaFileRef ref;
    private final LuaFileNode version;
    private final AtomicInteger owners;
    private volatile boolean closed;
    private record Bound(DataValue field, Stamp version) {
        boolean matches(DataValue next) { return version.same(field.stamp()) && field.equals(next); }
    }
    private Map<String, Bound> bound = Map.of();

    public static LuaRuntime runtime(LuaSession session) { return session.module.files(session); }

    public static <T> T boundary(LuaRuntime runtime, Supplier<T> action) {
        var library = (LuaFileRuntime) runtime;
        if (library.executor().atBoundary(library)) return action.get();
        return library.executor().atBoundary(library, action).toCompletableFuture().join();
    }

    /** 同一批内嵌页和依赖先统一准备，等宿主排布成功再安装。 */
    public static final class Batch {
        private final LuaFileRuntime library;
        private final Map<String,LuaPage.Image> plan = new LinkedHashMap<>();
        private final Map<String,LuaPage.Image> base = new HashMap<>();
        public Batch(LuaRuntime runtime) { library = (LuaFileRuntime) runtime; }

        public LuaCodePage load(WebNode<?> node, LuaFileDetail.Source input, DirtyMarkTransfer dirty) {
            var image = library.embedded(node, input, dirty, plan);
            for (String path : plan.keySet()) {
                if (base.containsKey(path)) continue;
                var page = library.load(path);
                base.put(path, page == null ? null : page.current);
            }
            return new Prepared(image);
        }

        public void publish() {
            for (var item : base.entrySet()) {
                var current = library.load(item.getKey());
                if ((current == null ? null : current.current) != item.getValue())
                    throw new java.util.concurrent.CancellationException("代码页已换版 " + item.getKey());
            }
            library.publish(plan);
        }
    }

    private record Prepared(LuaPage.Image image) implements LuaCodePage {
        public String fileName() { return image.instance().fileName(); }
        public org.squiddev.cobalt.Prototype prototype() { return image.prototype(); }
        public LuaInstance compiled() { return image.instance(); }
        public long timestamp() { return image.timestamp(); }
        public Map<String,String> wiring() { return image.wiring(); }
        public LuaCodeLibrary getLibrary() { return image.instance().getLibrary(); }
        public Throwable updateError() { return image.instance().updateError(); }
        public UpdateResult checkUpdate() { return image.instance().checkUpdate(); }
        public void reload(String source, Map<String,String> wiring) { image.instance().reload(source, wiring); }
    }

    private static LuaPage.Image image(LuaCodePage code) {
        return code instanceof Prepared prepared ? prepared.image : ((LuaPage) code).current;
    }

    private final List<Runnable> changes = new ArrayList<>();
    private final Map<String,org.squiddev.cobalt.LuaValue> writes = new LinkedHashMap<>();

    public EmbeddedLua(LuaCodePage code, RenderContext source, EmbeddedLua previous) {
        var image = image(code);
        var page = image.instance();
        if (!page.runtime.executor().atBoundary(page.runtime)) throw new IllegalStateException("装载需要 Lua 调度边界");
        boolean reuse = previous != null && !previous.closed && previous.version.instance() == page
                && previous.ref.session.gui == source;
        ref = reuse ? previous.ref : new LuaFileRef(page.runtime, null, null);
        owners = reuse ? previous.owners : new AtomicInteger();
        version = reuse && image == previous.version.image ? previous.version
                : LuaFileNode.prepare(ref, image, reuse ? previous.version : null, changes);
        if (reuse) bound = previous.bound;
        else {
            // 新作用域有独立的值树，尚未交给任何视图。
            ref.root = version;
            page.runtime.register(ref, source);
        }
        owners.incrementAndGet();
    }

    public boolean matches(LuaCodePage page) {
        return !closed && image(page) == version.image;
    }
    public boolean same(EmbeddedLua other) { return !closed && !other.closed && ref == other.ref && ref.session.accepting(); }
    public long stamp() { return version.valueStamp(); }
    public boolean declares(String key) { return version.image.valueKeys().contains(key); }
    public static boolean unchanged(LuaCodePage previous, LuaCodePage next) {
        return previous != null && next != null && image(previous) == image(next);
    }

    /** 与值节点共用弱订阅表。调用方持有凭证，回调不读取 Lua 表。 */
    public NotificationToken<LuaValueTable> watch(Runnable changed) {
        if (!ref.runtime.executor().atBoundary(ref.runtime)) throw new IllegalStateException("订阅需要调度边界");
        return version.subscribe(ignored -> changed.run());
    }
    public ValueContainer value(String key) {
        if (closed) throw new IllegalStateException("脚本入口已解绑");
        return boundary(ref.runtime, () -> ref.value(version, key));
    }

    /** 只允许显式开放的业务键从宿主写入，未改变的参数不会覆盖脚本自己的修改。 */
    public DataObject snapshot(DataObject data, Set<String> parameters) {
        if (!ref.runtime.executor().atBoundary(ref.runtime)) throw new IllegalStateException("读取需要 Lua 调度边界");
        var fields = new HashMap<String, Bound>();
        for (String key : parameters) {
            if (!version.image.valueKeys().contains(key)) throw new IllegalArgumentException("脚本未声明参数 " + key);
            var value = data.get(key).or(() -> data.get(key.toLowerCase(Locale.ROOT))).orElse(null);
            if (value != null) fields.put(key, new Bound(value, value.stamp()));
        }
        try {
            for (var entry : fields.entrySet()) {
                var prior = bound.get(entry.getKey());
                if (prior == null || !prior.matches(entry.getValue().field())) {
                    writes.put(entry.getKey(), HostValues.toLua(entry.getValue().field()));
                }
            }
            bound = Map.copyOf(fields);
            var result = data.toBuilder();
            for (var key : version.image.valueKeys()) {
                var value = writes.getOrDefault(key, version.preview(key));
                result.set(key, HostValues.freeze(LuaValues.toObject(value)));
            }
            return result.build();
        } catch (LuaError error) { throw new IllegalArgumentException("无法装配脚本字段", error); }
    }

    public void commit() {
        if (changes.isEmpty() && writes.isEmpty()) return;
        if (!ref.runtime.executor().atBoundary(ref.runtime)) throw new IllegalStateException("发布需要调度边界");
        synchronized (ref) {
            changes.forEach(Runnable::run);
            changes.clear();
            ref.root = version;
        }
        try {
            for (var write : writes.entrySet()) {
                version.setValue(LuaValues.toValue(write.getKey()), write.getValue());
            }
            writes.clear();
        } catch (LuaError error) { throw new IllegalStateException("无法提交已校验的参数", error); }
    }

    public LuaFrame call(List<String> aliases, String name, ValueContainer... args) {
        if (closed) throw new IllegalStateException("脚本入口已解绑");
        LuaFileNode target = version;
        for (var alias : aliases) {
            target = target.imports.get(alias);
            if (target == null) throw new IllegalArgumentException("未知导入别名 " + alias);
        }
        return ref.callAt(version, target, name, args);
    }

    @Override public synchronized void close() {
        if (!closed) {
            closed = true;
            if (owners.decrementAndGet() == 0) ref.close();
        }
    }
}
