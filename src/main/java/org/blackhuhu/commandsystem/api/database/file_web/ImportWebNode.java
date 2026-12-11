package org.blackhuhu.commandsystem.api.database.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.util.Map;

/**
 * 支持 import 的文件节点。是否支持依赖由后缀工厂决定，当前没有 import 时仍保留此类型。
 * 文件网维护父子关系。新增依赖全部加载成功后，文件数据和依赖映射一起发布。
 *
 * @param <T> 文件自身的解析结果，例如清理 import 后的 Lua 源码及别名表
 */
public interface ImportWebNode<T> extends WebNode<T> {
    /** 一次取得同一版本的文件数据和直接依赖。 */
    @Override
    Snapshot<T> read();

    /**
     * 除本文件外，监听还覆盖当前可达的全部依赖。任一依赖内容变化均使标记置脏。
     * 依赖图更新成功后自动跟随新图，已断开且没有其他可达路径的依赖不再触发此监听。
     * 只有子文件发生变化时，父文件自身的版本戳保持不变。
     */
    @Override
    Snapshot<T> read(DirtyMarkTransfer dirty);

    /** 直接依赖与本文件的数据属于同一次发布。 */
    interface Snapshot<T> extends WebNode.Snapshot<T> {
        /**
         * 文件中声明的相对路径到直接子节点的只读映射，保留声明顺序，无依赖时为空。
         * 指向同一物理文件的路径复用同一节点。别名等格式专属信息保留在 {@link #data()} 中。
         * 映射固定了这次发布的引用关系，子节点自身的版本由其 read 方法取得。
         */
        Map<String, WebNode<?>> children();
    }
}
