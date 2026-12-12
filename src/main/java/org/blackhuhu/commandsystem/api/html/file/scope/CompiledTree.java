package org.blackhuhu.commandsystem.api.html.file.scope;

import org.blackhuhu.commandsystem.api.html.tree.NodeKey;
import java.util.List;
import java.util.Map;

/** 文件级只读模板，多个页面共享。每个作用域独立持有节点、输入状态和 Lua 数据。 */
public interface CompiledTree {
    String key();
    List<Node> nodes();

    interface Node {
        NodeKey matchKey();
        Map<String, String> data();
        List<Node> children();
        Map<String, String> events();
        /** 引用的 HTML 相对路径，普通组件返回空串。 */
        String importPath();
        /** if、for、导入、slot 的内容模板，普通节点返回 null。 */
        CompiledTree content();
    }
}
