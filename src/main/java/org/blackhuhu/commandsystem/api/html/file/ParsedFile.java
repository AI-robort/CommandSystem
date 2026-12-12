package org.blackhuhu.commandsystem.api.html.file;

import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;

import java.util.List;
import java.util.Set;

/**
 * 一个 HTML 文件的解析结果。所有字段、集合元素和节点均非空引用，集合只读。
 * 同一路径的多个界面可共享整份快照。后续重载不改变已交付的内容。
 */
public interface ParsedFile {
    /** 传入 {@link HtmlParser#parse} 的文件路径。 */
    String path();

    /** 五个模块分别计算内容特征，允许仅样式变化时复用模板。 */
    FileFeatures features();

    /**
     * 按源码顺序合并所有顶层导入，未声明时为空列表。
     * {@link WebNodeFactory.WithImports#imports} 按此顺序交付各项的相对路径，
     * 实际依赖节点由 {@link ImportWebNode.Snapshot#children()} 按同一相对路径提供。
     * 装载内联脚本时，只有 {@link HtmlImport.Kind#LUA} 项可进入 {@link LuaFileDetail#imports()}。
     */
    List<HtmlImport> importDeclarations();

    /**
     * 可由父页面绑定的 Lua 业务字段名。保留大小写，未声明时为空集。
     * 仅接受空白分隔的标识符，拒绝保留名、重复及仅大小写不同的名称。
     * 解析期间不求值，是否为当前代码页声明的业务字段由装载阶段核实。
     */
    Set<String> parameterKeys();

    /** 本文件的样式原文，缺省为空串。外部 CSS 各自保留来源和声明顺序。 */
    String styleSource();

    /** 本文件的 Lua 原文，缺省为空串。此处尚未注入事件函数。 */
    String luaSource();

    /** 包含 {@code template} 根标签的完整模板。 */
    ElementData template();
}
