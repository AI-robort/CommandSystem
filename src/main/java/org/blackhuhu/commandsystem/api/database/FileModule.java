package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.function.Supplier;

/**
 * 每个文件根独立维护下属注册表和读取路径树。根类通过 {@link RegisterFileMethod}
 * 直属 {@link CommandSystemFiles}，目录由 {@link FileRegistration} 声明。
 * 普通本地目录可以直接继承通用基类 {@code FileDatabase}，无需实现读盘、枚举、监听和烘焙。
 * 下属类用 {@link RegisterFileMethod#parent()} 指定文件根或根内的直接上级。
 * 下属类须实现 {@link Module}，直接标注 {@link Version}，并提供可访问的无参构造器。
 *
 * <p>子模块键用于按根、逻辑端和键选择版本，以及通过 {@link Module#has}、
 * {@link Module#get} 和 {@link Module#release} 访问子项。文件方法使用相对于本根的下属目录
 * 加上 {@link DataGetter#key()}。根本身的目录只用于磁盘定位。
 * 例如子项 {@code ui} 声明目录 {@code pages}，方法模板为 {@code <name>.html}，
 * 可匹配 {@code components:pages/main.html}。注册键 ui 不加入文件路径。
 * 未声明目录时继承上级目录，普通业务键不附加目录。
 * 不同根可以使用相同的子模块键和路径。每个根在同一端合并自身及所有胜出子项的声明，
 * 按 {@link DataGetter} 的规则检查冲突。读取、预热、监听和退订共用同一根内相对键。
 * 父模块首次就绪时按这棵树筛选要预热的文件，
 * 每个文件只执行实际读取会命中的处理方法。只有需要调用时才取得对应的子模块实例。
 *
 * <p>普通读取遵循 {@link DataGetter#side()} 的权限规则。文件处理方法仅限
 * {@link Side#CLIENT} 或 {@link Side#SERVER}，可标注 {@link Bake}。
 * 父模块负责定位文件、读取快照并登记监听，子模块的实例方法接收 {@link FileSource.Snapshot}，
 * 无需另行实现 {@link FileSource}。原文仍通过 {@link DatabaseRegistry#readFile} 取得。
 * 客户端控制包的路径树只匹配服务端授权的 client/ 相对键。跨端读取不改变处理方法的装配端，
 * 本地处理和预热都不得触发服务端同名方法或读取 server/。
 *
 * <p>注册表只保存声明。首次访问沿归属链从上到下初始化，父模块初始化失败时不构造子项。
 * 直接取用、读取和烘焙在同一有效范围内共用子模块句柄，多次获取父模块视图不会重建子项。
 * 异步调用结束前整条链保持占用。释放时先保存并释放已加载的子项，再释放父模块。
 * 客户端与服务端独立，服务端不同账号的实例相互隔离。
 * 控制包换包后，旧包的实例和未完成的读取不能用于新包，普通配置不受影响。
 */
public interface FileModule extends Module, FileSource.Indexed {
    /**
     * 注册桥在装配期间使用的登记入口。每个入口固定对应一个文件根和一个逻辑端。
     * 调用方通过父模块查找子项，不能通过已绑定的文件视图修改注册表。
     */
    @FunctionalInterface
    interface Registry {
        /**
         * 登记一个胜出的直属子模块。注册桥先用扫描元数据校验读取和烘焙声明，
         * 冲突时整组拒绝。校验通过后调用此方法登记类型，再将方法绑定到该子项。
         * 登记期间不调用类型提供方、不构造实例、不读取业务文件。
         *
         * @param key 区分大小写的子模块注册键，不含文件根前缀
         * @param type 延迟解析的胜出类，不捕获实例、账号或选包
         * @throws IllegalArgumentException 键为空白、含冒号或在本端的当前根下重复登记
         * @throws IllegalStateException 装配已结束
         */
        void registerFileMethod(String key, Supplier<Class<? extends Module>> type);
    }
}
