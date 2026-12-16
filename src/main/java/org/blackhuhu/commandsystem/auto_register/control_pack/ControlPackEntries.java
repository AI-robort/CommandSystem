package org.blackhuhu.commandsystem.auto_register.control_pack;

import org.blackhuhu.commandsystem.api.database.command_system.build_config.RegisterBuild;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

/** 分发与准入声明。具体路径由包内 Build 选择，业务构建由对应后端决定。 */
public final class ControlPackEntries {
    private ControlPackEntries() {}

    @Version("1.0.0")
    @RegisterBuild(key = "lua", side = Side.SERVER, required = true, suffix = "lua", imports = true)
    public static final class Lua {}

    @Version("1.0.0")
    @RegisterBuild(key = "settings", side = Side.COMMON)
    public static final class Settings {}

    @Version("1.0.0")
    @RegisterBuild(key = "texture", side = Side.CLIENT)
    public static final class Texture {}

    @Version("1.0.0")
    @RegisterBuild(key = "technology", side = Side.COMMON)
    public static final class Technology {}
}
