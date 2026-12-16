package org.blackhuhu.commandsystem.auto_register.control_pack;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.function.Supplier;

@Version("1.0.0")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = ControlPack.KEY, side = Side.COMMON)
public final class ControlPackImpl extends FileDatabase implements ControlPack {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, "") {
                @Override public java.util.List<RegistrationPath> directories() {
                    return java.util.List.of(
                        new RegistrationPath(this, ControlPackCatalog.CUSTOM_ROOT),
                        new RegistrationPath(this, ControlPackCatalog.BUILTIN_ROOT));
                }
            };
        }
    }

    public ControlPackImpl() {}

    private ControlPackImpl(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        super(selected, registry, children);
    }

    @Override public ControlPackImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        return new ControlPackImpl(selected, registry, children);
    }

    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        if (!Build.KEY.equals(key)) return super.get(key, type, required);
        if (!has(key, type, required)) return Optional.empty();
        return root().build().map(type::cast);
    }

    @Override public Optional<String> currentKey() { return root().currentKey(); }
}
