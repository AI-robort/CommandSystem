package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.util.Map;

/**
 * 支持 import 的文件节点。当前未声明依赖时仍保留此类型。
 * 本节点携带的每个根标记都必须沿各自的依赖图传递到全部可达文件。
 * 任一后代变化都会使相关根置脏，无需父文件自身发生变化。
 *
 * @param <T> 文件自身的解析结果
 */
public interface ImportWebNode<T> extends WebNode<T> {
    /** 用已关联的原标记取得同一版本的文件数据和直接依赖。 */
    @Override
    Snapshot<T> read(DirtyMarkTransfer dirty);

    /** 直接依赖与本文件的数据属于同一次发布。 */
    interface Snapshot<T> extends WebNode.Snapshot<T> {
        /**
         * 原始引用（相对路径或带来源的完整键）到直接子节点的只读映射，保留声明顺序。
         * 指向同一实际文件的路径复用节点。读取子节点快照时仍使用本根的原标记。
         * 子节点可以独立更新，其版本不能从父节点的戳推断。
         *
         * @return 本次发布的直接依赖，无依赖时为空
         */
        Map<String, WebNode<?>> children();
    }
}
