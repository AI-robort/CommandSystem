package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.sub_system.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail;

import java.util.List;
import java.util.Set;

/**
 * ParsedFile —— 一个 HTML 文件分词后的模块包：只分模块，不建节点。
 *
 * <p>解析只做两件事：jsoup 划分整份源码，扫描顶层并只认
 * {@code <import>} / {@code <style>}（兼容 {@code <css>}）/ {@code <lua>} /
 * {@code <parameters>} / {@code <template>} 五个模块；
 * 扫描到的内容按模块交出，互不共享 DOM。
 *
 * <p>{@code template} 是已解析的元素树，交给编译器做区域划分与节点树构建；
 * {@code style} 与 {@code lua} 视作普通文本节点，对应模块直接取字符串；
 * {@code imports} 整体交回上层，由文件网解析引用。
 */
public interface ParsedFile {

    /** 源文件路径，不为 null。 */
    String path();

    /** import、CSS、Lua、parameters、template 各自的完整内容特征，只读且不创建运行期实例。 */
    FileFeatures features();

    /**
     * 顶层 {@code <parameters>} 声明的可绑定业务字段名，只读、无 null，保留 Lua 大小写。
     * 未声明或声明为空时返回空集合，表示不向 HTML 调用方开放业务参数。
     * 声明只列字段名，不执行 Lua，也不定义或复制默认值；字段仍须在 Lua 顶层声明为业务数据。
     * 参数名单不包含 local、函数、导入别名或运行时能力。
     */
    default Set<String> parameterKeys() { return Set.of(); }

    /** {@code <import>} 顶层元素；未声明时返回 null。 */
    ElementData imports();

    /**
     * 按文档顺序合并全部顶层导入，未声明时返回空列表。
     * 声明中的相对路径对应 {@link ImportWebNode.Snapshot#children()} 的键。
     * 仅 {@link HtmlImport.Kind#LUA} 项进入 {@link LuaFileDetail.Source#imports()}。
     */
    List<HtmlImport> importDeclarations();

    /** {@code <style>} 的原始文本；未声明时返回空串，不为 null。 */
    String styleSource();

    /** {@code <lua>} 的原始文本；未声明时返回空串，不为 null。 */
    String luaSource();

    /** {@code <template>} 根元素，不为 null。 */
    ElementData template();
}
