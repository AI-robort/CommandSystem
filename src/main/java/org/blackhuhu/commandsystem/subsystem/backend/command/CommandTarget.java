package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 不可变的指令入口。树中替换入口不影响已经匹配的调用，失效入口不再引用旧方法。 */
record CommandTarget(String moduleKey, List<CommandInput.Parameter> parameters, MethodHandle method, Side caller) {
    static CommandTarget resolve(String moduleKey, List<CommandInput.Parameter> parameters, MethodHandle method) {
        var type = method.type();
        int count = type.parameterCount();
        if (count < 1 || count > 3 || type.parameterType(count - 1) != DataObject.class
                || !(DataObject.class.isAssignableFrom(type.returnType())
                || CompletionStage.class.isAssignableFrom(type.returnType()))) {
            throw new IllegalArgumentException("指令需要接收 DataObject 并返回快照或完成阶段 " + type);
        }
        // 由宿主提供的转发方法只接收参数快照。
        if (count == 1) return new CommandTarget(moduleKey, parameters, method, null);
        if (count == 3 && type.parameterType(1) != ServerDatabaseRegistry.class) {
            throw new IllegalArgumentException("无效的指令注入参数 " + type);
        }
        Method declaration = MethodHandles.reflectAs(Method.class, method);
        if (Modifier.isStatic(declaration.getModifiers())) {
            throw new IllegalArgumentException("本地指令须为未绑定的实例方法 " + declaration);
        }
        Command command = declaration.getDeclaredAnnotation(Command.class);
        return new CommandTarget(moduleKey, parameters, method, command == null ? null : command.side());
    }

    boolean enabled() {
        return method != null;
    }

    CommandTarget disabled() {
        return new CommandTarget(moduleKey, parameters, null, null);
    }

    // 已失效的路径仍须命中并报错。尚未配齐本地模块的声明则允许回退到参数分支。
    boolean matches(ModuleHandle<?> module) {
        return !enabled() || method.type().parameterCount() == 1
                || module != null && method.type().parameterType(0).isAssignableFrom(module.type());
    }

    CompletionStage<DataObject> invoke(ModuleHandle<?> owner, DataObject args, Supplier<Side> source,
                                      Supplier<ServerDatabaseRegistry> database, CommandResults results) {
        if (caller != null && caller != source.get()) return results.reject(Code.FORBIDDEN);
        if (method.type().parameterCount() == 1) return call(null, null, args, results);
        ServerDatabaseRegistry bound = method.type().parameterCount() == 3
                ? Objects.requireNonNull(database.get(), "缺少服务端数据库绑定") : null;
        // 方法自身的失败在 call 内转为回执，句柄加载或初始化失败才属于 UNAVAILABLE。
        return owner.invoke(instance -> call(instance, bound, args, results))
                .exceptionally(failure -> results.failure(Code.UNAVAILABLE, moduleKey, failure));
    }

    private CompletionStage<DataObject> call(Object instance, ServerDatabaseRegistry database,
                                            DataObject args, CommandResults results) {
        try {
            Object result;
            if (instance == null) result = method.invoke(args);
            else if (database != null) result = method.invoke(instance, database, args);
            else result = method.invoke(instance, args);

            CompletionStage<?> stage = result instanceof CompletionStage<?> pending
                    ? pending : CompletableFuture.completedFuture(result);
            return stage.thenApply(value -> {
                var data = DataObject.class.cast(Objects.requireNonNull(value, "指令返回空结果"));
                return instance == null ? CommandResults.forwarded(data) : results.success(data);
            }).exceptionally(failure -> results.failure(Code.EXECUTION_FAILED, moduleKey, failure));
        } catch (Error error) {
            throw error;
        } catch (Throwable failure) {
            return CompletableFuture.completedFuture(results.failure(Code.EXECUTION_FAILED, moduleKey, failure));
        }
    }
}
