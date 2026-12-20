package org.blackhuhu.commandsystem.backend.command;

import com.google.common.reflect.TypeToken;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.CommandFunction;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.concurrent.CompletionStage;

/** 树中只保留未绑定的方法。每次调用在模块句柄占用期间取得本次实例。 */
@FunctionalInterface
interface CommandMethod {
    CommandFunction bind(BackendMethod instance);

    static CommandMethod resolve(Class<? extends BackendMethod> owner, Method method) {
        var args = method.getParameterTypes();
        boolean plain = Arrays.equals(args, new Class<?>[]{DataObject.class});
        if (method.getDeclaringClass() != owner || method.isSynthetic() || method.isBridge()
                || Modifier.isStatic(method.getModifiers()) || Modifier.isAbstract(method.getModifiers())
                || !plain && !Arrays.equals(args, new Class<?>[]{CommandFrame.class, DataObject.class})
                || !CompletionStage.class.isAssignableFrom(method.getReturnType())
                || !DataObject.class.isAssignableFrom(TypeToken.of(method.getGenericReturnType())
                        .resolveType(CompletionStage.class.getTypeParameters()[0]).getRawType()))
            throw new IllegalArgumentException("无效的异步指令签名 " + method);
        try {
            var target = MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflect(method);
            if (plain) target = MethodHandles.dropArguments(target, 1, CommandFrame.class);
            var call = target.asType(MethodType.methodType(CompletionStage.class,
                    BackendMethod.class, CommandFrame.class, DataObject.class));
            return instance -> (frame, argsData) -> {
                try {
                    @SuppressWarnings("unchecked")
                    var result = (CompletionStage<DataObject>) call.invokeExact(instance, frame, argsData);
                    return result;
                } catch (RuntimeException | Error error) {
                    throw error;
                } catch (Throwable failure) {
                    throw new IllegalStateException("执行指令失败 " + method, failure);
                }
            };
        } catch (IllegalAccessException failure) {
            throw new IllegalArgumentException("无法访问指令方法 " + method, failure);
        }
    }
}
