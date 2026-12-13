package org.blackhuhu.commandsystem.api.sub_system.html.error;

/**
 * ErrorHandler —— 运行时错误处理器接口（与 {@link RegisterErrorHandler}
 * 注解配对）：实现本接口即声明自己是该错误码的处理器。
 *
 * <p>契约（与组件 / CSS / Lua 三接口同款）：
 * <ul>
 *   <li><b>懒注册</b>：注册期不实例化，首次抛出对应错误码才实际创建；</li>
 *   <li><b>单实例执行器</b>：一错误码一实例，跨调用复用；实现<b>必须无
 *       状态</b>——上下文全部由 {@link ErrorContext} 携带（数据读它、
 *       动作走它的钩子），不在实现内留存；</li>
 *   <li><b>边界</b>：只处理<b>点状运行时错误</b>（一次调用 / 一条声明 /
 *       一帧渲染出错）；装载事务级失败（整页解析失败保留上次状态等）
 *       不归处理器管。</li>
 * </ul>
 */
public interface ErrorHandler {

    /**
     * 处理一次运行时错误。
     *
     * @param context 错误上下文（数据 + 钩子——report / reload / retry /
     *                fallback 动作经钩子执行）
     * @return true = 已处理，运行继续；false = 无法处理，中止当前操作
     *         （abort 方向）
     */
    boolean handle(ErrorContext context);
}
