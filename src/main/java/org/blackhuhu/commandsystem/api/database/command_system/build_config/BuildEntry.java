package org.blackhuhu.commandsystem.api.database.command_system.build_config;

import org.blackhuhu.commandsystem.api.DataObject;

/**
 * {@link Build#read(String, String)} 返回的一条入口声明。后端决定如何读取文件、是否使用文件网。
 * 本对象不持有文件、订阅、缓存或运行实例。文件键本身不能代替当前绑定的访问授权。
 *
 * @param path 完整的规范文件键。项目入口保留已登记的来源，包内相对路径补上 controlPack: 前缀
 * @param params 对应入口的只读读取参数，保留原始字段名、嵌套结构和顺序。
 *               字符串简写或省略 params 时为空对象。参数由后端解释，不决定执行端、权限或依赖
 */
public record BuildEntry(String path, DataObject params) {}
