package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.LuaFunction;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.function.Consumer;

/** 沿每条导入路径分别展开。换版只替换接线，已匹配的私有业务表保持身份。 */
final class LuaFileNode implements LuaValueTable {
    private static final class Values {
        final LuaTable table = new LuaTable();
        final Set<String> declared = new HashSet<>();
        final List<WeakReference<NotificationToken<LuaValueTable>>> listeners = new ArrayList<>();
        volatile LuaFileNode current;
        volatile long stamp;
        boolean notifying;
    }

    final LuaFileRef ref;
    final LuaPage.Image image;
    final List<String> path;
    final Map<String, LuaFileNode> imports;
    private final Map<LuaInstance, LuaValueTable> children;
    private final LuaTable entry = new LuaTable();
    private final Map<String, LuaValue> methods = new HashMap<>();
    private final Values values;

    static LuaFileNode prepare(LuaFileRef ref, LuaPage.Image image, LuaFileNode old, List<Runnable> commit) {
        try {
            return new LuaFileNode(ref, image, old, List.of(), commit, new int[1]);
        } catch (LuaError invalid) {
            throw new IllegalArgumentException("无法建立 Lua 值树 " + image.instance().fileName(), invalid);
        }
    }

    private LuaFileNode(LuaFileRef ref, LuaPage.Image image, LuaFileNode old,
                        List<String> path, List<Runnable> commit, int[] count) throws LuaError {
        var limits = ref.runtime.executor().limits();
        if (++count[0] > limits.valueNodeLimit() || path.size() >= limits.dependencyDepthLimit()) {
            throw new IllegalArgumentException("Lua 导入树超限 " + image.instance().fileName());
        }
        this.ref = ref;
        this.image = image;
        this.path = path;
        if (old != null && old.instance() != image.instance()) old = null;
        values = old == null ? new Values() : old.values;
        var byName = new LinkedHashMap<String, LuaFileNode>();
        var byPage = new IdentityHashMap<LuaInstance, LuaValueTable>();
        for (var link : image.instances().entrySet()) {
            var chain = new ArrayList<>(path);
            chain.add(link.getKey());
            var child = new LuaFileNode(ref, (LuaPage.Image) link.getValue(),
                    old == null ? null : old.imports.get(link.getKey()), List.copyOf(chain), commit, count);
            byName.put(link.getKey(), child);
            if (byPage.put(child.instance(), child) != null) throw new IllegalArgumentException("同页重复导入 " + link.getKey());
        }
        imports = Map.copyOf(byName);
        children = Collections.unmodifiableMap(byPage);
        var defaults = new LinkedHashMap<String, LuaValue>();
        var seen = new IdentityHashMap<LuaTable, LuaTable>();
        for (String key : image.valueKeys()) {
            if (!values.declared.contains(key) && values.table.rawget(key).isNil()) {
                defaults.put(key, copy(image.initialValues().rawget(key), seen, 0));
            }
        }
        commit.add(() -> {
            values.current = this;
            values.declared.addAll(image.valueKeys());
            defaults.forEach((key, initial) -> {
                if (values.table.rawget(key).isNil()) values.table.rawset(key, initial);
            });
            if (!defaults.isEmpty()) values.stamp++;
        });
        LuaTable meta = new LuaTable();
        meta.rawset("__index", LibFunction.create((LibFunction.TwoArg) (vm, table, key) -> lookup(key)));
        meta.rawset("__newindex", LibFunction.create((LibFunction.ThreeArg) (vm, table, key, value) -> {
            setValue(key, value);
            return Constants.NIL;
        }));
        meta.rawset("__metatable", Constants.FALSE);
        entry.setMetatable(ref.runtime.kernel().state(), meta);
    }

    private static LuaValue copy(LuaValue value, IdentityHashMap<LuaTable, LuaTable> seen, int depth) throws LuaError {
        if (value instanceof LuaFunction || value.isThread() || value instanceof LuaUserdata) {
            throw LuaValues.utf8Error("初始业务表不能包含函数、线程或宿主对象");
        }
        if (!(value instanceof LuaTable table)) return value;
        var known = seen.get(table);
        if (known != null) return known;
        if (depth >= 128 || table.getMetatable(null) != null) throw LuaValues.utf8Error("初始表嵌套过深或带有元表");
        var result = new LuaTable();
        seen.put(table, result);
        LuaValue key = Constants.NIL;
        while (true) {
            var pair = table.next(key);
            key = pair.first();
            if (key.isNil()) return result;
            result.rawset(copy(key, seen, depth + 1), copy(pair.arg(2), seen, depth + 1));
        }
    }

    LuaValue lookup(LuaValue key) throws LuaError {
        var frame = ref.runtime.executor().currentFrame();
        if (frame == null || frame.bindings().get(this) != image) throw LuaValues.utf8Error("导入节点不属于当前帧");
        var value = values.table.rawget(key);
        if (!value.isNil()) return value;
        var fn = image.codeTable().rawget(key);
        if (!fn.isNil()) {
            if (frame.currentValueTable() == this) return fn;
            return methods.computeIfAbsent(key.toString(), ignored -> wrapper(fn));
        }
        var child = imports.get(key.toString());
        return child == null ? ref.runtime.kernel().globals().rawget(key) : child.entry;
    }

    // 由 Lua 自己持有 pcall 调用栈。跨线程、挂起及恢复时不提前弹出导入节点。
    private LuaValue wrapper(LuaValue function) {
        var env = new LuaTable();
        var runtime = ref.runtime;
        env.rawset("fn", function);
        env.rawset("pcall", runtime.kernel().globals().rawget("pcall"));
        env.rawset("error", runtime.kernel().globals().rawget("error"));
        env.rawset("enter", LibFunction.createV((vm, args) -> {
            runtime.executor().currentFrame().enter(this);
            return Constants.NONE;
        }));
        env.rawset("leave", LibFunction.createV((vm, args) -> {
            runtime.executor().currentFrame().leave();
            return Constants.NONE;
        }));
        return runtime.kernel().createClosure(runtime.wrapper, env);
    }

    @Override public LuaRef ownerRef() { return ref; }
    @Override public LuaInstance instance() { return image.instance(); }
    @Override public LuaTable valueTable() { return values.table; }
    @Override public LuaTable scriptTable() { return entry; }
    /** 预览新增字段的初始值，未提交的默认值不能提前写进活动 Ref。 */
    LuaValue preview(String key) {
        var current = values.table.rawget(key);
        return !values.declared.contains(key) && current.isNil() ? image.initialValues().rawget(key) : current;
    }

    @Override public long valueStamp() { return values.stamp; }
    @Override public LuaValue getValue(LuaValue key) { return values.table.rawget(key); }
    @Override public Map<LuaInstance, LuaValueTable> children() { return children; }
    @Override public LuaValueTable child(LuaInstance page) { return children.get(page); }

    @Override public void setValue(LuaValue key, LuaValue value) throws LuaError {
        if (values.notifying) throw LuaValues.utf8Error("通知中不能回写当前节点");
        if (!image.codeTable().rawget(key).isNil() || imports.containsKey(key.toString())
                || !ref.runtime.kernel().globals().rawget(key).isNil()) throw LuaValues.utf8Error("不能覆盖 Lua 入口 " + key);
        if (value.equals(values.table.rawget(key))) return;
        values.table.rawset(key, value);
        values.stamp++;
        notifySubscribers();
    }

    @Override public boolean setIfStamp(long expected, LuaValue key, LuaValue value) throws LuaError {
        if (values.stamp != expected) return false;
        setValue(key, value);
        return true;
    }

    @Override public NotificationToken<LuaValueTable> subscribe(Consumer<? super LuaValueTable> listener) {
        Objects.requireNonNull(listener);
        var token = new NotificationToken<LuaValueTable>() {
            @Override public LuaValueTable get() { return values.current; }
            @Override public void update(LuaValueTable context) { listener.accept(context); }
        };
        values.listeners.add(new WeakReference<>(token));
        return token;
    }

    @Override public void notifySubscribers() {
        if (values.notifying) throw new IllegalStateException("不能重入值通知");
        values.notifying = true;
        RuntimeException failure = null;
        try {
            values.listeners.removeIf(link -> link.get() == null);
            for (var link : List.copyOf(values.listeners)) {
                var token = link.get();
                if (token == null) continue;
                try { token.update(values.current); }
                catch (RuntimeException error) {
                    if (failure == null) failure = error;
                    else if (failure != error) failure.addSuppressed(error);
                }
            }
        } finally { values.notifying = false; }
        if (failure != null) throw failure;
    }
}
