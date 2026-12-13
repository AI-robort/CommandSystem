package org.blackhuhu.commandsystem.api.sub_system.html.tree.resource;

/**
 * ShutdownContext —— 关闭上下文：关闭动作执行时的一次性信息载体
 * （被关闭类 + 关闭原因；数据面随关闭语义细化增补）。<b>类由管理器
 * 填入</b>——关闭时当前实例的 {@code getClass()} 随上下文传入。
 */
public interface ShutdownContext {

    /** 当前被关闭实例的类（管理器关闭时填入——扫描 {@link ShutdownPath} 与类型判定用）。 */
    Class<?> type();

    /** 关闭原因（如 "game" 游戏关闭 / "world" 退出世界 / "manual" 手动）。 */
    String reason();
}
