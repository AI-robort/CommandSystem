package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunThread;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.squiddev.cobalt.*;
import org.squiddev.cobalt.debug.DebugFrame;
import org.squiddev.cobalt.function.LibFunction;
import org.squiddev.cobalt.function.LuaFunction;
import org.squiddev.cobalt.function.ResumableVarArgFunction;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 注册时按签名组合两个变体。调用时只把业务参数转成快照，末尾闭包留在原 VM。 */
final class LuaHostFunction extends ResumableVarArgFunction<Void> implements LuaFunctionContainer {
    private final LuaModule module;
    private final String name;
    private final Object host;
    private final Method single, watch;
    private final RunSide side;
    private final RunThread thread;
    private final Class<?>[] types;
    private final boolean context, ref;
    private final int start, count;

    LuaHostFunction(LuaModule module, String name, Object host, Method single, Method watch,
                    RunSide side, RunThread thread) {
        this.module = module;
        this.name = name;
        this.host = host;
        this.single = single;
        this.watch = watch;
        this.side = side;
        this.thread = thread;
        if (single != null && !single.trySetAccessible() || watch != null && !watch.trySetAccessible()) {
            throw new IllegalArgumentException("无法访问宿主 " + name);
        }
        types = (single == null ? watch : single).getParameterTypes();
        context = types.length > 0 && types[0] == LuaFunctionRegistry.Context.class;
        int index = context ? 1 : 0;
        ref = types.length > index && types[index] == LuaRef.class;
        start = ref ? index + 1 : index;
        count = types.length - start - (single == null ? 1 : 0);
    }

    @Override public String name() { return name; }
    @Override public RunSide runSide() { return side; }
    @Override public RunThread runThread() { return thread; }
    @Override public LuaValue luaFunction() { return this; }

    @Override protected Varargs invoke(LuaState state, DebugFrame frame, Varargs args)
            throws LuaError, UnwindThrowable {
        LuaSlice.checkHostAllowed(state);
        if (!(module.executor().currentFrame() instanceof LuaCall call) || call.atomicDepth() != 0) {
            throw LuaValues.utf8Error("宿主调用需要可挂起的执行帧");
        }
        boolean callback = args.count() == count + 1 && args.arg(count + 1) instanceof LuaFunction;
        boolean async = single != null && CompletionStage.class.isAssignableFrom(single.getReturnType());
        if (callback ? watch == null && !async : single == null || args.count() != count) {
            throw LuaValues.utf8Error(name + " 的参数或回调不匹配");
        }
        try {
            Object[] data = new Object[count];
            for (int i = 0; i < count; i++) data[i] = HostValues.fromLua(args.arg(i + 1), types[start + i]);
            if (callback) {
                var listener = new LuaListener(call, this, data, args.arg(count + 1).checkFunction(), watch != null);
                listener.start(call);
                // 会话持有活跃监听。脚本长期保存 stop 也不能延长已退订标记和闭包的生命周期。
                var handle = new WeakReference<>(listener);
                return LibFunction.createV((vm, ignored) -> {
                    LuaSlice.checkHostAllowed(vm);
                    var active = handle.get();
                    if (active != null) active.stop();
                    return Constants.NONE;
                });
            }
            var future = read(call.session, call.callId(), data, null, null).toCompletableFuture();
            if (future.isDone()) return HostValues.toLua(future.join());
            call.waitFor(future);
            return LuaThread.yield(state, Constants.NONE);
        } catch (RuntimeException failure) {
            return new LuaReply(null, failure).values(false);
        }
    }

    @Override public Varargs resume(LuaState vm, Void ignored, Varargs args) throws LuaError {
        return ((LuaCall) module.executor().currentFrame()).takeReply().values(false);
    }

    CompletionStage<?> read(LuaSession session, UUID id, Object[] data, DirtyMarkTransfer mark, LuaListener listener) {
        Method method = mark != null ? watch : single;
        Object[] args = new Object[method.getParameterCount()];
        if (context) args[0] = new LuaCaller(session, id, thread == RunThread.LUA, listener);
        if (ref) {
            if (session.owner == null) return CompletableFuture.failedFuture(new IllegalStateException("缺少 Ref"));
            args[start - 1] = session.owner;
        }
        System.arraycopy(data, 0, args, start, data.length);
        if (mark != null) args[args.length - 1] = mark;
        if (thread == RunThread.LUA) return invokeHost(session, listener, method, args);
        return CompletableFuture.completedFuture(args)
                .thenComposeAsync(values -> invokeHost(session, listener, method, values), session.module.minecraft());
    }

    private CompletionStage<?> invokeHost(LuaSession session, LuaListener listener, Method method, Object[] args) {
        try {
            if (!session.live() || listener != null && !listener.active()) throw new IllegalStateException("监听已关闭");
            Object value = method.invoke(host, args);
            if (value instanceof CompletionStage<?> stage) return stage;
            if (CompletionStage.class.isAssignableFrom(method.getReturnType())) throw new IllegalStateException("宿主未返回异步结果");
            return CompletableFuture.completedFuture(value);
        } catch (InvocationTargetException failure) {
            return CompletableFuture.failedFuture(failure.getCause());
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }
}
