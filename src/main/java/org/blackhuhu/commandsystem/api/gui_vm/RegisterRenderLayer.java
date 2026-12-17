package org.blackhuhu.commandsystem.api.gui_vm;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明仅在客户端装配的 {@link RenderLayer.Factory} 实现。工厂类须有可访问的无参构造器，
 * 并直接声明 {@link org.blackhuhu.commandsystem.api.util.version.Version}。
 * 注册桥按层键独立选择版本，通过 {@link GuiRegistry#registerRenderLayer} 登记胜出工厂及其
 * {@link #order()}。界面组合和同名的 {@link RegisterGuiModule} 不参与该层的版本选择。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterRenderLayer {
    /** 供 {@link GuiRegistry#create} 选择的非空白渲染层键。 */
    String key();

    /** 数值小的层先构造、先绘制。值相同时按本次 {@link GuiRegistry#create} 传入的顺序排列。 */
    int order();
}
