package org.blackhuhu.commandsystem.api.sub_system.html.tree.page;

/**
 * HTML 页面内部的操作接口，不导出为 Lua 函数。页面指令处理器从注入的
 * {@link org.blackhuhu.commandsystem.api.gui_vm.RenderContext} 核实来源和目标层，
 * 再选取该界面所属的页面执行操作。
 */
public interface PageVm {

    /** 文本原地更新（id 未命中 / 非 text 节点抛 IllegalStateException）。 */
    void setText(String id, String text);

    /** 图源原地更新（id 未命中 / 非 img 节点抛 IllegalStateException）。 */
    void setSource(String id, String source);

    /** 样式声明执行（id 未命中抛 IllegalStateException；@ 值经绑定解析）。 */
    void setStyle(String id, String prop, String value);

    /** 结构替换（id 未命中 / 片段非法抛 IllegalStateException）。 */
    void replace(String id, String xml);

    /** 打开弹窗（id 空 / 片段非法 / 页面未就绪抛错；同 id 重开 = 替换）。 */
    void openPopup(String id, String xml);

    /** 关闭弹窗（id 未命中抛 IllegalStateException）。 */
    void closePopup(String id);
}
