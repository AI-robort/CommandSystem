package org.blackhuhu.commandsystem.api.sub_system.command_system;

import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;

/**
 * 通过 {@link RegisterDatabase} 独立登记的本地配置文件来源。数据库初始化时已准备
 * {@code config/command_system/} 目录。{@code cache/} 由数据库专用，{@code custom/}、
 * {@code builtin/} 和旧目录 {@code controlpacks/} 属于控制包范围。
 * 本来源不得读取或枚举这些目录，{@code custom_gui_setting/} 仍可正常使用。
 *
 * <p>直属子模块使用 {@link RegisterCommandSystemMethod} 登记。查找子模块时只传子模块键，
 * 读取其数据时使用 {@code command_system:} 加上方法声明的相对路径。
 *
 * <p>{@code database.readFile("command_system:settings.json", dirty)} 将内部键
 * {@code settings.json} 和原标记交给本模块。相对路径从上述目录解析，本模块监听实际文件。
 * 内部键只接受相对于此根的规范磁盘文件路径，不接受绝对路径、点段或目录链接。
 * 只访问本来源获准的文件，不得经普通路径绕过控制包的选包和授权。
 */
public interface CommandSystem extends FileModule {
    /** 数据库注册键，也是本地配置文件读取键的前缀。 */
    String KEY = "command_system";

    /** 普通配置根下允许跨来源共享的直接子目录。 */
    String SHARED = "shared";
    String COMMON = "common";
    String COMPONENTS = "components";
}
