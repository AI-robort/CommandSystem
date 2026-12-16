package org.blackhuhu.commandsystem.api.database.command_system.build_config;

import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 用 {@link Version} 和本注解声明 Build 模块键的适用端、准入要求和依赖授权。
 * 仅用于入口元数据。后端是否参与构建取决于 {@link org.blackhuhu.commandsystem.api.backend.BuildModule}，
 * 登记本声明不构造处理类，也不把指定模块键自动传给后端。
 * 按逻辑端、模块键选版。注册桥只从胜出声明取得 {@link Build.Registration}，
 * 独立服务端保留两端元数据，不装配客户端业务类。
 *
 * <p>例如 {@code @RegisterBuild(key = "gui", side = Side.CLIENT, required = true,
 * requiredEntry = "drone", suffix = "json", imports = true)}。入口在包内的实际位置由包作者决定。
 * 此注解独立于文件读取方法，注册类不需要声明目录、文件模板或第二份选包规则。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterBuild {
    /** 对应 build.json 分区内的原始模块键。非空白，区分大小写，不能是路径。 */
    String key();

    /**
     * 声明入口键支持的逻辑端。CLIENT 对应 {@link Build#CLIENT_BUILD}，SERVER 对应
     * {@link Build#SERVER_BUILD}。COMMON 在两端独立选版，各端只处理自己的入口。
     * {@link Build#COMMON_BUILD} 需要两端均有适用的胜出声明，入口须同时满足两端约束。
     * 注册同名模块不自动公开任何文件，分区不能扩大注册权限。
     */
    Side side();

    /** 当前端的控制包是否必须提供指定入口。该约束不用于本地项目。 */
    boolean required() default false;

    /** 仅在 required 为 true 时生效。核对本端有效入口表，其他同模块入口不能代替这个键。 */
    String requiredEntry() default "main";

    /** 入口的文件后缀，不含点号，忽略大小写。空串表示不限后缀。不会用于拼接文件名。 */
    String suffix() default "";

    /**
     * 仅用于服务端核对包内分发范围。默认只允许入口自身，普通 JSON 的同名字段不产生依赖。
     * 为 true 时允许按受信任的导入语法核验可达依赖，仍须逐跳授权。公共项需两端均允许展开。
     * 此值不触发读取、构图或烘焙。实际使用文件网由后端决定。
     */
    boolean imports() default false;
}
