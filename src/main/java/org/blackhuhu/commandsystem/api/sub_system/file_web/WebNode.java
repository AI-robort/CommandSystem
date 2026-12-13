package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Optional;
import java.util.Set;

/**
 * 文件网中的稳定节点。每个节点按对象身份去重并弱引用所有能到达它的根标记。
 * 同一节点可以同时是独立根和其他根的依赖。节点回收后不再接受读取，已交付快照仍可使用。
 *
 * @param <T> 后缀工厂解析出的文件数据类型
 */
public interface WebNode<T> {
    /** 包含来源的规范化文件路径。 */
    String path();

    /** 当前直接引用本文件的父节点，只读快照。 */
    Set<ImportWebNode<?>> parents();

    /**
     * 判断本文件是否需要重新解析，不读取文件、不改动已发布戳或脏标记。
     * 文件网先按 {@link FileSource.Snapshot#identity()} 核对文件身份。不同身份不得复用同一节点。
     * 首次构建或已发布戳与传入文件戳经 {@link Stamp#same} 比较不同，返回 true。
     * 同版仅表示本节点可以复用，所有子文件仍须独立检查。
     *
     * @param fileStamp 本次 {@link FileSource.Snapshot#stamp()} 取得的不可变文件戳
     * @return 本文件需要重新构建时为 true
     */
    boolean needsRebuild(Stamp fileStamp);

    /**
     * 取得已发布的节点快照。只接受当前绑定下已关联本节点的非空根标记。
     * 该操作不读文件、不登记新监听、不置净。需要更新时由调用方调用 {@link FileWebReader#read}。
     *
     * @param dirty 持有可达根时使用的原标记
     * @return 最近一次成功发布的快照
     * @throws IllegalStateException 节点已回收或该根已归还
     * @throws SecurityException 绑定失效或标记无权访问此节点
     */
    Snapshot<T> read(DirtyMarkTransfer dirty);

    /** 最近一次构建失败的原因。失败保留已发布的数据、版本及依赖关系，恢复成功后清空。 */
    Optional<Throwable> updateError();

    /** 同一次发布的数据与文件戳，后续发布不会修改已取得的快照。 */
    interface Snapshot<T> {
        /** 共享的不可变数据。可变类型须在交付时提供独立副本。 */
        T data();

        /**
         * 成功构建本节点时所用的 {@link FileSource.Snapshot#stamp()}。
         * 只在整轮发布成功时采纳，不能另行发号，也不能取构建结束时的最新戳。
         * 即使两次解析值相等也须采纳本次文件戳。仅子文件变化时不改父文件戳。
         *
         * @return 与本节点已发布内容对应的不可变文件戳
         */
        Stamp stamp();
    }
}
