package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.List;

/**
 * 客户端界面模块。每个渲染层按自己的键和类级版本独立登记，可用于多个界面。
 * 自动注册仅在逻辑客户端装配渲染工厂，专用服务端无需加载客户端类型。
 */
public interface GuiRegistry extends Module {
    /**
     * 在客户端渲染线程创建独立界面。列表决定层的选择，胜出实现的 order 从小到大决定绘制顺序，
     * 同序号按注册键排序。各层共用本次界面的身份及绑定该身份的指令入口。
     *
     * @param layerKeys 所需渲染层的注册键列表
     * @param data 本次界面的业务数据
     * @return 新建的 GuiVM，调用方在界面结束时关闭它
     * @throws IllegalArgumentException 列表包含未注册或重复的层键
     * @throws IllegalStateException 构造失败，已创建的层由工厂清理
     */
    GuiVM create(List<String> layerKeys, DataObject data);
}
