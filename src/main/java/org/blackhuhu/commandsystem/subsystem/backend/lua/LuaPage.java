package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.LuaFunction;

import java.util.*;

/** 文件路径对应稳定的页和环境。编译结果及导入关系按版本冻结，实际值沿当前帧路由。 */
final class LuaPage implements LuaCodePage, LuaInstance {
    final LuaFileRuntime runtime;
    final WebNode<?> origin;
    private final String path;
    private final LuaTable environment = new LuaTable();
    private Initializing loading;
    volatile Image current;
    volatile Throwable failure;

    record Image(LuaPage instance, Prototype prototype, long timestamp, LuaTable codeTable, LuaTable initialValues,
                 Set<String> valueKeys, Map<String, Version> instances, Map<String, String> wiring,
                 String source, Set<String> methods) implements Version {
        @Override public LuaTable env() { return instance.env(); }
        @Override public LuaValueTable boundValue() {
            var frame = instance.runtime.executor().currentFrame();
            var value = frame == null ? null : frame.context().boundValue(instance);
            return value != null && frame.bindings().get(value) == this ? value : null;
        }
        @Override public void bind(LuaValueTable values) { instance.valueReload(values, this); }
        @Override public void unbind(LuaRef owner) { instance.valueUnload(); }
    }

    LuaPage(LuaFileRuntime runtime, String path, WebNode<?> origin) {
        this.runtime = runtime;
        this.origin = origin;
        this.path = path;
        LuaTable meta = new LuaTable();
        meta.rawset("__index", LibFunction.create((LibFunction.TwoArg) (vm, table, key) ->
                loading != null ? loading.get(key) : bound().lookup(key)));
        meta.rawset("__newindex", LibFunction.create((LibFunction.ThreeArg) (vm, table, key, value) -> {
            if (loading != null) loading.define(key, value);
            else bound().setValue(key, value);
            return Constants.NIL;
        }));
        meta.rawset("__metatable", Constants.FALSE);
        environment.setMetatable(runtime.kernel().state(), meta);
    }

    private LuaFileNode bound() throws LuaError {
        var frame = runtime.executor().currentFrame();
        if (frame == null || !(frame.context().boundValue(this) instanceof LuaFileNode node)) {
            throw LuaValues.utf8Error("没有绑定页的执行帧 " + path);
        }
        return node;
    }

    private final class Initializing {
        final LuaTable code = new LuaTable(), defaults = new LuaTable();
        final Set<String> fields = new HashSet<>(), functions = new HashSet<>();
        final Set<String> aliases;
        Initializing(Set<String> aliases) { this.aliases = aliases; }

        LuaValue get(LuaValue key) throws LuaError {
            if (aliases.contains(key.toString()) || runtime.module().functions().hasPrefix(key.toString())) {
                throw LuaValues.utf8Error("顶层初始化不能访问导入页或宿主 " + key);
            }
            LuaValue value = code.rawget(key);
            if (value.isNil()) value = defaults.rawget(key);
            return value.isNil() ? runtime.kernel().globals().rawget(key) : value;
        }

        void define(LuaValue key, LuaValue value) throws LuaError {
            String name = key.toString();
            if (!(key instanceof LuaString) || aliases.contains(name) || !runtime.kernel().globals().rawget(key).isNil()) {
                throw LuaValues.utf8Error("页定义与导入或全局入口冲突 " + key);
            }
            if (value instanceof LuaFunction) {
                if (fields.contains(name)) throw LuaValues.utf8Error("函数与字段同名 " + name);
                functions.add(name);
                code.rawset(key, value);
            } else {
                if (functions.contains(name)) throw LuaValues.utf8Error("字段与函数同名 " + name);
                fields.add(name);
                defaults.rawset(key, value);
            }
        }
    }

    /** 依赖换版而本页未改时只更新接线，沿用原闭包和页级 local。 */
    Image stage(String source, Map<String, String> wiring, Map<String, Version> imports) {
        var old = current;
        long number = old == null ? 1 : old.timestamp + 1;
        if (old != null && old.source.equals(source) && old.wiring.equals(wiring)) {
            if (imports.size() == old.instances.size() && imports.entrySet().stream()
                    .allMatch(e -> old.instances.get(e.getKey()) == e.getValue())) return old;
            return new Image(this, old.prototype, number, old.codeTable, old.initialValues,
                    old.valueKeys, Map.copyOf(imports), old.wiring, source, old.methods);
        }
        var kernel = runtime.kernel();
        for (String alias : imports.keySet()) {
            if (!kernel.globals().rawget(alias).isNil()) throw new IllegalArgumentException(path + " 导入别名冲突 " + alias);
        }
        var code = kernel.compile(source, "@" + path);
        var candidate = new Initializing(imports.keySet());
        loading = candidate;
        try {
            var slice = new LuaSlice(kernel.state(), kernel.createClosure(code, environment));
            long start = System.nanoTime();
            do {
                var output = slice.resume(Constants.NONE);
                if (System.nanoTime() - start >= runtime.executor().limits().budgetNanos()) {
                    throw new IllegalStateException("初始化超出执行预算 " + path);
                }
                if (output != null && !slice.finished()) throw new IllegalStateException("顶层初始化不能挂起 " + path);
            } while (!slice.finished());
            return new Image(this, code, number, candidate.code, candidate.defaults, Set.copyOf(candidate.fields),
                    Map.copyOf(imports), Map.copyOf(wiring), source, Set.copyOf(candidate.functions));
        } catch (LuaError error) {
            throw new IllegalArgumentException("初始化失败 " + path + " / " + error.getMessage(), error);
        } finally {
            loading = null;
        }
    }

    @Override public void reload(String source, Map<String, String> wiring) {
        runtime.reload(this, Objects.requireNonNull(source), Map.copyOf(wiring));
    }
    @Override public UpdateResult checkUpdate() {
        var old = current;
        if (old == null) return UpdateResult.UNCHANGED;
        try {
            reload(old.source, old.wiring);
            return old == current ? UpdateResult.UNCHANGED : UpdateResult.UPDATED;
        } catch (RuntimeException error) {
            failure = error;
            return UpdateResult.FAILED;
        }
    }
    @Override public String fileName() { return path; }
    @Override public Prototype prototype() { var image = current; return image == null ? null : image.prototype; }
    @Override public LuaInstance compiled() { return current == null ? null : this; }
    @Override public long timestamp() { var image = current; return image == null ? 0 : image.timestamp; }
    @Override public Map<String, String> wiring() { var image = current; return image == null ? Map.of() : image.wiring; }
    @Override public LuaCodeLibrary getLibrary() { return runtime; }
    @Override public Throwable updateError() { return failure; }
    @Override public LuaCodePage thisPage() { return this; }
    @Override public LuaRuntime runtime() { return runtime; }
    @Override public Image version() { return current; }
    @Override public LuaTable env() { return environment; }
    @Override public void valueReload(LuaValueTable values) { valueReload(values, current); }
    @Override public void valueReload(LuaValueTable values, Version version) {
        var frame = runtime.executor().currentFrame();
        if (frame == null || frame.ownerRef() != values.ownerRef() || values.instance() != this
                || frame.bindings().get(values) != version) throw new IllegalStateException("错误的页绑定 " + path);
    }
    @Override public void valueUnload() {
        // 绑定仅保存在 LuaCall.bound，本页没有可被其他工作线程覆盖的值节点指针。
    }
}
