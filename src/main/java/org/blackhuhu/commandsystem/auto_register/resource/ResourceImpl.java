package org.blackhuhu.commandsystem.auto_register.resource;

import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.file_source.GameResources;
import org.blackhuhu.commandsystem.util.Side;

@Version("1.0.0")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = GameResources.RESOURCE, side = Side.COMMON)
public final class ResourceImpl extends FileDatabase {}
