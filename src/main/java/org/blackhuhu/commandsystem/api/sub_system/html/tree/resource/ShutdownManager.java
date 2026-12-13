package org.blackhuhu.commandsystem.api.sub_system.html.tree.resource;

/**
 * ShutdownManager —— 统一关闭管理器（销毁态）：已注册可关闭实例的
 * 登记与关闭入口——<b>在一个类里面全部调用</b>关闭方法（全量），或按
 * key <b>定向</b>关闭特定实例。实现类在包外。
 *
 * <p><b>关闭路径不经注册传入</b>：register 只登记 key + 实例；
 * {@link #shutdownAll} 执行时<b>直接扫描实例类上的 {@link ShutdownPath}
 * 注解</b>确定关闭路径——按路径字符串自然序执行（同值按注册序，未标注
 * 解的排在已标注之后），关闭时被关实例的类经 {@link ShutdownContext}
 * 传入。
 */
public interface ShutdownManager {

    /**
     * 注册可关闭实例（key 唯一；同 key 重复注册以后设覆盖前设）。
     * 关闭路径不在此传——由类上的 {@link ShutdownPath} 注解声明。
     *
     * @param key    注册键（如 "fileWeb:pages/main.html" / "guiVm:gui-3"）
     * @param target 可关闭实例
     */
    void register(String key, Shutdownable target);

    /**
     * 全量关闭：扫描各实例类上的 {@link ShutdownPath} 按路径序调用
     * 全部 {@link Shutdownable#shutdown}（关闭后登记表清空；各实例的
     * 关闭实现须幂等）。
     *
     * @param context 关闭上下文
     */
    void shutdownAll(ShutdownContext context);

    /**
     * 定向关闭：只调用指定 key 实例的关闭方法（其余不动）。
     *
     * @param key     注册键
     * @param context 关闭上下文
     */
    void shutdown(String key, ShutdownContext context);
}
