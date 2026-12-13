package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;
import org.blackhuhu.commandsystem.util.infrastructure.MarkPool;
import org.squiddev.cobalt.*;

import java.util.*;

/** 一个文件入口的私有状态及队列。发布只替换根指针，已排队的帧继续持有原树。 */
final class LuaFileRef implements LuaRef {
    final LuaFileRuntime runtime;
    final LuaFileWatch watch;
    private final UUID key;
    private final int id = MarkPool.next(this);
    private final String fingerprint = UUID.randomUUID().toString();
    volatile LuaFileNode root;
    LuaSession session;
    volatile Throwable failure;
    private volatile boolean closing, destroyed, closed;

    LuaFileRef(LuaFileRuntime runtime, LuaFileWatch watch, UUID refKey) {
        key = refKey == null ? UUID.randomUUID() : refKey;
        this.runtime = runtime;
        this.watch = watch;
    }

    @Override public UUID refKey() { return key; }
    @Override public int id() { return id; }
    @Override public String fingerprint() { return fingerprint; }
    @Override public String address() { return fingerprint + "@" + id; }
    @Override public LuaInstance rootInstance() { return root.instance(); }
    @Override public LuaCodeLibrary library() { return runtime; }
    @Override public LuaRuntime runtime() { return runtime; }
    @Override public WebNode<?> rootNode() { return watch == null ? null : watch.root; }
    @Override public LuaPage.Image version() { return root.image; }
    @Override public LuaValueTable rootValue() { return root; }
    @Override public LuaTable env() { return root.image.env(); }
    @Override public boolean isDestroyed() { return destroyed; }
    @Override public boolean isClosing() { return closing && !closed; }
    @Override public boolean isClosed() { return closed; }
    @Override public Throwable updateError() { return failure; }

    private LuaFileNode resolve(LuaValueTable target) {
        if (closed || destroyed || !(target instanceof LuaFileNode original) || original.ref != this) {
            throw new IllegalArgumentException("无效的 Lua 值节点");
        }
        LuaFileNode node = root;
        for (var alias : original.path) {
            node = node.imports.get(alias);
            if (node == null) throw new IllegalArgumentException("导入路径已移除");
        }
        if (node.valueTable() != original.valueTable()) throw new IllegalArgumentException("导入目标已换代");
        return node;
    }

    @Override public ValueContainer value(String key) { return value(root, key); }
    @Override public ValueContainer value(LuaValueTable target, String key) {
        try { return ValueContainer.ofLua(resolve(target).getValue(LuaValues.toValue(key))); }
        catch (LuaError error) { throw new IllegalArgumentException(key, error); }
    }

    @Override public void env(String path, ValueContainer value) {
        var parts = path.split("\\.", -1);
        var node = root;
        for (int i = 0; i < parts.length - 1; i++) {
            node = node.imports.get(parts[i]);
            if (node == null) throw new IllegalArgumentException("找不到导入 " + path);
        }
        env(node, parts[parts.length - 1], value);
    }

    @Override public void env(LuaValueTable target, String key, ValueContainer value) {
        if (key.isBlank()) throw new IllegalArgumentException("字段名为空");
        try { resolve(target).setValue(LuaValues.toValue(key), value.toLua()); }
        catch (LuaError error) { throw new IllegalArgumentException(key, error); }
    }

    record Request(UUID callId, UUID refKey, String rootPath, List<String> aliases, String function,
                   List<DataValue> arguments) implements Invocation {}

    @Override public synchronized LuaFrame call(String function, ValueContainer... args) {
        return call(root, function, args);
    }

    @Override public synchronized LuaFrame call(LuaValueTable target, String function, ValueContainer... args) {
        if (closing || closed || destroyed || watch != null && watch.dirty.isDirty() && !watch.current()) {
            throw new IllegalStateException("Lua Ref 已关闭或原文件根已失效");
        }
        return callAt(root, resolve(target), function, args);
    }

    synchronized LuaFrame callAt(LuaFileNode version, LuaFileNode node, String function, ValueContainer... args) {
        if (closed || closing || destroyed || version.ref != this) throw new IllegalStateException("失效的 Lua 入口");
        if (!node.image.methods().contains(function)) throw new IllegalArgumentException("未定义 Lua 函数 " + function);
        var arguments = Arrays.stream(args).map(value -> HostValues.freeze(value.toJava())).toList();
        var frame = new LuaCall(session, node, null, null, null, version);
        frame.entry(new Request(frame.callId(), key, version.image.instance().fileName(), node.path, function, arguments));
        runtime.executor().submit(frame);
        return frame;
    }

    @Override public synchronized UpdateResult checkUpdate() {
        if (closed || destroyed) throw new IllegalStateException("Lua Ref 已关闭");
        var candidate = root.image.instance().version();
        if (candidate == version()) return failure == null ? UpdateResult.UNCHANGED : UpdateResult.FAILED;
        try {
            var commit = new ArrayList<Runnable>();
            var next = LuaFileNode.prepare(this, candidate, root, commit);
            commit.forEach(Runnable::run);
            root = next;
            failure = null;
            return UpdateResult.UPDATED;
        } catch (RuntimeException error) {
            failure = error;
            return UpdateResult.FAILED;
        }
    }

    @Override public void close() {
        if (closed || closing) return;
        closing = true;
        runtime.executor().drain(session);
    }

    void destroy() {
        destroyed = true;
        session.close();
    }

    void released() {
        try {
            if (watch != null) watch.close();
            runtime.remove(this);
        } finally {
            closed = true;
        }
    }

    private record Tree(String path, DataObject values, Map<String, ValueSnapshot> children) implements ValueSnapshot {}
    private record Saved(UUID refKey, ValueSnapshot root, boolean closing) implements Snapshot {}

    @Override public Snapshot snapshot() {
        if (closed || destroyed || watch == null || session.gui != null) throw new IllegalStateException("该 Ref 不可保存");
        return new Saved(key, snapshot(root), closing);
    }

    private Tree snapshot(LuaFileNode node) {
        var values = HostValues.builder();
        try {
            LuaValue key = Constants.NIL;
            while (true) {
                var pair = node.valueTable().next(key);
                key = pair.first();
                if (key.isNil()) break;
                if (!(key instanceof LuaString field)) throw new IllegalStateException("业务字段须为字符串");
                values.put(LuaValues.decodeUtf8(field), HostValues.freeze(LuaValues.toObject(pair.arg(2))));
            }
            for (String name : node.image.valueKeys()) if (node.valueTable().rawget(name).isNil()) values.putNull(name);
        } catch (LuaError error) { throw new IllegalStateException("业务数据不可保存", error); }
        var children = new LinkedHashMap<String, ValueSnapshot>();
        node.imports.forEach((alias, child) -> children.put(alias, snapshot(child)));
        return new Tree(node.image.instance().fileName(), values.build(), Map.copyOf(children));
    }
}
