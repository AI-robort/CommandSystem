package org.blackhuhu.commandsystem.database.file;

import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;

/** ROOT 相对 FML 配置目录，控制包和烘焙相对 ROOT。账号由主世界单独定位。 */
@ApiStatus.Internal
public enum build {
    ROOT("command_system"),
    /** 用户自己的控制包，只从该目录读取。 */
    CONTROL_PACK("custom"),
    /** 内置控制包导出的参考文件，不参与选版和运行时读取。 */
    BUILTIN("builtin"),
    /** 客户端界面清单、页面与样式的目录。 */
    GUI_SETTING(GuiSettingFiles.KEY),
    /** 两端静态烘焙共用的固定目录，不附加逻辑端或账号目录。 */
    BAKE("cache"),
    /** 交给主世界 DimensionDataStorage 的键，文件名和写入时机由 Minecraft 管理。 */
    ACCOUNTS("commandsystem_accounts");

    private final String directory;

    build(String directory) { this.directory = directory; }

    public String directory() { return directory; }

    /** 账号传主世界根目录，其他项传 FML 配置目录。 */
    public Path resolve(Path base) {
        Path absolute = base.toAbsolutePath().normalize();
        if (this == ACCOUNTS) return absolute.resolve("data").resolve(directory + ".dat");
        Path root = absolute.resolve(ROOT.directory);
        return this == ROOT ? root : root.resolve(directory);
    }
}
