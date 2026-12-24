package org.blackhuhu.commandsystem.api.subsystem.html.file;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;

/**
 * HTML 文件内的一处静态声明。节点与文件根属于同一版本，父子关系只描述本文件中的声明位置。
 * 条件隐藏或循环展开不改变此树。导入的内容保留原文件归属，运行时父子关系由页面实例给出。
 *
 * <p>同一版本的公共渲染数据和函数可供多个页面复用。
 * 文件节点不持有组件实例、实际坐标、账号数据、Lua 实例或交互状态。
 */
public interface FileNode {
    /** {@return 直接声明本节点的文件根} */
    FileRoot getRoot();

    /** {@return 本节点的标签名，即组件注册键，例如 {@code text}} */
    String getTag();

    /** {@return 文件声明的只读原始属性表} 保留属性名大小写，{@code :=} 绑定的属性名保留末尾冒号。 */
    Map<String, String> getAttributes();

    /**
     * {@return 别名标签或模板内 import 引用的 HTML 文件根，普通节点返回空}
     * 与本次文件网中的目标节点为同一对象。引用不改变目标文件内的父子关系。
     */
    Optional<FileRoot> getImport();

    /**
     * {@return 按原始键名保存的只读 Lua 绑定表达式，键去掉末尾的绑定冒号}
     * 包含样式绑定和操作绑定。此阶段不创建作用域或执行脚本。
     */
    Map<String, String> getLuaBindings();

    /** {@return 静态属性和标签内 style 声明的独立字段快照} 同名属性优先于 style，不对 Lua 绑定求值。 */
    DataObject getRenderData();

    /**
     * {@return 按绘制顺序排列的公共渲染函数列表，无绘制项时为空}
     * 列表只读。文件网仅准备声明，尚未装配样式和组件的文件节点返回空列表。
     */
    List<RenderFunction> getRenderMethods();

    /** {@return 按阶段、顺序和注册键排列的只读公共排布方法表} 文件阶段未装配排布时为空。 */
    SequencedMap<String, LayoutMethod> getLayoutMethods();

    /** {@return 本文件内的父节点，顶层节点返回空} */
    Optional<FileNode> getParent();

    /** {@return 按文件声明顺序排列的只读直属子节点列表} 同一循环体只出现一次。 */
    List<FileNode> children();
}
