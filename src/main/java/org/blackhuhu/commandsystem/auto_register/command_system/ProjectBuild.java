package org.blackhuhu.commandsystem.auto_register.command_system;

import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.BuildDocument;
import org.blackhuhu.commandsystem.util.Side;

/** 两端各自初始化项目根的总配置，不导出文件前缀。 */
@Version("1.0.0")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = Build.KEY, side = Side.COMMON)
public final class ProjectBuild extends BuildDocument {}
