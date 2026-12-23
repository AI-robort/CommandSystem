package org.blackhuhu.commandsystem.util.infrastructure;

import net.neoforged.neoforge.common.util.Lazy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.function.Supplier;

/** 沿用旧项目 RegistrarSupport 的无参构造工厂，登记时校验，调用时才创建实例。 */
public final class RegistrationFactory {
    private RegistrationFactory() {}

    /** 注册时校验无参构造器，首次使用时才构造并缓存本次登记的唯一实例。 */
    public static <T> Lazy<T> lazy(Class<T> type) {
        return Lazy.of(factory(type));
    }

    public static <T> Supplier<T> factory(Class<T> type) {
        if (type.isInterface() || Modifier.isAbstract(type.getModifiers())) {
            throw new IllegalArgumentException("注册类必须可实例化: " + type.getName());
        }
        final java.lang.reflect.Constructor<T> constructor;
        try {
            constructor = type.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException("注册类缺少无参构造器: " + type.getName(), e);
        }
        if (!constructor.trySetAccessible()) {
            throw new IllegalArgumentException("无法访问注册类构造器: " + type.getName());
        }
        return () -> {
            try {
                return constructor.newInstance();
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtime) throw runtime;
                if (cause instanceof Error error) throw error;
                throw new IllegalStateException("注册类构造失败: " + type.getName(), cause);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("无法构造注册类: " + type.getName(), e);
            }
        };
    }
}
