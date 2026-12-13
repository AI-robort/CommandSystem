package org.blackhuhu.commandsystem.api.sub_system.html.menu;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;

/**
 * 一个 GuiVM 的唯一 HTML 顶层框。弹窗优先接收键鼠输入，鼠标命中使用实际布局。
 * 点在框外时取消当前弹窗，同一次点击可继续交给主页面以打开另一个弹窗。
 */
public interface PopupLayer {
    /** 返回当前是否有活动弹窗。 */
    boolean isOpen();

    /**
     * 来源节点在本 GuiVM 的 Lua 线程提交请求。source 和 component 是打开时的实际实例。
     * 宿主装载外部 HTML 的代码页、CSS、主模板及本次独立的 LuaRef，
     * 在首次布局前将数据写入目标文件的公开参数。成功打开会替换旧弹窗。
     * 打开失败须释放候选页面并向调用方报告错误，保留先前可用的弹窗。
     */
    Session open(RenderNode source, PopupComponent component, Request request);

    /** 在页面的 Lua 更新阶段处理弹窗文件重载、数据更新与布局，将弹窗限制在宿主视口内。 */
    void update(RenderArea viewport);

    /** 客户端 GUI 线程在主 HTML 和物品提示之后绘制已经准备好的弹窗。 */
    void render(RenderFrame frame);

    /** 取消活动弹窗并释放其页面和输入状态。无活动弹窗时可重复调用。 */
    void dismiss();

    /**
     * pagePath 是节点按声明文件的 import 别名解析出的包内 HTML 路径。
     * x、y 是顶层框在 GuiVM 坐标系中的锚点。纯别名使用三参数构造，宿主将目标文件的
     * parameterKeys 交给组件，在首次布局前从本次点击快照装入所有同名字段。
     * {@code 别名::字段名} 使用五参数构造：parameter 是目标文件公开的字段，data 是整份快照。
     */
    record Request(String pagePath, String parameter, double x, double y, ValueContainer data) {
        public Request(String pagePath, double x, double y) { this(pagePath, null, x, y, null); }
        /** 组件提交显式具名字段，宿主按目标页面 parameters 注入。 */
        public Request(String pagePath, double x, double y, ValueContainer fields) { this(pagePath, null, x, y, fields); }
    }

    /** 一次打开独有的结果入口，绑定给这次弹窗页面。关闭、替换或来源实例失效后调用均无效。 */
    interface Session {
        /** 关闭本次弹窗，将值提交给仍有效的来源实例。先结束会话，再通知，最多一次。 */
        void submit(ValueContainer value);

        /** 关闭本次弹窗并丢弃结果；取消下拉选择时保留原选值。 */
        void dismiss();
    }
}
