package org.blackhuhu.commandsystem.auto_register.shared;

import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;

@Version("1.0.0")
@RegisterDatabase(key = SharedFiles.KEY, folder = SharedFiles.KEY, side = Side.COMMON)
public final class SharedFiles extends FileDatabase {
    public static final String KEY = "shared";
}
