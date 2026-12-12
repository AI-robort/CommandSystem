package org.blackhuhu.commandsystem.api.html.file;

import java.util.List;
import java.util.Map;

/**
 * 模板元素的不可变语法快照。保存分域属性、事件声明和绑定表达式的原文，
 * 编译时再按客户端选定的组件和分域规则识别边界。文件快照不持有执行器或监听。
 */
public non-sealed interface ElementData extends ContentNode {
    /** 小写标签名，包括原有的 slot、import 以及导入的组件别名。 */
    String tag();

    /** 属性名统一小写，值保留大小写。行内样式来自 style 属性。 */
    Map<String, String> attrs();

    /** 元素与文本共用的有序只读列表。保留行内空格，忽略注释与纯换行缩进。 */
    List<ContentNode> children();
}
