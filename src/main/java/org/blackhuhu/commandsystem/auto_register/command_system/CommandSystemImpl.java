package org.blackhuhu.commandsystem.auto_register.command_system;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.sub_system.command_system.CommandSystem;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.function.Supplier;

@Version("1.0.0")
@RegisterDatabase(key = CommandSystem.KEY, side = Side.COMMON)
public final class CommandSystemImpl extends RootModule implements CommandSystem {
    /** 普通配置的共享目录。拥有自己注册项的下属模块自行声明 folder。 */
    public static final class Directories extends RegistrationPath {
        public Directories(RegistrationPath parent, String folder) { super(parent, folder); }

        @Override public List<RegistrationPath> directories() {
            return List.of(new RegistrationPath(this, SHARED), new RegistrationPath(this, COMMON),
                    new RegistrationPath(this, COMPONENTS));
        }
    }

    public CommandSystemImpl() { this(null, null, null); }

    private CommandSystemImpl(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        super(KEY, selected, registry, children);
    }

    @Override public CommandSystemImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        return new CommandSystemImpl(selected, registry, children);
    }
}
