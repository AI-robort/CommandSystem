package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 为数据库 cache 子注册表声明一组相同方向的缓存类型。注册类直接标注 {@link Version}，
 * 来源模组从扫描元数据取得。类中各声明一个 {@link From} 和 {@link To} 方法。
 * 每个方法可登记多个类型，参数分别为 {@link ResourceCacheRegistry.Sender} 和
 * {@link ResourceCacheRegistry.Receiver}，签名均为 public static void。
 *
 * <p>注册桥对类级注解选版，再从该类字节码读取两端方法的描述符和注解。
 * 只在对应逻辑端绑定和调用方法。同端方向依次登记两者，内置服务端与客户端分别装配。
 * 跨端声明的公共类和方法签名必须能在独立服加载，客户端专用类只在客户端方法体内引用。
 * 注册函数不读文件，不持有具体运行时的句柄。重载、切号和重连均不重新注册。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterResourceCaches {
    /** 非空白的注册组键，按组键和收发方向选择实现版本，独立于组内成品格式版本。 */
    String key();

    /** 在产生缓存的端登记入口匹配规则和烘焙器。 */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface From {
        /** 源逻辑端，限 CLIENT 或 SERVER。 */
        Side value();

        /** 关闭后仅启动时复核文件任务。本次运行期间重连复用已确认的版本。 */
        boolean watchChanges() default true;
    }

    /** 在使用缓存的端登记读取器。同端缓存可将两端都指定为 SERVER 或都指定为 CLIENT。 */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface To {
        /** 目标逻辑端，限 CLIENT 或 SERVER。 */
        Side value();
    }
}
