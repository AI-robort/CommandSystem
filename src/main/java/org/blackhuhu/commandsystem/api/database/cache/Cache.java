package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.io.IOException;
import java.util.concurrent.CompletionStage;

/**
 * 数据库内建缓存，通过 {@link DatabaseRegistry#cache()} 取得，无须注册或按键查找。
 * 缓存仅在当前授权范围内复用，随数据库释放。账号绑定切换后，旧任务不得向新的绑定交付结果。
 * {@link Bake} 方法和普通读取共享同一缓存及同版的在途任务。
 *
 * <p>运行期按来源对象身份区分原始数据，按来源与烘焙器的对象身份组合区分产物。
 * 仅当 {@link Stamp#same} 确认同版时命中。对象身份和运行期版本戳不能用于跨启动判定。
 * 同一来源同版的并发读取共享一次加载，同一产物同版的并发请求共享一次烘焙。
 * 取消单次等待不影响其他调用方。可能阻塞的版本检查、加载和烘焙都在后台进行。
 *
 * <p>交付和发布前分别复核来源是否仍有效、版本是否仍匹配。过期任务不能覆盖新版本，
 * 尚未交付的过期请求异常完成。版本检查、加载或烘焙失败时异常完成并保留原因，
 * 不返回旧值，后续可以重试。失效的来源及产物应可回收，数据库释放后旧任务不能重新填充缓存。
 */
public interface Cache {
    /**
     * 读取当前版本的原始快照。未命中时调用 {@link Source#load}，成功即可交付，
     * 由后台任务写入缓存。写入完成前，同版请求仍能复用本次加载结果。
     */
    <T> CompletionStage<T> read(Source<T> source);

    /**
     * 复用当前来源和烘焙器的同版内存成品。未命中时先取得原始快照，再在后台烘焙。
     * 同一来源和烘焙器的同版请求共用计算，过期结果不得发布。
     *
     * @return 完整成品的异步结果。烘焙失败不影响已成功读取的原始快照
     */
    <S, T> CompletionStage<T> bake(Source<S> source, Baker<S, T> baker);

    /**
     * 一个稳定的、已获授权的数据来源。同一资源的重复请求复用同一对象。
     * 依赖账号的数据须按绑定隔离，
     * 绑定失效后旧来源立即失效。新来源不能沿用旧来源的身份。
     *
     * @param <T> 可跨线程共享的不可变数据类型
     */
    interface Source<T> {
        /**
         * 取得当前版本的固定快照，不加载正文。烘焙若依赖子节点，
         * 此戳也须覆盖相关子节点及引用关系的变化。
         * @throws IllegalStateException 来源已失效
         * @throws IOException 无法确认来源版本
         */
        Stamp stamp() throws IOException;

        /**
         * 仅在原始快照未命中时异步加载。无法取得指定版本时异常完成，
         * 禁止把其他版本的数据当作本次结果，或递归请求本来源的缓存。
         */
        CompletionStage<T> load(Stamp expected);
    }

    /** 按模块统计按需烘焙进度的来源。键只用于归类，内存命中仍按对象身份和版本戳判断。 */
    interface KeyedSource<T> extends Source<T> {
        /** 完整业务键，格式为 {@code 注册键:内部键}。 */
        String key();
    }

    /**
     * 可复用的后台烘焙器。同一处理方式和参数复用同一实例，参数变化时使用新实例。
     * 允许处理不同来源的并发任务，不持有调用方的可变状态。
     */
    @FunctionalInterface
    interface Baker<S, T> {
        /** 从指定版本的快照生成可跨线程共享的不可变产物。 */
        T bake(S snapshot) throws Exception;
    }
}
