package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;

/**
 * 一项 {@link RegisterFileMethod} 的独立目录声明。要指定本层目录时，在注册类中放置一个
 * 实现本接口的 public static 嵌套类，提供公开无参构造器。只解析胜出项，每项至多一份。
 * 目录声明必须能独立在两端加载，不能初始化外层业务类、访问世界、读写文件或引用客户端专用类。
 * 独立服务端只用客户端声明核对控制包文件模板，不执行客户端方法。
 *
 * <p>普通磁盘根必须声明自己的单段目录。处理方法省略声明时继承上层目录。
 * 动态来源允许没有本地目录。控制包根可通过 {@link RegistrationPath#directories()}
 * 声明安装目录和展示目录，包内下属目录只用于相对路径匹配。
 * 目录不能含前缀、分隔符、点段、参数、通配符或设备别名，不允许链接、越界或跨根占用。
 * 创建目录不会授予读取权。
 */
@FunctionalInterface
public interface FileRegistration {
    /**
     * 返回本层相对路径及固定子目录。上级已经选版并完成解析。
     * 直属来源收到以项目目录为起点的空相对路径。结果在本轮装配期间必须稳定。
     *
     * @param parent 已解析的上级声明，非 null
     * @return 非 null 的本层声明，不保存账号、选包或绝对路径
     */
    RegistrationPath directory(RegistrationPath parent);
}
