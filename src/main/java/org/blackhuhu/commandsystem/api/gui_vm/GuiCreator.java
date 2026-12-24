package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;

import java.util.List;

/** 按渲染层注册键组装客户端界面。相同的参数也可以创建多个彼此独立的界面。 */
@FunctionalInterface
public interface GuiCreator {
    /**
     * 在客户端渲染线程校验完整的层键列表，再为本次界面依次调用选中的 {@link RenderLayer.Factory}。
     * 构造和绘制均按 {@link RegisterRenderLayer#order()} 升序，同序号保持传入顺序。
     * 所有层创建成功后才返回界面。
     *
     * @param layerKeys 本次界面需要的渲染层键
     * @param data 交给本次界面各层工厂的初始化数据
     * @return 新的界面及其独立的渲染层实例
     * @throws IllegalArgumentException 层键为空白、重复或未注册
     * @throws IllegalStateException 调用线程错误、工厂创建失败或返回空层
     */
    GuiVM create(List<String> layerKeys, DataObject data);
}
