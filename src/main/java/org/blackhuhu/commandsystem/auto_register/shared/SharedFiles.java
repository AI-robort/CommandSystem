package org.blackhuhu.commandsystem.auto_register.shared;

import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;

@Version("1.0.0")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = SharedFiles.KEY, side = Side.COMMON)
public final class SharedFiles extends FileDatabase {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, SharedFiles.KEY);
        }
    }

    public static final String KEY = "shared";
}
