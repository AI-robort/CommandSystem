package org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 一对多的弱引用更新通知注册表，每个订阅独立持有自己的更新身份证及更新函数。
 *
 * <p>广播时将调用方传入的数据或上下文逐项交给有效身份证的更新函数。
 * 同一轮广播中的订阅接收同一个上下文引用，不为各个订阅复制或冻结数据，稳定性由调用方保证。
 * 同批变化合并、更新树、戳比较及帧调度由上层处理，本接口不主动运行更新帧。
 *
 * <p>注册表只弱持有 {@link NotificationToken}，取数函数和回调由对应身份证强持有；
 * 注册表的其他字段、索引及长期待处理任务也不得绕过该弱引用关系强持有身份证、取数函数或回调。
 * 广播时可在单项调用期间临时强持有身份证。
 * 身份证的弱引用被 GC 清除后，后续通知跳过该项；
 * 失效容器条目由注册表内部维护，可延迟至下一次注册或广播时清理，调用方无需额外清理。
 *
 * <p>单线程使用。调用方在所属线程串行执行注册、广播和回调；
 * 实现不提供跨线程同步，也不自动切换执行线程。
 *
 * @param <T> 本注册表广播的数据或更新上下文类型
 */
public interface WeakNotificationRegistry<T> {

    /**
     * 登记当前数据的取数函数与更新回调，返回本次订阅独有的更新身份证。
     *
     * <p>返回的身份证强持有 reader 和 listener；get 每次调用 reader，
     * update 以传入的通知上下文调用 listener，二者互不替代，也不在身份证中缓存数据。
     * 每次登记均创建独立订阅。即使传入同一个回调对象，
     * 各次订阅也分别通知，并通过各自的身份证保持有效。
     * 本方法只登记，不立即取数或执行回调；首次数据同步可由调用方主动调用 token.get()。
     * 调用方须在需要接收通知期间持续强持有返回的身份证。
     * reader 须读取同一逻辑来源的当前数据，通知与主动读取的 T 语义一致；
     * 实际数据已变化时，主动读取可以比最后一次通知更新。
     *
     * @param reader 读取来源当前数据或访问入口的函数，非 null
     * @param listener 接收本次数据或上下文的更新函数，非 null
     * @return 本次订阅的生命周期凭证，非 null
     * @throws NullPointerException reader 或 listener 为 null
     */
    NotificationToken<T> subscribe(Supplier<? extends T> reader, Consumer<? super T> listener);

    /**
     * 在当前调用线程逐项通知本轮仍有效的订阅，每项调用一次
     * {@link NotificationToken#update(Object)} 并传入 context。
     *
     * <p>本轮候选范围限定为调用开始时已登记的订阅。
     * 处理到某项时，若其身份证的弱引用已被 GC 清除，则跳过该项；
     * 否则临时取得身份证并调用其回调。不保证不同订阅之间的调用顺序。
     *
     * <p>回调中新增的订阅从下一轮广播开始参与。
     * 同一注册表正在广播时，禁止再次调用本方法；重入调用在开始新一轮广播前抛出
     * {@link IllegalStateException}。
     * 每次正常进入本方法都发起独立广播，不在注册表内合并多次调用。
     *
     * <p>某项回调抛出 {@link RuntimeException} 时，继续尝试其余有效订阅；
     * 本轮结束后抛出首个异常，其他不同的异常对象作为 suppressed 异常保留。
     * 回调抛出 {@link Error} 时立即中止广播并传播，不保证剩余项已收到通知。
     *
     * @param context 本轮共用的数据或更新上下文，可为 null，按原引用交给各个更新函数
     * @throws IllegalStateException 在同一注册表的广播回调中重入本方法
     * @throws RuntimeException 本轮至少一个回调失败，在其余有效订阅均尝试后抛出
     */
    void notifySubscribers(T context);
}
