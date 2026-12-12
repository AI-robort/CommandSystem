package org.blackhuhu.commandsystem.api.database.control_pack;

import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 在 {@link ControlPackBaker} 实现类上声明一种控制包内容。类须有可访问的无参构造器，
 * 并直接声明 {@link Version}。例如在科技树烘焙类上标注
 * {@code @Version("1.0.0") @RegisterControlPackMethod(key = "tech_tree", side = Side.SERVER)}，
 * 即可在服务端通过 {@link ControlPackData#READ} 读取 {@code {"key":"tech_tree"}}。
 *
 * <p>注册桥按逻辑端和内容键选版，向 {@link ControlPackRegistry#registerMethod} 登记胜出类。
 * 一次声明适用于该端所有控制包，包内入口和文件格式由烘焙类解释。
 * 增加内容无需新增数据库模块、读取键或网络消息。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterControlPackMethod {
    /** 区分大小写的非空白内容键。独立于账号选定的包键、路径和渲染资源类型。 */
    String key();

    /** COMMON 在两端分别烘焙本地输入。只在服务端使用的规则可指定 SERVER。 */
    Side side() default Side.COMMON;
}
