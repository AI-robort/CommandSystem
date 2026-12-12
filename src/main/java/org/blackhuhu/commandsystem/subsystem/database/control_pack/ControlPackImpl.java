package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.function.Supplier;

@Version("1.0.0")
@RegisterDatabase(key = ControlPack.KEY, side = Side.COMMON)
public final class ControlPackImpl extends RootModule implements ControlPack {
    public ControlPackImpl() { this(null, null); }

    private ControlPackImpl(Supplier<RootFiles> selected, DatabaseRegistry registry) {
        super(KEY, selected, registry);
    }

    @Override public ControlPackImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry) {
        return new ControlPackImpl(selected, registry);
    }

    @Override public Optional<String> currentKey() { return root().currentKey(); }
}
