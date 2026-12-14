package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.concurrent.CompletionStage;

/**
 * 数据库与文件来源共用的异步读取接口。调用方给 {@link DatabaseRegistry} 传入完整读取键。
 * 数据库按前缀找到所属系统的 {@link DataGetter.File}。例如 {@code controlPack:pages/main.html}
 * 向来源传入内部键 {@code pages/main.html} 和原脏标记。未知或不支持文件读取的来源直接拒绝。
 * 普通磁盘来源覆盖本系统目录下各层的全部普通文件，无需逐个注册文件或后缀。
 * 读取、烘焙和解除监听使用相同的来源，均不回退到项目根。
 * 正式选包和详情预览各自通过独立授权的 {@link ControlPackTransfer} 获取文件，单机亦如此。
 * 两个范围不得共用文件身份、缓存来源或监听。预览只在打开详情后按需读取，不参加自动预热。
 *
 * <p>来源先校验路径和适用的绑定，再通过 {@link DatabaseRegistry#cache()} 读取。
 * 不得通过绝对路径、父目录或符号链接越出对应的实际根。
 * 选包、预览与模组资源使用各自的来源，不因本地存在同名文件而改变。
 * 同一来源、同一有效绑定下的同一文件复用一个 {@link Cache.Source}，与入口写法无关。
 * 文件读取和烘焙均不阻塞调用线程。交付前再次核对绑定和版本。
 *
 * <p>读取和烘焙在本端沿途原样传递 {@link DirtyMarkTransfer}，直到负责订阅的文件来源。
 * 跨端仅关联订阅标识，实际文件由服务端监听。客户端先使相关版本失效，再置脏本地原标记。
 * 调用方强持有标记，监听者仅弱引用，按绑定、实际文件和标记对象身份去重。
 * 命中缓存、合并并发请求或标记已经为脏时，仍须为每个调用方登记监听。
 * 监听覆盖所交付版本之后的变化。失败不新增监听，也不撤销已有监听。
 *
 * <p>实际监听者确认文件变更、删除或替换后，先更新文件戳，再对该文件关联的每个有效标记调用
 * {@link DirtyMarkTransfer#markDirty()}。即使标记已经为脏，后续变更仍须通知。
 * 通知只触发置脏，不主动重读、构建节点、烘焙或置净。
 * 数据库按文件和标记记录成功交付覆盖的变更，供调用方通过
 * {@link DatabaseRegistry#markCleanIfCurrent} 确认整组数据。登记、读取、交付和写入缓存都不置净。
 * 置净不取消监听，缓存淘汰和模块空闲释放不得丢失有效监听。
 *
 * <p>读取和烘焙遇到无效键、未知来源、越权、文件缺失、读盘失败或请求过期时异常完成，
 * 保留失败原因。键格式非法或目标类型不符时，在构造存储实例前拒绝分派。
 */
public interface FileSource {
    /**
     * 可以列出文件的来源。数据库在后台按实例枚举，预热与读取共用 {@link DataGetter#key()} 的匹配规则。
     * 内建目录来源按预热模板选择要进入的目录。仅提供完整列表的来源按同一棵树逐项匹配。
     * 不提供列表的来源仍可按需读取和烘焙。枚举不加载正文、不注册逐文件监听。
     * 客户端控制包只枚举已同步的公开相对键，不同步等待网络。需要取得完整目录时
     * 使用 {@link FileRoot#files()}，预热也须等本次授权目录异步就绪。
     */
    interface Indexed extends FileSource {
        /** 当前绑定可读取的规范内部文件键快照。未选包时返回空集合。 */
        Iterable<String> fileKeys();
    }

    /**
     * 取得文件原文。缓存未命中时读完即可交付，不等待后台写入缓存。
     * @param key 数据库接收完整读取键，具体来源接收内部键
     * @param dirty 初次读取和后续刷新传入同一标记，传 null 只读取，不改变已有监听
     */
    CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty);

    /**
     * 显式请求烘焙产物。由本端 {@link Cache#bake} 调度，命中成品时无需读入原文。
     * 客户端展示烘焙器只在本机执行，使用已核验的公开来源版本，命中成品时不下载正文。
     * 可持久化的文件使用 {@link Cache.PersistentSource}，与所属实例的自动烘焙共用同一来源。
     * @param key 与 {@link #readFile} 相同的读取键
     * @param baker 该类产物共用的烘焙器
     * @param dirty 与 {@link #readFile} 共用文件监听，传 null 不改变已有监听
     * @return 烘焙成功的产物，烘焙失败时异常完成
     */
    <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker, DirtyMarkTransfer dirty);

    /**
     * 向负责订阅的来源解除该文件与标记的关联，不置净，不影响其他文件或标记。
     * 跨端共享订阅在最后一个监听解除后取消。
     * 重复解除无副作用，不为解除监听新建存储。迟到的读取或烘焙结果不能恢复监听。
     * @throws IllegalArgumentException 读取键格式非法
     */
    void unwatchFile(String key, DirtyMarkTransfer dirty);

    /** 实际文件的本地身份，由来源提供。只用于区分节点，不包含读取能力或账号凭据。 */
    interface Identity {}

    /** 一次成功读取的不可变快照。后续文件修改不会改变已取得的内容或版本。 */
    interface Snapshot {
        /**
         * 同一来源和实际包根下的同一规范文件在其生命周期内复用同一个身份对象，
         * 不同入口别名也复用。不同实际文件或文件生命周期不能共用身份。
         * 节点通过对象身份区分文件，再比较文件戳。该身份不作为持久缓存键。
         *
         * @return 来源提供的非空文件身份
         */
        Identity identity();

        /**
         * 本次字节对应的不可变文件戳。来源必须在同一文件生命周期内为同版内容提供同版戳，
         * 文件更新后提供新戳。不得返回后续会被原地修改的生产戳。
         * 只在相同来源、实际包根和文件身份下用 {@link Stamp#same} 判断同版。
         */
        Stamp stamp();

        /** 原始文件字节的独立副本。 */
        byte[] bytes();
    }
}
