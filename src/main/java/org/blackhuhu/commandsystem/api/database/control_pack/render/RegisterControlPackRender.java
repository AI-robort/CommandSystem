package org.blackhuhu.commandsystem.api.database.control_pack.render;

import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 为需要跨端分发的静态外观登记生成器或读取器。实现类须直接声明 {@link Version}，
 * 并有可访问的无参构造器。普通业务数据无需此声明。
 *
 * <p>例如建筑外观的生成器与读取器都声明 {@code type = "building.shell", formatVersion = 1}，
 * 分别指定 SERVER 和 CLIENT。服务端按类型选出一个当前生成器，客户端按完整
 * {@link ControlPackRenderBaker.Format} 选出读取器，可同时支持多个格式版本。
 * 注册桥只将本端胜出类登记到 {@link ControlPackRegistry}，专用服务端不加载客户端读取器。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterControlPackRender {
    /** 区分大小写的非空白资源类型。同名业务内容与渲染资源分别选版。 */
    String type();

    /** 正整数成品格式版本。升级 Java 实现版本不会自动改变此值。 */
    int formatVersion();

    /**
     * SERVER 类实现 {@link ControlPackRenderBaker}，CLIENT 类实现
     * {@link ControlPackRenderBaker.Reader}。两端职责不同，声明 COMMON 无效。
     */
    Side side();
}
