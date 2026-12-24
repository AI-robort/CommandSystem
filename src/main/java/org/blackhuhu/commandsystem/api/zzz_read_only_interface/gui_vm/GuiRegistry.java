package org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm;

import org.blackhuhu.commandsystem.api.gui_vm.GuiCreator;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;

/**
 * 逻辑客户端的渲染层工厂注册表，也是创建 {@link GuiVM} 的统一入口。
 * 每次客户端运行期间只持有一份注册表，调用方统一通过实现类的静态 {@code getInstance()} 取得它。
 *
 * <p>调用继承的 {@link GuiCreator#create} 时，从本表选择对应的工厂。
 * 同一层键的工厂可复用，每次创建的界面及其渲染层实例相互独立。
 */
public interface GuiRegistry extends GuiCreator {
    /**
     * 登记渲染层工厂类。自动注册时使用同一胜出类的注册键、顺序和工厂类型。
     * 登记阶段只保存声明，首次创建包含该层的界面时才构造工厂。
     *
     * @param key 渲染层注册键，对应 {@link RegisterRenderLayer#key()}
     * @param order 构造和绘制顺序，对应 {@link RegisterRenderLayer#order()}
     * @param factoryClass 实现 {@link RenderLayer.Factory} 且具有可访问无参构造器的具体类
     * @throws IllegalArgumentException 层键为空白、已登记或工厂类不可构造
     */
    void registerFactory(String key, int order, Class<? extends RenderLayer.Factory> factoryClass);
}
