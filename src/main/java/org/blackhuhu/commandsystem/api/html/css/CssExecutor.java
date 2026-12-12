package org.blackhuhu.commandsystem.api.html.css;

import java.util.Map;

/** 一个可复用的 CSS 声明块。动态值留给当前页面求值。 */
@FunctionalInterface
public interface CssExecutor {
    /** 只读属性表，属性名统一小写，值保留大小写，同名属性以后一次有效声明为准。 */
    Map<String, String> declarations();
}
