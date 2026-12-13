package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;

/**
 * HtmlParser —— 文件分词器：源码 → 模块包。
 *
 * <p>只做 jsoup 划分与顶层扫描，读取组件分域元数据并绑定已注册的分域属性工厂：
 * 不建运行期节点、不创建组件、不编译样式或代码页。仅接受 import / style / lua /
 * parameters / template 顶层模块；parameters 为可绑定字段白名单，不是 Lua 代码。
 *
 * <p>实现必须无状态，可跨文件复用；解析失败不产出半成品。
 */
public interface HtmlParser {

    /**
     * 分词一份完整源码。
     *
     * @param registry 所属客户端已冻结的 HTML 注册表，与本次编译共用
     * @param path   源文件路径（模板键的一部分），不为 null
     * @param source 完整源码，不为 null
     * @return 模块包，不为 null
     */
    ParsedFile parse(HtmlRegister registry, String path, String source);
}
