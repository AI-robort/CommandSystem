package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;

import java.util.Map;

/**
 * 文件网中可以作为 Lua 代码页的节点。同一文件可同时提供模板、样式等其他视图。
 * 读取声明不会创建实例或执行脚本，访问权限和版本沿用所属文件网。
 */
public interface LuaFile extends FileWebImport {
    /**
     * {@return 交给 Lua 编译器的内存源码}
     * 已去掉导入指令。HTML 包含本文件的脚本及其嵌入函数，磁盘原文保持不变。
     */
    String getLuaSource();

    /**
     * {@return 当前代码页的直接导入别名到同版脚本节点的只读映射}
     * 不包含样式依赖和仅用于模板展开的 HTML 子页面。访问不会递归展开依赖。
     */
    Map<String, LuaFile> getLuaImports();
}
