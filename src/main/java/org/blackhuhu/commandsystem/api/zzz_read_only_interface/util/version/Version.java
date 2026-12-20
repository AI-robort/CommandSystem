package org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自动注册的上级类必须直接声明自己的实现版本，按 FML 的 Maven 版本规则比较。
 * 未声明、空串或仅含空白时跳过整个类，不能继承父类版本或借用模组版本。
 * 下属方法随所属类生效，既不要求此注解，也不单独参与版本比较。
 * 与编解码器的数据格式版本、API 引入版本相互独立。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Version {
    String value();
}
