package org.blackhuhu.commandsystem.api.database.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;

/**
 * 文件网中的稳定节点。纯叶子节点只需实现本接口，支持 import 的节点实现 {@link ImportWebNode}。
 * 同一节点在重新加载时保持身份。回收后，读取和重载均抛出 {@link IllegalStateException}。
 * 已取得的快照仍可使用，但快照中的子节点引用不会阻止回收。
 *
 * @param <T> 后缀工厂解析出的文件数据类型
 */
public interface WebNode<T> {
    /** 包含来源的规范化文件身份路径。 */
    String path();

    /** 所有直接引用本文件的节点，只读快照。入口身份与是否存在父节点无关。 */
    Set<ImportWebNode<?>> parents();

    /** 取得最近成功发布的快照，不重新读取文件，也不影响已有监听。 */
    Snapshot<T> read();

    /**
     * 在同一次读取中取得快照并登记持续监听，覆盖该快照之后的变化。
     * 调用方强持有标记，节点按对象身份去重并弱引用。传 null 等同于 {@link #read()}。
     * 内容实际改变并成功发布后置脏，不替调用方置净。监听不增加根持有次数。
     * 本节点被回收时，最后向仍在监听的标记置脏一次，随后移除监听。
     */
    Snapshot<T> read(DirtyMarkTransfer dirty);

    /** 最近一次重载失败的原因。失败保留已发布的数据、版本及依赖关系，恢复成功后清空。 */
    Optional<Throwable> updateError();

    /** 使用当前文件内容重新尝试加载。失败时记录错误并抛出异常。 */
    void retryReload() throws IOException;

    /** 同一次成功发布的数据和只读版本戳。后续发布不会改变已取得的快照。 */
    interface Snapshot<T> {
        /** 共享的不可变数据。可变类型须在交付时提供独立副本。 */
        T data();

        /** 仅比较本文件的数据及直接依赖声明是否为同一版。 */
        Stamp stamp();
    }
}
