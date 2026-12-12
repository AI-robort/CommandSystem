package org.blackhuhu.commandsystem.api.html.css;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 单个页面节点的 CSS 身份。结构变化后需要重新匹配，执行器栈和版本戳由节点独立持有。 */
public interface CssIdentity {
    /** 直接父身份，无父节点时返回 null。 */
    CssIdentity parent();

    /** 同作用域直接子身份的有序快照，包含文本节点。兄弟匹配按对象身份定位并跳过文本。 */
    List<CssIdentity> children();

    /** 元素标签，文本和虚拟容器使用空字符串。 */
    String tag();

    /** 未设置时返回空字符串。 */
    String id();

    Set<String> classes();

    /** 按优先级从低到高装载的只读快照。 */
    List<CssExecutor> executors();

    /** 合并已装载声明的只读快照，后装载的同名属性覆盖先前值。 */
    Map<String, String> declarations();

    /** 稳定的只读视图。标签、ID、类或生效声明实际变化后更新，结构变化本身不影响此戳。 */
    Stamp stamp();

    /** 匹配单个选择器片段，文本和虚拟容器始终返回 false。 */
    boolean matches(String condition);

    /** 向当前身份装载一个已筛选的声明块。 */
    void pushExecutor(CssExecutor executor);

    /** 清空当前身份的执行器，保留树结构和节点特征。 */
    void clearExecutors();
}
