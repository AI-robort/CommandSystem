package org.blackhuhu.commandsystem.api.database.file_web.detail_file;

import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;

import java.util.Map;

/**
 * 同一物理 Lua 文件可供所有账号共享的不可变源码快照。代码页、闭包和 Ref 由各自的运行时持有。
 * 通过 {@link ImportWebNode.Snapshot#children()} 里的同名路径取得实际依赖节点。
 */
public interface LuaFileDetail {
    /** UTF-8 解码后的 Lua 源码。文件头 BOM 和 import 行用空格替换，保留原始换行和位置。 */
    String source();

    /** 原始相对路径到 Lua 别名的只读映射，按声明顺序排列，无依赖时为空。 */
    Map<String, String> imports();
}
