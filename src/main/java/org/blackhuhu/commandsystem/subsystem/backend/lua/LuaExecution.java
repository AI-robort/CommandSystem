package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaNode;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaRefImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.compiler.LoadState;
import org.squiddev.cobalt.function.LibFunction;

import java.util.*;
import java.util.concurrent.CompletionStage;

import static org.squiddev.cobalt.Constants.*;

/** 一帧固定一张执行图和一棵值树。当前节点随跨页调用进出，离开线程时不丢失栈。 */
final class LuaExecution {
    private final LuaKernelImpl kernel;
    private final LuaImage root;
    private final LuaNode captured;
    private final LuaRefImpl ref;
    private final LuaRef.Invocation call;
    private final LuaSlice slice;
    private final Deque<Binding> stack = new ArrayDeque<>();
    private final Map<LuaNode, Binding> nodes = new IdentityHashMap<>();
    private final Map<String, LuaValue> globals = new HashMap<>();
    private Varargs arguments;
    private boolean serial;
    private static final int MAX_WAITS = 65_536;
    private int waits;

    /** 队列中的请求只固定提交时的版本图和值树，调度到工作线程才创建协程和 Lua 参数。 */
    record Capture(LuaImage image, LuaNode tree) {
        LuaRefImpl owner() { return (LuaRefImpl) tree.ownerRef(); }
    }

    LuaExecution(LuaKernelImpl kernel, Capture binding, LuaRefImpl ref, LuaRef.ValueNode target, LuaRef.Invocation call) {
        this.kernel = kernel;
        root = binding.image();
        captured = binding.tree();
        this.ref = ref;
        this.call = call;
        LuaImage image = root;
        for (String alias : call.aliases()) image = image.imports().get(alias);
        stack.push(binding(image, (LuaNode) target));
        slice = new LuaSlice(kernel.state, image.method(call.function()));
        slice.bind(root.shared);
        arguments = kernel.values.thaw(call.arguments());
    }

    boolean serial() { return serial; }
    LuaRef.ValueNode node() { return stack.getFirst().node; }

    LuaFunctionRegistry.Context context() {
        for (Binding binding : nodes.values()) binding.flush();
        return new Context(kernel, ref.library(), call, serial, ref.renderContext());
    }

    private record Context(LuaKernelImpl kernel, LuaCodeLibraryImpl library, LuaRef.Invocation call, boolean serial,
                           RenderContext renderContext)
            implements LuaFunctionRegistry.Context {
        @Override public Side source() { return kernel.side(); }
        @Override public UUID callId() { return call.callId(); }
        @Override public DatabaseRegistry database() { return library.database(); }
        @Override public Optional<LuaRef> ref() {
            return kernel.executor().currentFrame().filter(f -> f.invocation() == call)
                    .map(f -> f.target().ownerRef());
        }
        @Override public CompletionStage<DataObject> execute(String input) {
            if (serial) throw new IllegalStateException("共享操作中不能提交指令");
            return library.executeCommand(call, input, () -> renderContext == null
                    ? kernel.commands.apply(database(), input) : renderContext.execute(input));
        }
    }

    List<DataValue> step() throws LuaError {
        ref.enter(captured);
        kernel.running.set(this);
        try {
            if (kernel.executor().cancellationRequested()) throw new java.util.concurrent.CancellationException();
            Varargs input = arguments;
            arguments = NONE;
            Varargs result;
            if (serial) result = runShared(input);
            else {
                slice.sliceBudget(LuaSlice.WORKER_SLICE);
                result = slice.resume(input);
                if (slice.transferring()) serial = true;
            }
            if (!slice.finished()) {
                // 宿主 yield 返回参数序列，调度器的时间片中断和线程移交返回 null。
                if (result != null && ++waits > MAX_WAITS) throw new IllegalStateException("Lua 调用超过累计挂起限额");
                return null;
            }
            return kernel.values.freeze(Objects.requireNonNull(result));
        } finally {
            try { for (Binding binding : nodes.values()) binding.flush(); }
            finally {
                kernel.running.remove();
                ref.leave();
            }
        }
    }

    private Varargs runShared(Varargs input) throws LuaError {
        slice.enterSerial();
        slice.deferPreemption(50000);
        // 只有串行线程遍历可变上值。备份覆盖本次调用可以到达的所有页，菱形依赖只处理一次。
        var undo = new ArrayList<StaticUndo>();
        var reachable = new HashSet<LuaImage>();
        backup(root, reachable, undo);
        try {
            var result = slice.resume(input);
            if (slice.budgetExhausted()) throw LuaValues.error("Lua 共享操作超出执行限额");
            if (kernel.executor().cancellationRequested()) throw new java.util.concurrent.CancellationException();
            // 导入代理和包装函数捕获了具体路径，只能在本帧内使用。
            for (LuaImage image : reachable) {
                StaticAccess after = image.access();
                for (var binding : nodes.values()) {
                    if (after.reaches(binding.proxy) || binding.methods.values().stream().anyMatch(after::reaches)) {
                        throw LuaValues.error("不能把本帧的导入节点或方法存入共享 local");
                    }
                }
            }
            if (slice.returningToPool()) {
                slice.rejoin(root.shared);
                serial = false;
                return null;
            }
            if (!slice.finished() || result == null) throw LuaValues.error("共享操作中不能挂起");
            return result;
        } catch (LuaError | RuntimeException | Error error) {
            for (StaticUndo saved : undo) saved.restore();
            throw error;
        }
    }

    private void backup(LuaImage image, Set<LuaImage> seen, List<StaticUndo> undo) throws LuaError {
        if (!seen.add(image)) return;
        if (!image.shared.isEmpty()) undo.add(new StaticUndo(kernel.state, image.access()));
        for (var dep : image.imports().values()) backup(dep, seen, undo);
    }

    private Binding binding(LuaImage image, LuaNode node) {
        return nodes.computeIfAbsent(node, ignored -> new Binding(image, node));
    }

    private Binding current(LuaImage image) throws LuaError {
        for (var binding : stack) if (binding.image == image) return binding;
        throw LuaValues.error("调用帧中没有该页的值节点 " + image.page().path());
    }

    LuaValue read(LuaImage image, String name) throws LuaError { return current(image).get(name); }
    void write(LuaImage image, String name, LuaValue value) throws LuaError { current(image).put(name, value); }

    private final class Binding {
        final LuaImage image;
        final LuaNode node;
        final Map<String, LuaValues.Table> tables = new LinkedHashMap<>();
        final Map<String, LuaValue> methods = new HashMap<>();
        LuaTable proxy;

        Binding(LuaImage image, LuaNode node) { this.image = image; this.node = node; }

        LuaValue get(String key) {
            LuaImage child = image.imports().get(key);
            if (child != null) return binding(child, (LuaNode) node.children().get(key)).proxy();
            if (image.method(key) != null) {
                if (stack.getFirst() == this) return image.method(key);
                return methods.computeIfAbsent(key, this::wrap);
            }
            if (!node.contains(key)) return globals.computeIfAbsent(key, kernel::global);
            DataValue original = node.read(key);
            var cached = tables.get(key);
            if (cached != null && cached.original == original) return cached.value;
            LuaValue value = kernel.values.thaw(original);
            if (value instanceof LuaTable table) tables.put(key, kernel.values.new Table(table, original));
            else if (cached != null) tables.remove(key);
            return value;
        }

        void put(String name, LuaValue value) throws LuaError {
            if (image.method(name) != null || image.imports().containsKey(name)) throw LuaValues.error("不能覆盖函数或导入 " + name);
            try {
                DataValue original = node.read(name);
                var cached = tables.get(name);
                DataValue data = cached != null && cached.original == original && cached.value == value
                        ? cached.snapshot() : kernel.values.freeze(value);
                if (!kernel.values.same(original, data) || !node.contains(name)) node.write(name, data);
                if (value instanceof LuaTable table) tables.put(name, kernel.values.new Table(table, node.read(name)));
                else tables.remove(name);
            } catch (IllegalArgumentException e) { throw LuaValues.error(name + " / " + e.getMessage()); }
        }

        // 表内写入不会触发顶层 __newindex。每次让出执行权之前同步变动及脏标记。
        void flush() {
            tables.entrySet().removeIf(entry -> {
                String name = entry.getKey();
                var table = entry.getValue();
                // 挂起期间 Java 在帧间边界替换过该字段，不能由旧缓存写回。
                if (node.read(name) != table.original) return true;
                DataValue next = table.snapshot();
                if (!kernel.values.same(table.original, next)) {
                    node.write(name, next);
                    entry.setValue(kernel.values.new Table(table.value, node.read(name)));
                }
                return false;
            });
        }

        LuaTable proxy() {
            if (proxy != null) return proxy;
            var meta = new LuaTable();
            meta.rawset("__index", LibFunction.create((LibFunction.TwoArg) (vm, tab, k) -> get(LuaValues.name(k))));
            meta.rawset("__newindex", LibFunction.create((LibFunction.ThreeArg) (vm, tab, k, v) -> {
                put(LuaValues.name(k), v);
                return NIL;
            }));
            meta.rawset("__metatable", FALSE);
            proxy = new LuaTable();
            proxy.setMetatable(kernel.state, meta);
            return proxy;
        }

        LuaValue wrap(String name) {
            var env = new LuaTable();
            env.rawset("enter", LibFunction.createV((vm, args) -> { stack.push(this); return NONE; }));
            env.rawset("leave", LibFunction.createV((vm, args) -> { stack.pop(); return NONE; }));
            env.rawset("pcall", kernel.global("pcall"));
            env.rawset("error", kernel.global("error"));
            env.rawset("fn", image.method(name));
            return LoadState.interpretedFunction(kernel.wrapper, env);
        }
    }
}
