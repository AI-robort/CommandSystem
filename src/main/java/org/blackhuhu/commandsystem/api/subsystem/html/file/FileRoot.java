package org.blackhuhu.commandsystem.api.subsystem.html.file;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFile;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;

import java.util.List;
import java.util.Map;

/**
 * 一份 HTML 文件在当前文件网版本中的只读声明。一个文件可以有多个顶层节点。
 * 同一文件被多处引用时可复用其声明，每次实际展开的区域和交互状态由页面分别保存。
 * 热更新发布新版本后，已取得的旧根及其节点仍描述原来的文件版本。
 * 根本身就是文件网的 HTML 节点，依赖、别名与访问权限均沿用本次文件网。
 */
public interface FileRoot extends LuaFile {
    /**
     * {@return 该文件在所属文件网中的逻辑路径}
     * 与 {@link FileWebImport#path()} 使用相同的相对路径规则，不能单凭此路径跨入口识别文件。
     */
    String getPath();

    /** {@return 本文件的只读顶层节点列表，按声明顺序排列} 空模板返回空列表。 */
    List<FileNode> getRoots();

    /** {@return 按声明顺序排列的内联和外部样式，列表只读} */
    List<Style> getStyles();

    /** {@return 按声明顺序排列的页面脚本和外部 Lua 导入} 只提供源码，不创建脚本实例。 */
    List<Script> getScripts();

    /**
     * 一份静态 CSS 输入。
     * @param origin 内联样式指向当前 HTML 根，外部样式指向对应 CSS 文件节点
     * @param source 样式原文
     * @param imports 该样式直接引用的 CSS 文件，按声明顺序排列
     */
    record Style(FileWebImport origin, String source, List<FileWebImport> imports) {}

    /**
     * 一份静态 Lua 输入。
     * @param origin 内联脚本指向当前 HTML 根，外部脚本指向对应 Lua 文件节点
     * @param alias 外部导入使用的别名，未指定时为空串
     * @param source 去掉导入语句并保留行号的脚本源码
     * @param imports 本段脚本直接声明的别名到文件网节点的只读映射
     */
    record Script(FileWebImport origin, String alias, String source, Map<String, FileWebImport> imports) {}
}
