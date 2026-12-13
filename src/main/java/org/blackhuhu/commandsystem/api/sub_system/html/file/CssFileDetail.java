package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;

/**
 * CssFileDetail —— 能提供 CSS 规则容器的文件节点能力接口。
 *
 * <p>读取方只判断本接口，不依赖具体节点类：CSS 文件节点返回自己的单个容器，
 * HTML 文件节点返回自身样式与 import 的规则表。容器身份稳定，文件更新时只整批
 * 替换内部规则并推进各自 {@link CssRuleList#stamp()}，不替换容器对象。
 */
public interface CssFileDetail {

    /**
     * 本文件编译出的 CSS 规则容器，只读、有序、无 null；尚未编译时为空列表。
     *
     * <p>返回的容器与 Root 持有的引用是同一批对象，共享而非拷贝。
     */
    List<CssRuleList> cssRuleLists();

    /**
     * 本文件 CSS 产物的版本戳，不为 null。
     *
     * <p>文件每次更新都重新解析，落到节点里则按分类检查值是否变化：只有本类内容实际
     * 变化并成功发布后才推进；同值重编、解析失败都保留旧戳。读取不编译、不读磁盘、
     * 不推进戳。返回只读视图，只用来判"同一版吗"，不比较刻度大小。
     *
     * @return CSS 产物版本
     */
    Stamp cssStamp();
}
