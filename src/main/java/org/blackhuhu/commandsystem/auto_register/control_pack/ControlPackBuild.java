package org.blackhuhu.commandsystem.auto_register.control_pack;

import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.BuildDocument;
import org.blackhuhu.commandsystem.util.Side;

/** 服务端每轮索引为每个包根取得一份私有配置。 */
@Version("1.0.0")
@RegisterFileMethod(parent = ControlPack.KEY, key = Build.KEY, side = Side.SERVER)
public final class ControlPackBuild extends BuildDocument {}
