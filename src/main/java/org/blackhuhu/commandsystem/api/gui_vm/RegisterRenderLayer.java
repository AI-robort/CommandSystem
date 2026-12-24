package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标在客户端的 {@link RenderLayer.Factory} 实现类上，与类上直接声明的 {@link Version} 配合选版。
 * 每个层键登记胜出工厂的 {@link RenderLayer.Factory#create} 方法。登记时不创建界面或渲染层。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterRenderLayer {
    /** 界面选择渲染层时使用的非空白注册键。 */
    String key();

    /** 数值越小越靠下，越早绘制。相同时沿用创建界面时传入的层顺序。 */
    int order();
}
