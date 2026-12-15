package org.blackhuhu.commandsystem.auto_register.command_system;

import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.FileSystemModule;
import org.blackhuhu.commandsystem.util.Side;

@Version("1.0.0")
@RegisterDatabase(key = CommandSystemFiles.KEY, side = Side.COMMON)
public final class CommandSystemImpl extends FileSystemModule {}
