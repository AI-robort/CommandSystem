package org.blackhuhu.commandsystem.auto_register.control_pack;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootModule;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

@Version("1.0.0")
@RegisterDatabase(key = ControlPack.KEY, side = Side.COMMON)
public final class ControlPackImpl extends RootModule implements ControlPack {
    /** 包内读取跟随账号绑定。安装目录与展示副本属于项目根，不能在当前包里创建。 */
    public static final class Directories extends RegistrationPath {
        public Directories(RegistrationPath parent, String folder) { super(parent, folder); }

        @Override public String rootPath() { return ControlPack.KEY + ":"; }

        @Override public List<RegistrationPath> directories() {
            return List.of(new RegistrationPath(null, ControlPackCatalog.CUSTOM_ROOT),
                    new RegistrationPath(null, ControlPackCatalog.BUILTIN_ROOT));
        }
    }

    public ControlPackImpl() { this(null, null, null); }

    private ControlPackImpl(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        super(KEY, selected, registry, children);
    }

    @Override public ControlPackImpl bound(Supplier<RootFiles> selected, DatabaseRegistry registry, Children children) {
        return new ControlPackImpl(selected, registry, children);
    }

    @Override public Optional<String> currentKey() { return root().currentKey(); }
}
