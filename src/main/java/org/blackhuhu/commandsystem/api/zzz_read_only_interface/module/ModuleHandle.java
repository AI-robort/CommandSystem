package org.blackhuhu.commandsystem.api.zzz_read_only_interface.module;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.Context;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 一个逻辑端、一次运行时中，单个注册项的稳定句柄。所属注册表及其桥接方法共享同一个句柄。
 * 释放只影响当前实例，句柄在下次访问时仍可使用。运行时卸载后不得继续使用旧句柄。
 * 每个新实例在对外可用前都会收到一次初始化调用，未指定数据时传入空快照。
 *
 * @param <T> 版本选择后保留的模块类型
 */
public final class ModuleHandle<T extends Module> {
    private enum State { EMPTY, INITIALIZING, READY, SAVING }

    private final Class<T> type;
    private final Lazy<T> instance;
    // 由句柄锁保护。单独记录状态，避免为了判断是否可释放而触发 Lazy.get()。
    private State state = State.EMPTY;
    private int activeCalls;
    private Context initData;

    /**
     * 登记时校验无参构造器，不构造模块。首次访问和释放后重建时，
     * 使用空快照或上级通过 {@link #init(Context)} 设置的最新上下文初始化，成功后才缓存实例。
     *
     * @param type 注册类，供注册表检查接口匹配
     * @throws IllegalArgumentException 注册类不可实例化或没有可访问的无参构造器
     */
    public ModuleHandle(Class<T> type) {
        this.type = Objects.requireNonNull(type, "type");
        Supplier<T> factory = RegistrationFactory.factory(type);
        var empty = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        initData = () -> empty;
        this.instance = Lazy.of(() -> {
            T module = factory.get();
            module.init(initData);
            return module;
        });
    }

    /** 返回注册类，供 {@link Module#has} 在实例化前检查接口匹配情况。 */
    public Class<T> type() {
        return type;
    }

    /**
     * 供注册表预热或直接查询。返回当前已初始化的实例，释放后再次获取会触发重建。
     * 不得跨释放周期缓存返回值。指令和数据获取桥接使用 {@link #invoke}。
     *
     * @throws IllegalStateException 重入初始化或保存，或本次创建失败
     */
    public synchronized T get() {
        if (state == State.READY) return instance.get();
        if (state != State.EMPTY) {
            throw new IllegalStateException("模块生命周期重入 " + type.getName() + " / " + state);
        }
        state = State.INITIALIZING;
        try {
            T module = instance.get();
            state = State.READY;
            return module;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("模块初始化失败: " + type.getName(), failure);
        } finally {
            if (state == State.INITIALIZING) state = State.EMPTY;
        }
    }

    /** 兼容只传初始化数据的调用方。 */
    public void init(DataObject data) {
        Objects.requireNonNull(data, "data");
        init(() -> data);
    }

    /**
     * 未加载时只保留最新上下文。已加载时同步刷新原实例，成功后保留完整的上下文，
     * 供释放后重建使用。上级提供的上下文应当可复用，不能包含仅本次回调有效的对象。
     * 刷新期间阻止新的查询和桥接调用取得实例，已在执行的业务由模块自行协调。
     *
     * @param context 新的初始化上下文
     * @throws IllegalStateException 生命周期重入或刷新失败。失败时不替换句柄中原有的快照
     */
    public synchronized void init(Context context) {
        Objects.requireNonNull(context, "context");
        if (state == State.EMPTY) {
            initData = context;
            return;
        }
        if (state != State.READY) {
            throw new IllegalStateException("模块生命周期重入 " + type.getName() + " / " + state);
        }
        state = State.INITIALIZING;
        try {
            instance.get().init(context);
            initData = context;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("模块刷新失败: " + type.getName(), failure);
        } finally {
            state = State.READY;
        }
    }

    /**
     * 在当前模块实例上执行一次桥接调用。回调使用传入的实例，不能捕获旧实例。
     * 同步方法的结果由桥接层包装为已完成的阶段。异步方法返回代表实际工作结束的阶段。
     *
     * @param call 已完成权限校验的调用
     * @param <R> 调用结果类型
     * @return 本次调用的完成阶段，包含初始化或执行时发生的错误
     */
    public <R> CompletionStage<R> invoke(Function<? super T, ? extends CompletionStage<R>> call) {
        Objects.requireNonNull(call, "call");
        T module;
        try {
            synchronized (this) {
                module = get();
                activeCalls++;
            }
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }

        // 在锁外调用业务方法。调用方取消等待时，仍由实际工作完成的回调解除占用。
        CompletableFuture<R> result = new CompletableFuture<>();
        try {
            call.apply(module).whenComplete((value, failure) -> {
                finishCall();
                if (failure == null) result.complete(value);
                else result.completeExceptionally(failure);
            });
        } catch (RuntimeException | Error failure) {
            finishCall();
            if (failure instanceof Error error) throw error;
            result.completeExceptionally(failure);
        }
        return result;
    }

    private synchronized void finishCall() {
        activeCalls--;
    }

    /**
     * 所属注册表确认已到空闲期限且没有直接持有者后调用。桥接方法挂起期间仍占用实例。
     * 子模块自行保存成功后才清空缓存。保存失败保留原实例，后续可重试。
     *
     * @return 本次是否释放了实例。未加载或仍在使用时返回 false
     * @throws IllegalStateException 子模块保存失败
     */
    public synchronized boolean release() {
        if (state != State.READY || activeCalls != 0) return false;
        state = State.SAVING;
        try {
            instance.get().saveOnRelease();
            instance.invalidate();
            state = State.EMPTY;
            return true;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("模块保存失败: " + type.getName(), failure);
        } finally {
            if (state == State.SAVING) state = State.READY;
        }
    }
}
