package org.blackhuhu.commandsystem.auto_register.resource;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.GameResources;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.util.Side;

import java.util.function.Supplier;

@Version("1.0.0")
@RegisterDatabase(key = GameResources.BUILTIN, side = Side.COMMON)
public final class BuiltinImpl extends RootModule {
    public BuiltinImpl() { this(null, null, null); }

    private BuiltinImpl(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        super(GameResources.BUILTIN, selected, registry, children);
    }

    @Override public BuiltinImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        return new BuiltinImpl(selected, registry, children);
    }
}
