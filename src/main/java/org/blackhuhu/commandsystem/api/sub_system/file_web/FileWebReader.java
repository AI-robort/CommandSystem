package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.util.concurrent.CompletionStage;

/** 文件网的刷新入口。刷新时机由持有根的调用方决定。 */
public interface FileWebReader extends FileWeb {
    /**
     * 按当前根和原标记刷新完整依赖图，不增加持有次数。只接受当前绑定中仍在持有的配对。
     * 首次持有、后续刷新和失败重试均遵守以下规则。
     *
     * <ol>
     *   <li>直接读取入口。每遇到一条 import，文件网按 {@link FileWeb} 的规则检查这条引用，
     *       包括从缓存恢复的依赖。拒绝引用时本轮刷新失败，不为该引用读取目标、复用节点或登记监听。</li>
     *   <li>入口和允许引用的依赖均用完整键和同一个原标记调用 {@link DatabaseRegistry#readFile}。
     *       同一轮按实际文件身份去重，菱形依赖只展开一次，遇到环不重复展开。
     *       不同根可以共用同版计算，但每个根都必须完成自己的登记和交付确认。</li>
     *   <li>各节点按 {@link WebNode#needsRebuild} 比较自己的文件戳。命中时只跳过本节点的解析，
     *       仍沿已有依赖继续读取、登记和检查。不能用父节点同版推断整棵图同版。</li>
     *   <li>变更节点用本次快照字节构建候选结果，沿新依赖继续读取。全部成功并复核绑定、
     *       持有关系和版本后，一起发布数据、文件戳和引用关系。不得在图锁内等待异步读取。</li>
     *   <li>只调整本根原标记的订阅。仅当从本根到文件的最后一条路径消失时才解除该关联。
     *       其他根即使共用已更新的中间节点，也保留各自的订阅和待刷新状态，直到各自刷新或退出。</li>
     * </ol>
     *
     * <p>失败、取消或结果过期时保留上次成功的图、节点戳和订阅，撤回本轮独占的新监听。
     * 迟到的结果不能覆盖较新的发布。失败原因通过 {@link WebNode#updateError()} 查询。
     *
     * <p>任一文件变化时，实际来源将该文件上所有有效的根标记置脏。调用方按自身周期检查
     * {@link DirtyMarkTransfer#isDirty()}，成功刷新并应用整组数据后，显式调用
     * {@link DatabaseRegistry#markCleanIfCurrent} 确认自己的标记。共享节点被重建不会代替
     * 其他根确认。刷新期间有新通知时宁可再读一轮，也不得吞掉通知。
     *
     * @param root 当前持有的入口
     * @param dirty 持有此根时传入的非空原标记
     * @param <T> 入口工厂的解析结果类型
     * @return 本轮成功发布的根快照。仅依赖发生变化时，根自身的文件戳仍可保持不变
     */
    <T> CompletionStage<WebNode.Snapshot<T>> read(WebNode<T> root, DirtyMarkTransfer dirty);
}
