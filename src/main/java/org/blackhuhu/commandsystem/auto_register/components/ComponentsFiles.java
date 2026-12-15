package org.blackhuhu.commandsystem.auto_register.components;

import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;

@Version("1.0.0")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = ComponentsFiles.KEY, side = Side.COMMON)
public final class ComponentsFiles extends FileDatabase {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, ComponentsFiles.KEY);
        }
    }

    public static final String KEY = "components";
}
