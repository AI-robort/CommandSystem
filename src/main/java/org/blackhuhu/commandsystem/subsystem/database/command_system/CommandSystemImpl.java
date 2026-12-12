package org.blackhuhu.commandsystem.subsystem.database.command_system;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystem;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.util.Side;

import java.util.function.Supplier;

@Version("1.0.0")
@RegisterDatabase(key = CommandSystem.KEY, side = Side.COMMON)
public final class CommandSystemImpl extends RootModule implements CommandSystem {
    public CommandSystemImpl() { this(null, null); }

    private CommandSystemImpl(Supplier<RootFiles> selected, DatabaseRegistry registry) {
        super(KEY, selected, registry);
    }

    @Override public CommandSystemImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry) {
        return new CommandSystemImpl(selected, registry);
    }
}
