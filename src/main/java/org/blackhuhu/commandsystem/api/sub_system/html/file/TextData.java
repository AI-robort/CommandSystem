package org.blackhuhu.commandsystem.api.sub_system.html.file;

/**
 * TextData —— 文本节点（混排序列中的文本单元）：与
 * {@link ElementData 元素}同级混排在 children 里（富文本：一段话中
 * 嵌元素 / 加粗片段 / 图标，交错顺序即列表序）。纯数据无行为。
 *
 * <p><b>全链路位置</b>：文件解析产出（模板的混排子级）→
 * 树构建时编译为 <b>text RenderNode</b>（"text" 注册为普通组件标签、
 * 零特判——与元素节点同权入住 children、参与 z 序与 diff）；相邻静态
 * 文本节点构建期可合并（Vue adjacent merge 同款，减少节点数）。
 */
public interface TextData extends ContentNode {

    /** 文本内容。 */
    String text();
}
