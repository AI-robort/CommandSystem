package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Optional;

/**
 * 独立的磁盘写入方法。仅由 {@link ResourceCacheRegistry#registerStore} 交给对应的生产者或接收者。
 * 根目录固定为 config/command_system/cache/server 或 config/command_system/cache/client。
 * 同一端的所有类型共用按正文摘要寻址的 objects 目录。entries 按声明与入口分别索引，
 * tmp 存放尚未提交的临时文件。实例标识、用户输入和来源标识不可直接作为文件名。
 *
 * <p>同步方法只供工作线程使用，不占用游戏主线程，不负责调度或发送网络消息。
 * 只在已冻结的所属运行时内有效，关闭后拒绝新操作和迟到提交。调用者不能指定磁盘路径。
 * 读取错误、超限或写入失败抛出 {@link IOException}，无效参数抛出 {@link IllegalArgumentException}。
 */
public interface ResourceCacheStore {
    /**
     * 可持久化的入口记录。id 是类型内的不透明实例标识，inputs 是业务方的只读依赖记录。
     * 可记录来源身份、文件摘要、缺失状态、目录成员以及依赖成品的版本。运行时对象、授权、
     * 选包周期、监听器和随机快照修订号均不能用作跨启动复用依据。
     */
    record Memo(String id, DataObject inputs, Artifact artifact) {}

    /**
     * 在当前声明下查找上一次成功写入的入口。核对生产者、实现版本、收发方向、格式、
     * 长度和摘要，缺失、损坏或版本不匹配时返回空。旧工程带格式前缀的摘要不可当作正文摘要。
     * 业务方仍须按本轮实际来源复核 inputs，确认依赖未变后才可跳过烘焙。
     *
     * @param id 类型内稳定的非空白入口标识
     * @return 可供业务层复核的记录
     * @throws IOException 无法访问缓存目录或存储介质
     */
    Optional<Memo> lookup(String id) throws IOException;

    /**
     * 按确切成品身份打开已校验的字节流，供重启装载、同端交付或已授权的远端成品查重。
     * 此查询不依赖当前入口索引，旧引用在使用期间仍能读取原版本。
     *
     * @param artifact 本类型的完整成品身份
     * @return 缺失或损坏时为空，成功返回的独立流由调用方关闭
     * @throws IOException 无法访问存储介质
     */
    Optional<InputStream> open(Artifact artifact) throws IOException;

    /** 将本次已确认的成品写入受限输出流。不得保留、关闭流或跨线程续写。 */
    @FunctionalInterface
    interface Output {
        void write(OutputStream output) throws IOException;
    }

    /**
     * 暂存正文并计算长度和摘要。正文完成和校验成功后才可提交索引，索引通过临时文件原子替换。
     * 同一入口按提交次序协调，迟到任务不得覆盖新版本。内容相同可复用已有正文，
     * 依赖变化仍更新索引。写入或校验失败清理本次临时输出，保留先前成功的记录。
     * 生产者负责在提交前复核本批输入，接收者还须验证预期引用、解码结果和当前授权。
     *
     * @param id 类型内的非空白入口标识
     * @param inputs 与本次成品一致的依赖记录，没有依赖时提供空快照
     * @param output 输出成品字节的回调，仅在本次调用中执行
     * @return 已提交的记录，不自动发布为业务数据
     * @throws IOException 输出、校验或提交失败
     */
    Memo write(String id, DataObject inputs, Output output) throws IOException;

    /**
     * 仅在索引仍指向预期记录时撤下入口。不能影响同正文的其他入口、旧工地或在途读取。
     *
     * @param expected 从本存储取得的原记录
     * @return 成功撤下时为 true，已移除或已被替换时为 false
     * @throws IOException 无法更新索引
     */
    boolean withdraw(Memo expected) throws IOException;
}
