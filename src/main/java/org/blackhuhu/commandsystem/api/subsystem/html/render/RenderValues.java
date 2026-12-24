package org.blackhuhu.commandsystem.api.subsystem.html.render;

import java.util.Optional;
import java.util.Set;

/**
 * 当前节点已求值的只读参数。更新阶段已合并静态声明、CSS 状态、继承值和实例绑定。
 * 移除某项覆盖后按剩余声明重新求值，显式禁用的值仍然有效。
 * 测量、排布与绘制共用同一批结果，读取不会发起文件请求或调用 Lua。
 */
public interface RenderValues {
    /**
     * 取得已经解析的属性，例如以 {@code Integer.class} 读取已转换的颜色。
     *
     * @param <T> 参数值类型
     * @param key 属性键
     * @param type 所需 Java 类型
     * @return 不可变值或隔离副本，未设置相应属性时为空
     * @throws IllegalArgumentException 键为空白或已存在的值与指定类型不符
     */
    <T> Optional<T> get(String key, Class<T> type);

    /** {@return 当前生效的状态键，只读} 例如鼠标位于节点上时包含 {@code hover}。 */
    Set<String> getStates();
}
