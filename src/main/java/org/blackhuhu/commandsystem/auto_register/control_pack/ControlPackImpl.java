package org.blackhuhu.commandsystem.auto_register.control_pack;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.function.Supplier;

@Version("1.0.0")
@RegisterDatabase(key = ControlPack.KEY, side = Side.COMMON)
public final class ControlPackImpl extends RootModule implements ControlPack {
    public ControlPackImpl() { this(null, null, null); }

    private ControlPackImpl(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        super(KEY, selected, registry, children);
    }

    @Override public ControlPackImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        return new ControlPackImpl(selected, registry, children);
    }

    @Override public Optional<String> currentKey() { return root().currentKey(); }
}
