package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.gui_vm.config.GuiSource;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 旧版由 Screen 直接提供 HTML 路径的入口。
 * @deprecated 新界面通过 {@link org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry.Configured}
 *             按入口键装配。后端构建不读取这些字段。
 */
@Deprecated
@FunctionalInterface
public interface ScreenPageSource extends GuiSource {
    /**
     * 带文件数据库前缀的完整 HTML 入口键，例如 {@code CustomGuiSetting:main.html}。
     * 宿主直接交给文件网，不追加目录或默认前缀。只有页面内的 import 可以使用相对路径。
     * 此方法在客户端启动时取值，返回的路径必须稳定，并可在创建世界和屏幕之前取得。
     */
    @Override String entryPath();

    /**
     * 仅保留原有 Screen 字段声明以便分阶段迁移。
     * @deprecated 后端只查询总配置中需要的入口。
     */
    @Deprecated
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    @interface Register {}
}
