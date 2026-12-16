package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileRoot;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;

/**
 * 通过 {@link RegisterDatabase} 注册在 Database 下的文件系统。每端的数据库主表在
 * {@link DatabaseRegistry#init} 时初始化它。即使没有文件来源也准备项目目录。
 * {@link Module#init} 按父到子顺序处理胜出的 {@link FileRegistration} 声明，
 * 校验整棵树后补齐目录，在安装默认页面和扫描控制包前完成。失败不发布半套注册表。
 * 重复初始化保留已有文件，不触发预热，不创建账号或子项业务实例。
 *
 * <p>通过 {@link RegisterFileMethod} 登记直属文件来源、私有缓存和各级处理方法。
 * 在当前绑定的视图上用 {@link Module#get} 取得直属来源。总配置的只读视图由宿主提供给后端。
 * 仅文件系统内部访问项目根的 {@link Build#FILE_NAME}，不公开任意项目路径。
 * 本地配置或当前包就绪后，由宿主通知后端准备所需内容。服务端的文件访问、句柄和监听
 * 仍按账号隔离。只有声明与固定目录可共享，访问过期绑定必须失败。
 *
 * <p>文件读写权限沿用 {@link FileSource}。读取键以直属文件来源的键开头。
 * 项目目录和磁盘缓存不产生公开前缀。文件网独立判断每条 import 的权限。
 */
public interface CommandSystemFiles extends Module, FileSource {
    /** 数据库注册键，也是配置目录下的项目目录名。 */
    String KEY = "command_system";

    /** 取得一个已登记来源的只读视图。授权及失效规则见 {@link DatabaseRegistry#fileRoot}。 */
    FileRoot fileRoot(String source);

    /** 确认当前绑定的整组文件。语义见 {@link DatabaseRegistry#markCleanIfCurrent}。 */
    boolean markCleanIfCurrent(DirtyMarkTransfer dirty);
}
