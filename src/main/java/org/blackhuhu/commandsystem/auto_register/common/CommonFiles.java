package org.blackhuhu.commandsystem.auto_register.common;

import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;

@Version("1.0.0")
@RegisterDatabase(key = CommonFiles.KEY, folder = CommonFiles.KEY, side = Side.COMMON)
public final class CommonFiles extends FileDatabase {
    public static final String KEY = "common";
}
