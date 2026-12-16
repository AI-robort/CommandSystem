package org.blackhuhu.commandsystem.api.database.command_system.build_config;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BuildModule;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;

/**
 * 宿主提供给 {@link BuildModule#build} 的只读入口表。只查 build.json 的声明，不访问入口文件、
 * 不解析 import、不执行烘焙。后端按需查一个或多个键，不按后端注册名自动分派一份文件。
 *
 * <p>宿主按逻辑端、来源、绑定代次和配置版本固定视图。单机同一进程也分别生成两份视图。
 * 客户端仅见 client_build 和 common_build，服务端业务仅见 server_build 和 common_build。
 * 读取参数不能指定端、账号或包。只在对端声明的键与不存在的键均返回 {@link Optional#empty()}。
 * 不提供原始总表、按分区读取或跨作用域回退。分发方对私有配置的校验独立于本业务视图。
 *
 * <p>同一次构建期间的读取均使用同一份只读数据，可以并发读取。调用结束、被新版本取代、
 * 切号、换包、撤权或关闭后视图失效。旧视图及其在途结果不能转用于新绑定。
 */
public interface Build {
    /** 文件系统内已有的总配置注册键，不提供文件读取前缀。 */
    String KEY = "build";

    /** 每个项目根和控制包根唯一约定的构建文件名。 */
    String FILE_NAME = "build.json";

    /** 用于公开清单，普通业务读取不能借此取得总表。 */
    String MANIFEST = "manifest";

    /** 客户端专属入口。 */
    String CLIENT_BUILD = "client_build";

    /** 服务端专属入口。 */
    String SERVER_BUILD = "server_build";

    /** 显式共享的入口，两端分别解释和处理。 */
    String COMMON_BUILD = "common_build";

    /** 文件来源与逻辑端分别绑定。 */
    enum Scope {
        /** 项目根的入口使用已登记的完整文件键。 */
        LOCAL,
        /** 当前正式包的入口相对包根解析，不拼接端目录或包键。 */
        CONTROL_PACK
    }

    /** 宿主已绑定的来源。读取时无需再传入。 */
    Scope scope();

    /**
     * 读取本端可见的一个模块入口表，适合后端遍历一组自选入口。
     * 按原始字段名合并公共和本端专属入口，各自保留声明顺序，重名在发布前拒绝。
     * 每项统一为含 path 和 params 的只读对象，等价于逐项调用 {@link #read(String, String)}。
     * 点号属于键本身，应按 {@link DataObject#values()} 查找。
     *
     * @param moduleKey 例如 gui。查询保留的顶层字段名也返回空，不能直接读取分区
     * @return 本模块的可见项，缺失或没有可见项时为空
     * @throws IllegalArgumentException 键格式无效
     * @throws IllegalStateException 本视图已失效
     */
    Optional<DataObject> read(String moduleKey);

    /**
     * 按两个独立的原始键查找一项，不读取其他文件。只在本端和公共入口中精确匹配。
     *
     * @param moduleKey 可见的模块键，例如 gui
     * @param entryKey 模块内的入口键，例如 drone
     * @return 本版规范文件键及只读参数。模块键为保留的顶层字段名、任一键缺失或不可见时均为空
     * @throws IllegalArgumentException 键为空白、路径、点段或包含来源前缀
     * @throws IllegalStateException 本视图已失效
     */
    Optional<BuildEntry> read(String moduleKey, String entryKey);

    /**
     * 注册桥用于核对入口资格与分发边界的声明。声明只描述可读的键，不要求后端读取它。
     *
     * @param key 模块键
     * @param side 展开后的 CLIENT 或 SERVER
     * @param required 是否参与本端的控制包必需项检查
     * @param requiredEntry 必需入口键，可选模块忽略
     * @param suffix 入口后缀限制，空串表示不限
     * @param imports 是否允许分发方沿文件内部的 import 追加获准的包内依赖
     */
    record Registration(String key, Side side, boolean required, String requiredEntry, String suffix,
                        boolean imports) {}
}
