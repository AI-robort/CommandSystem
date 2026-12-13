package org.blackhuhu.commandsystem.api.sub_system.html.error;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;

/**
 * ErrorContext —— 错误处理上下文（<b>数据 + 钩子</b>）：分发器在错误
 * 发生点构造，传给 {@link ErrorHandler#handle}——处理器的一切输入
 * （数据读取方法）与一切输出通道（钩子动作方法）都在本对象，处理器
 * 实现自身零状态、不经其他通道行事。
 *
 * <p>钩子与 {@link RegisterErrorHandler} 的 strategy 词表对应：
 * report（报告）/ reload（重载恢复）/ retry（重试）/ fallback（回退
 * 默认值）；abort 方向不设钩子——由 handle 返回 false 表达。
 *
 * <p><b>全链路位置</b>：错误发生点（编译装载失败 / lua 调用异常 /
 * 渲染出错等）→ 分发器按错误码查处理器表 → 构造本上下文（含 retry
 * 所需的出错操作引用）→ handle → 处理器读数据判况、按方向调钩子。
 * 处理器未注册的错误码落默认处理器（报告 + 继续）。
 */
public interface ErrorContext {

    // ==================== 数据（读取方法） ====================

    /** 错误码（"域.名称"，注册时的 key）。 */
    String key();

    /** 抛出的异常（判定与信息来源）。 */
    Throwable error();

    /** 出错关联的渲染树节点（非节点错误为 null）。 */
    RenderNode node();

    /** 附加数据（list 条目、原值、来源信息等；无则 null）。 */
    Object cargo();

    // ==================== 钩子（动作方法） ====================

    /** 报告（reporter 方向）：消息送报告通道（log / UI 提示），运行继续。 */
    void report(String message);

    /** 触发重载（reload 方向）：重载出错数据的来源（对应文件 / 页面）。 */
    void reload();

    /** 请求重试（retry 方向）：分发器重新执行出错操作。 */
    void retry();

    /** 回退默认值（fallback 方向）：以给定值替代出错结果。 */
    void fallback(Object value);
}
