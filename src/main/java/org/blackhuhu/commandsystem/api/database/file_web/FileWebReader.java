package org.blackhuhu.commandsystem.api.database.file_web;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.util.concurrent.CompletionStage;

/**
 * 文件网供调用方按自身周期刷新数据的入口。通过
 * {@code database.get(FileWeb.KEY, FileWebReader.class)} 取得，与 {@link FileWeb}
 * 共用一张图。沿用原有的入口持有和归还规则。
 */
public interface FileWebReader extends FileWeb {
    /**
     * 首次读取和后续刷新均由最终调用方发起。文件网通过 {@link DatabaseRegistry#readFile}
     * 请求入口及各级依赖，例如 {@code database.readFile("controlPack:pages/main.html", dirty)}。
     * 每次都将调用方的同一个标记原样传给实际监听者。即使复用已有图或命中缓存，也要为新标记登记依赖。
     * 同一标记重复读取同一目标不增加监听次数。读取本身不重复持有入口。
     *
     * <p>按文件快照解析正文，重建有变化的节点和引用关系。
     * 整轮成功后一起发布并返回入口快照。未变化的节点和版本继续复用。
     * 仅子文件变化时仍须交付更新后的依赖图。图锁内不得等待后台读取完成。
     * 读取期间再次收到通知时，本轮结果不能覆盖更新的发布，也不得清除通知。
     *
     * <p>同一标记的多个根可共享依赖。成功后按新图调整监听，只有最后一个使用该依赖的根
     * 断开引用后才解除对应来源的监听。
     * 多个标记共用节点时，一个调用方的读取、置净或退出不影响其他调用方。
     * 失败时保留上次成功的图和监听，记录 {@link WebNode#updateError()}，本次读取异常完成。
     * 调用方按自身周期检查 {@link DirtyMarkTransfer#isDirty()}，整组读取并应用成功后调用
     * {@link DatabaseRegistry#markCleanIfCurrent}。失败或仍有未交付的变化时，下个周期再试。
     *
     * @param root 当前文件网已持有的入口
     * @param dirty 调用方强持有的标记，文件网和数据源仅弱引用。传 null 只读取本次数据
     * @param <T> 已登记的入口工厂产物类型
     * @return 本次更新成功后的类型化快照。读取、解析、授权或持有失效时异常完成
     */
    <T> CompletionStage<WebNode.Snapshot<T>> read(WebNode<T> root, DirtyMarkTransfer dirty);

    /**
     * 解除这对入口和标记的订阅，迟到的读取不能恢复订阅。重复解除无副作用。
     * 不改变脏状态，不归还入口。调用方结束使用时仍须调用 {@link #releaseRoot(WebNode)}。
     */
    void unwatch(WebNode<?> root, DirtyMarkTransfer dirty);
}
