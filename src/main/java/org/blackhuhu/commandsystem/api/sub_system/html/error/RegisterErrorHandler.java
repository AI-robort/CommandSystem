package org.blackhuhu.commandsystem.api.sub_system.html.error;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * RegisterErrorHandler —— 运行时错误处理器注册注解（注册域）。
 *
 * <p>标注在错误处理器实现类上（配合 {@link ErrorHandler} 接口），标记该类
 * 可被自动注册机制发现。<b>双 string 一眼可读</b>：key = 什么错，
 * strategy = 怎么处理。
 *
 * <p>strategy 标准词表（约定不锁死——string 不设枚举，新方向零改接口；
 * <b>词表本身也受 VersionControl 管</b>——所有注册方法无一例外，新方向
 * 词作为注册项过 canLoad）：
 * <ul>
 *   <li>{@code reporter}：只报告（log），运行继续；</li>
 *   <li>{@code reload}：重载恢复（触发对应数据/页面重载）；</li>
 *   <li>{@code retry}：重试一次出错操作；</li>
 *   <li>{@code fallback}：回退默认值/默认形态；</li>
 *   <li>{@code abort}：中止当前操作。</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterErrorHandler {

    /** 错误码（"域.名称"，如 "css.invalidValue" / "lua.callFailed"）。 */
    String key();

    /** 解决方向（标准词表见类头；自定义方向允许，但须团队内约定语义）。 */
    String strategy();

    /** 引入能力版本号（必填——所有注册必须显式版本受控）。 */
    String since();
}
