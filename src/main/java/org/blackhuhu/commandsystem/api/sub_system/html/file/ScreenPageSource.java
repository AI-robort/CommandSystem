package org.blackhuhu.commandsystem.api.sub_system.html.file;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 屏幕声明的 HTML 入口，供客户端缓存注册、异步预热和打开页面共用。 */
@FunctionalInterface
public interface ScreenPageSource {
    /**
     * 带文件数据库前缀的完整 HTML 入口键，例如 {@code CustomGuiSetting:main.html}。
     * 宿主直接交给文件网，不追加目录或默认前缀。只有页面内的 import 可以使用相对路径。
     * 此方法在客户端启动时取值，返回的路径必须稳定，并可在创建世界和屏幕之前取得。
     */
    String entryPath();

    /**
     * 客户端在资源缓存启动前扫描各模组的 {@code public static final ScreenPageSource} 字段。
     * 同一屏幕可以声明多个入口，同一路径只缓存一份。页面的 import 由文件网解析。
     * 预热和按需打开页面应读取同一个入口声明。
     *
     * <pre>{@code
     * @ScreenPageSource.Register
     * public static final ScreenPageSource PAGE = () -> "CustomGuiSetting:main.html";
     * }</pre>
     */
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    @interface Register {}
}
