package org.blackhuhu.commandsystem.api.gui_vm;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 在客户端注册一个 {@link RenderLayer.Factory} 实现。每层使用自己的
 * {@link org.blackhuhu.commandsystem.api.util.version.Version}，不预设界面组合。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterRenderLayer {
    /** 外部创建 GuiVM 时使用的渲染层键。 */
    String key();

    /** 绘制顺序，数值小的层先绘制。 */
    int order();
}
