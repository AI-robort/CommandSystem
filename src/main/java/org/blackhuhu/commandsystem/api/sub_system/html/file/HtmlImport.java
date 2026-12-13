package org.blackhuhu.commandsystem.api.sub_system.html.file;

/**
 * 顶层导入声明。支持逐行的 {@code "details.html" as details} 和旧式
 * {@code <import path="details.html" name="details"/>}，旧式别名也可写作 {@code as}。
 * 模板内用于内容投影的 import 元素保留在模板树中。
 *
 * <p>同一文件内拒绝重复路径和同名别名。HTML 别名按标签名忽略大小写，
 * Lua 别名按标识符区分大小写。逐行声明中 HTML 和 Lua 必须给出别名，CSS 只写路径。
 *
 * @param path 声明中的相对路径，解析时不展开，交给文件网相对当前文件解析
 * @param alias 声明的别名，无别名时为空串。旧式 HTML 导入允许只提供路径
 * @param kind 按文件后缀识别的依赖类型
 */
public record HtmlImport(String path, String alias, Kind kind) {
    /** 只有 LUA 项参与代码页依赖绑定。 */
    public enum Kind { LUA, CSS, HTML }
}
