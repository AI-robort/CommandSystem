package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.io.IOException;
import java.util.concurrent.CompletionStage;

/**
 * 数据库内建缓存，通过 {@link DatabaseRegistry#cache()} 取得，无须注册或按键查找。
 * 内存缓存随数据库释放。只向文件系统中同名的 {@link CacheFiles} 委托持久化成品读写。
 * 文件模块管理 {@code config/command_system/cache/} 下各范围的目录，不对普通文件读取开放。
 * 内存复用、指纹、版本复核、在途任务与调度仍由本缓存负责。磁盘不可用时仍可使用内存缓存。
 * {@link Bake} 方法和普通读取共享同一缓存及同版的在途任务。
 *
 * <p>运行期按来源对象身份区分原始数据，按来源与烘焙器的对象身份组合区分产物。
 * 仅当 {@link Stamp#same} 确认同版时命中。对象身份和运行期版本戳不能用于跨启动判定。
 * 同一来源同版的并发读取共享一次加载，同一产物同版的并发请求共享一次烘焙。
 * 取消单次等待不影响其他调用方。可能阻塞的版本检查、加载和烘焙都在后台进行。
 *
 * <p>文件监听由实际文件来源负责。缓存只共享数据和计算，不持有调用方的脏标记。
 * 命中结果也须经文件来源交付，让每次请求都能完成各自的监听登记。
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
     * 先查内存。来源和烘焙器分别实现 {@link PersistentSource} 和 {@link PersistentBaker} 时，
     * 再校验本地成品。命中后直接解码交付，跳过 {@link Source#load} 和 {@link Baker#bake}。
     * 缺失、过期、损坏或无法解码时才通过 {@link #read} 取得快照并在后台烘焙。
     *
     * <p>本地成品按逻辑端、服务器或存档、账号、实际包和资源键隔离，同时核对源及依赖指纹、
     * 烘焙参数和成品格式版本。跨实例请求同一份有效成品时复用已有计算。
     * 绑定和选包代次只用于本次授权及发布复核，不作为跨启动的身份标识。
     * 后台写入完成后原子替换，失败不留下半份成品，也不影响本轮有效的内存结果。
     *
     * @return 完整成品的异步结果。烘焙失败不影响已成功读取的原始快照
     */
    <S, T> CompletionStage<T> bake(Source<S> source, Baker<S, T> baker);

    /**
     * 一个稳定的、已获授权的数据来源。同一资源的重复请求复用同一对象。
     * 文件来源由所属模块按实际资源根和规范路径区分。依赖账号或选包的数据还须按绑定隔离，
     * 绑定失效后旧来源立即失效。新来源不能沿用旧来源的身份。
     *
     * @param <T> 可跨线程共享的不可变数据类型
     */
    interface Source<T> {
        /**
         * 取得当前版本的固定快照，不加载正文。文件网烘焙若依赖子节点，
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

    /** 可跨启动识别的来源。内存版本和本地指纹必须对应同一份输入。 */
    interface PersistentSource<T> extends Source<T> {
        /** 规范化的完整资源键，格式为 {@code 注册键:内部键}。 */
        String key();

        /**
         * 取得指定版本的稳定内容指纹，覆盖影响产物的全部依赖、引用关系及配置。
         * @throws IOException 无法确认该版本时拒绝复用本地成品
         */
        String fingerprint(Stamp expected) throws IOException;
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

    /** 可保存到本地的烘焙器。只缓存可重建的数据，不保存运行时实例或会话对象。 */
    interface PersistentBaker<S, T> extends Baker<S, T> {
        /** 稳定的产物标识和版本。标识区分烘焙参数，算法或编码格式改变时递增版本。 */
        DataType productType();

        /** 对本地成品进行编码和校验解码。解码结果与同版烘焙产物具有相同语义。 */
        JavaDataCodec<T> codec();
    }
}
