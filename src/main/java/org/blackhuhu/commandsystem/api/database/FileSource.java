package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.concurrent.CompletionStage;

/**
 * 数据库与文件来源共用的本地读取接口。调用方给 {@link DatabaseRegistry} 传入完整读取键，
 * 例如 {@code controlPack:pages/main.html}。数据库按注册键找到实现本接口的存储，
 * 向它传入内部键 {@code pages/main.html} 和原脏标记。烘焙和解除监听使用相同的路由。
 * 未登记或不支持文件读取的来源直接拒绝，禁止回退到其他目录或跨端请求。
 *
 * <p>来源先校验路径和当前绑定，再通过 {@link DatabaseRegistry#cache()} 读取。
 * 不得通过绝对路径、父目录或符号链接越出获准的资源根。
 * 同一来源、同一有效绑定下的同一文件复用一个 {@link Cache.Source}，与入口写法无关。
 * 文件读取和烘焙均不阻塞调用线程。交付前再次核对绑定和版本。
 *
 * <p>读取和烘焙沿途原样传递 {@link DirtyMarkTransfer}，直到实际监听文件的模块。
 * 调用方强持有标记，监听者仅弱引用，按绑定、实际文件和标记对象身份去重。
 * 命中缓存、合并并发请求或标记已经为脏时，仍须为每个调用方登记监听。
 * 监听覆盖所交付版本之后的变化。失败不新增监听，也不撤销已有监听。
 *
 * <p>实际监听者确认文件变更后，更新来源版本并对所有有效标记调用
 * {@link DirtyMarkTransfer#markDirty()}。只通知，不主动重读或烘焙。
 * 数据库按文件和标记记录成功交付覆盖的变更，供调用方通过
 * {@link DatabaseRegistry#markCleanIfCurrent} 确认整组数据。登记、读取、交付和写入缓存都不置净。
 * 置净不取消监听，缓存淘汰和模块空闲释放不得丢失有效监听。
 *
 * <p>读取和烘焙遇到无效键、未知来源、越权、文件缺失、读盘失败或请求过期时异常完成，
 * 保留失败原因。键格式非法或目标类型不符时，在构造存储实例前拒绝分派。
 */
public interface FileSource {
    /**
     * 取得文件原文。缓存未命中时读完即可交付，不等待后台写入缓存。
     * @param key 数据库接收完整读取键，具体来源接收内部键
     * @param dirty 初次读取和后续刷新传入同一标记，传 null 只读取，不改变已有监听
     */
    CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty);

    /**
     * 显式请求烘焙产物。由 {@link Cache#bake} 调度，命中成品时无需读入原文。
     * 可持久化的文件使用 {@link Cache.PersistentSource}，与所属实例的自动烘焙共用同一来源。
     * @param key 与 {@link #readFile} 相同的读取键
     * @param baker 该类产物共用的烘焙器
     * @param dirty 与 {@link #readFile} 共用文件监听，传 null 不改变已有监听
     * @return 烘焙成功的产物，烘焙失败时异常完成
     */
    <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker, DirtyMarkTransfer dirty);

    /**
     * 向实际监听者解除该文件与标记的关联，不置净，不影响其他文件或标记。
     * 重复解除无副作用，不为解除监听新建存储。迟到的读取或烘焙结果不能恢复监听。
     * @throws IllegalArgumentException 读取键格式非法
     */
    void unwatchFile(String key, DirtyMarkTransfer dirty);

    /** 一次成功读取的不可变快照。后续文件修改不会改变已取得的内容或版本。 */
    interface Snapshot {
        /** 本次内容对应的版本，仅在同一来源、同一文件的生命周期内比较。 */
        Stamp stamp();

        /** 原始文件字节的独立副本。 */
        byte[] bytes();
    }
}
