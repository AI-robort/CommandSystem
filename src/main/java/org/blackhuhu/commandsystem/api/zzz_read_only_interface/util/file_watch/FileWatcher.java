package org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

/**
 * 供 {@link FileWatchService} 使用的底层文件事件源。各模块通过本端公共服务登记监听。
 * 每个实例代表一组监听，由使用方持有、串行调用并关闭。不同实例可以监听同一文件，
 * 各自获取变化。取走事件、解除监听或关闭一个实例都不影响其他实例。
 *
 * <p>调用方提供已获准访问的文件路径，路径按绝对路径规范化后比较。
 * 读取归档内资源时登记外层归档文件。监听器只报告可能变化的文件，
 * 文件访问权限、内容读取、版本判断和变更通知由调用方负责。
 *
 * <p>除重复关闭外，关闭后调用任何方法均抛出 {@link IllegalStateException}。
 */
public interface FileWatcher extends AutoCloseable {
    /**
     * 登记一个文件。需要覆盖首次读取期间的变化时，在读取之前登记。
     * 同一路径重复登记只保留一份监听，不清除待取事件。同目录下的文件共用目录监听。
     * 文件或父目录尚不存在时，先监听最近的现存祖先目录，目录恢复后自动接续监听。
     *
     * @param file 本地文件路径
     * @throws IOException 找不到可监听的目录或登记失败，已有监听保持有效
     */
    void watch(Path file) throws IOException;

    /**
     * 取走本组当前可用的变化，不等待下一次事件。创建、修改、删除和替换均可触发报告。
     * 同一批次中每个文件只返回一次。目录失效、重建或事件溢出时，返回受影响的已登记文件，
     * 调用方无需自行匹配祖先目录。收到事件不保证写入已完成或文件仍然存在。
     *
     * @return 已登记文件的规范化绝对路径只读快照，没有变化时返回空集
     */
    Set<Path> poll();

    /**
     * 解除本组对一个文件的监听，丢弃该文件尚未取走的通知。未登记时无操作。
     *
     * @param file 登记时的文件路径
     */
    void unwatch(Path file);

    /**
     * 仅保留本组已经登记且仍在给定集合中的文件，解除其余监听并释放空闲目录。
     * 不新增监听。传入空集后仍可重新登记。
     *
     * @param files 仍在使用的文件路径集合
     */
    void retain(Set<Path> files);

    /** 释放本组的所有监听资源并丢弃待取事件，可重复调用。 */
    @Override
    void close();
}
