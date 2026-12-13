package org.blackhuhu.commandsystem.api.sub_system.html.css;

import java.util.List;

/**
 * CssParser —— CSS 文本解析器：源码 → 规则列表。
 *
 * <p>只解析、不发布：调用方（CSS 文件节点）在装载的准备阶段调用本方法，
 * 成功后在发布阶段把规则整批写进目标容器并推进戳；解析失败抛异常，
 * 旧产物保持不变。本接口不执行匹配、不建样式引擎、不产出 RenderPass。
 *
 * <p>实现必须无状态，可跨文件复用。
 */
public interface CssParser {

    /**
     * 解析完整 CSS 文本。
     *
     * @param source 完整 CSS 文本，不为 null
     * @return 按文件声明顺序排列的规则，不为 null
     * @throws IllegalArgumentException 语法无法解析
     */
    List<CssRule> parse(String source);
}
