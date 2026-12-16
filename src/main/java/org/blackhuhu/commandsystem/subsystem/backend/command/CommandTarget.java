package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 不可变的指令入口。树中替换入口不影响已经匹配的调用，失效入口不再引用旧方法。 */
record CommandTarget(String template, String moduleKey, List<CommandInput.Parameter> parameters, MethodHandle method, Side caller,
                     boolean watchable, CommandRoute route, UUID exportId) {
    static CommandTarget resolve(String template, String moduleKey, List<CommandInput.Parameter> parameters, MethodHandle method,
                                 Side execution) {
        var type = method.type();
        int count = type.parameterCount();
        boolean watchable = count > 0 && type.parameterType(count - 1) == DirtyMarkTransfer.class;
        if (watchable) count--;
        if (count < 1 || count > 3 || type.parameterType(count - 1) != DataObject.class
                || !(DataObject.class.isAssignableFrom(type.returnType())
                || CompletionStage.class.isAssignableFrom(type.returnType()))) {
            throw new IllegalArgumentException("指令需要接收 DataObject 并返回快照或完成阶段 " + type);
        }
        // 统一调用形状。普通方法忽略末尾标记，只有声明了该参数的入口能参与刷新。
        MethodHandle call = watchable ? method : MethodHandles.dropArguments(method, count, DirtyMarkTransfer.class);
        if (count == 1) return new CommandTarget(template, moduleKey, parameters, call, null, watchable, null, null);
        Method declaration = MethodHandles.reflectAs(Method.class, method);
        if (Modifier.isStatic(declaration.getModifiers())) {
            throw new IllegalArgumentException("本地指令须为未绑定的实例方法 " + declaration);
        }
        Command command = declaration.getDeclaredAnnotation(Command.class);
        Side caller = command == null ? null : command.side();
        if (count == 3) {
            Class<?> injected = type.parameterType(1);
            if (injected == RenderContext.class) {
                if (execution == Side.SERVER || caller != null && caller != Side.CLIENT) {
                    throw new IllegalArgumentException("只有客户端本地指令可注入渲染上下文 " + declaration);
                }
                caller = Side.CLIENT;
            } else if (injected != CommandFrame.class && (injected != ServerDatabaseRegistry.class || execution == Side.CLIENT)) {
                throw new IllegalArgumentException("无效的指令注入参数 " + declaration);
            }
        }
        return new CommandTarget(template, moduleKey, parameters, call, caller, watchable, null, null);
    }

    CommandTarget expose(CommandRoute declaration) {
        return new CommandTarget(template, moduleKey, parameters, method, caller, watchable, declaration, UUID.randomUUID());
    }

    boolean proxy() { return route != null && method == null; }

    boolean enabled() {
        return method != null || proxy();
    }

    CommandTarget disabled() {
        return new CommandTarget(template, moduleKey, parameters, null, null, false, null, null);
    }

    // 已失效的路径仍须命中并报错。尚未配齐本地模块的声明则允许回退到参数分支。
    boolean matches(ModuleHandle<?> module) {
        return !enabled() || proxy() || method.type().parameterCount() == 2
                || module != null && method.type().parameterType(0).isAssignableFrom(module.type());
    }

    boolean needsDatabase() {
        return !proxy() && method.type().parameterCount() == 4 && method.type().parameterType(1) == ServerDatabaseRegistry.class;
    }

    boolean needsFrame() {
        return !proxy() && method.type().parameterCount() == 4 && method.type().parameterType(1) == CommandFrame.class;
    }

    boolean synchronousChild() {
        return !proxy() && method.type().parameterCount() > 2 && !needsDatabase()
                && DataObject.class.isAssignableFrom(method.type().returnType());
    }

    CompletionStage<DataObject> invoke(CommandFrameImpl frame, BackendRegistryImpl backend, ModuleHandle<?> owner, DataObject args,
                                       ServerDatabaseRegistry database, RenderContext context, CommandSubscription watch) {
        DirtyMarkTransfer dirty = watch == null ? null : watch.link.source();
        CommandResults results = backend.results;
        if (context != null && !context.isOpen()) return results.reject(Code.UNAVAILABLE);
        if (proxy()) return backend.forward(frame, route, watch);
        if (method.type().parameterCount() == 2) return call(frame, null, null, args, results, dirty);
        Object injected;
        if (method.type().parameterCount() == 3) injected = null;
        else if (needsFrame()) injected = frame;
        else if (method.type().parameterType(1) == RenderContext.class) {
            if (context == null) return results.reject(Code.FORBIDDEN);
            injected = context;
        } else injected = Objects.requireNonNull(database, "缺少服务端数据库绑定");
        return owner.invoke(instance -> {
            backend.bind(instance);
            // 首次加载模块可能触发界面关闭。交给实际方法前重新检查发起时绑定的上下文。
            if (context != null && !context.isOpen()) return results.reject(Code.UNAVAILABLE);
            return call(frame, instance, injected, args, results, dirty);
        }).exceptionally(failure -> results.failure(Code.UNAVAILABLE, moduleKey, failure));
    }

    private CompletionStage<DataObject> call(CommandFrameImpl frame, Object instance, Object injected,
                                            DataObject args, CommandResults results, DirtyMarkTransfer dirty) {
        try {
            Object result;
            if (instance == null) result = method.invoke(args, dirty);
            else if (injected != null) result = method.invoke(instance, injected, args, dirty);
            else result = method.invoke(instance, args, dirty);

            if (needsFrame()) frame.checkReturn(result);
            CompletionStage<?> stage = result instanceof CompletionStage<?> pending
                    ? pending : CompletableFuture.completedFuture(result);
            return stage.thenApply(value -> {
                var data = DataObject.class.cast(Objects.requireNonNull(value, "指令返回空结果"));
                return instance == null ? CommandResults.forwarded(data) : results.success(data);
            }).exceptionally(failure -> results.failure(Code.EXECUTION_FAILED, moduleKey, failure));
        } catch (CommandFrameImpl.Abort aborted) {
            return results.reject(aborted.code);
        } catch (SecurityException denied) {
            return results.reject(Code.FORBIDDEN);
        } catch (Error error) {
            throw error;
        } catch (Throwable failure) {
            return CompletableFuture.completedFuture(results.failure(Code.EXECUTION_FAILED, moduleKey, failure));
        }
    }
}
