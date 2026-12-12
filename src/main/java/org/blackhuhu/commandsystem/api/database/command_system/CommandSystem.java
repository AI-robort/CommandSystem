package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;

/**
 * 通过 {@link RegisterDatabase} 独立登记的本地配置文件来源。数据库初始化时已准备
 * {@code config/command_system/} 目录，内部的 {@code cache/} 由数据库专用，不允许作为普通文件读取。
 *
 * <p>{@code database.readFile("command_system:settings.json", dirty)} 将内部键
 * {@code settings.json} 和原标记交给本模块。相对路径从上述目录解析，本模块监听实际文件。
 * 内部键自身含冒号时，例如 {@code command_system:demo:main.list} 中的 {@code demo:main.list}，
 * 由本模块按资源格式解析，不会转给另一数据库模块。
 * 只访问本来源获准的文件，不得经普通路径绕过控制包的选包和授权。
 */
public interface CommandSystem extends Module, FileSource {
    /** 数据库注册键，也是本地配置文件读取键的前缀。 */
    String KEY = "command_system";
}
