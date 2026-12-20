package org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 每个逻辑客户端和每个逻辑服务端各有一个公共文件监听服务。
 * 单人游戏的客户端与集成服务端分别启停。各模块共用本端服务，
 * 后台任务沿用调用方取得的服务实例。
 *
 * <p>服务统一驱动一个 {@link FileWatcher}，每端最多使用一个监听工作线程。
 * 同一路径共用底层监听和内容检查，调用方无需轮询或创建线程。
 */
public interface FileWatchService extends AutoCloseable {
    /** 由本端生命周期管理方启动。重复启动不增加线程，已关闭的实例不能重新启动。 */
    void start();

    /**
     * 登记已获准访问的文件，路径按规范化的绝对路径匹配。可从多个线程登记。
     * 首次登记建立基准，不立即置脏。同一文件与同一标记只关联一次。
     * 一个文件可关联多个标记，一个标记也可关联多个文件。
     *
     * <p>确认文件创建、内容改变或删除后，服务在监听线程上、内部锁外对仍存活的关联标记
     * 调用 {@link DirtyMarkTransfer#markDirty()}。仅修改时间戳不置脏，文件删除后继续监听重建。
     * 同一轮的多次变化可以合并。置净由标记持有方负责，不解除监听。
     *
     * <p>调用方在需要监听期间强持有脏标记，服务只弱引用它。标记被回收后，
     * 服务自动清理它与所有文件的关联，无需等待文件再次变化。
     * 同一文件的其他标记继续生效，最后一个标记被回收后释放该文件的底层监听。
     *
     * @param file 本地文件路径，允许文件尚不存在
     * @param dirtyMark 由调用方持有的脏标记，不能为空
     * @throws IOException 登记监听或建立基准失败，已有监听不受影响
     * @throws IllegalStateException 服务未启动或已经关闭
     */
    void watch(Path file, DirtyMarkTransfer dirtyMark) throws IOException;

    /**
     * 立即取消本端对指定文件的全部监听，解除该路径与所有脏标记的关联并释放底层监听。
     * 不改变标记的脏状态，不影响这些标记关联的其他文件。未登记或重复取消时无操作。
     *
     * <p>丢弃该路径尚未分发的变化，已开始的置脏允许完成。再次登记时重新建立基准，
     * 不沿用旧关联或旧事件。单个调用方退出时只需释放自己持有的脏标记。
     *
     * @param file 按与 {@link #watch(Path, DirtyMarkTransfer)} 相同的规则规范化的文件路径
     */
    void unwatch(Path file);

    /**
     * 由本端生命周期管理方关闭。停止置脏，解除本端所有关联并释放监听资源。
     * 可重复关闭。新一轮启动使用新实例，旧关联不会转移。
     */
    @Override
    void close();
}
