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
@RegisterDatabase(key = GameResources.RESOURCE, side = Side.COMMON)
public final class ResourceImpl extends RootModule {
    public ResourceImpl() { this(null, null, null); }

    private ResourceImpl(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        super(GameResources.RESOURCE, selected, registry, children);
    }

    @Override public ResourceImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        return new ResourceImpl(selected, registry, children);
    }
}
