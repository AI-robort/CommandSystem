package org.blackhuhu.commandsystem.api.sub_system.html.tree.resource;

/**
 * Shutdownable —— 可关闭接口：关闭方法放进类里面——各执行器 / 管理器
 * 实现本接口自带 {@link #shutdown}，经 {@link ShutdownManager} 登记，
 * 关闭期由管理器统一调用（个体不自己找关闭时机）。
 */
public interface Shutdownable {

    /**
     * 关闭本实例：释放监听、缓存、常驻数据（实现须幂等——重复关闭
     * 无副作用）。
     *
     * @param context 关闭上下文（原因等信息）
     */
    void shutdown(ShutdownContext context);
}
