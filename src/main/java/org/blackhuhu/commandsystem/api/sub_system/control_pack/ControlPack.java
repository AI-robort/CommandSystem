package org.blackhuhu.commandsystem.api.sub_system.control_pack;

import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;

import java.util.Optional;

/**
 * 通过 {@link RegisterDatabase} 独立登记的数据库直属控制包来源。
 * 服务端从 {@link ServerDatabaseRegistry#account()} 取得选包，客户端只采用服务端确认的
 * 当前账号快照。模块保存该绑定的包键，账号快照更新时同步更新，切号或断连时清除旧绑定。
 * 后端通过绑定的 {@link ServerDatabaseRegistry#selectControlPack} 修改当前选择。
 *
 * <p>直属子模块使用 {@link RegisterControlPackMethod} 登记。查找子模块时只传子模块键，
 * 读取其数据时使用 {@code controlPack:} 加上方法声明的包内相对路径，路径中不含包键。
 *
 * <p>{@code database.readFile("controlPack:pages/main.html", dirty)} 将包内路径
 * {@code pages/main.html} 和原标记交给本模块。普通包根为 {@code config/command_system/controlpacks/<当前包>/}。
 * 选择 {@code resource:模组ID:包名} 或 {@code builtin:模组ID:包名} 时，根为该命名空间的
 * {@code controlpacks/<包名>/}，客户端读取 assets，服务端读取 data。shared 是公共资源目录，不能作为资源包键。
 * 调用方只能提供包内规范相对路径，不能指定账号、包键或其他来源。
 * 未绑定账号或未选包时读取和烘焙以 {@link IllegalStateException} 异常完成。
 *
 * <p>本实例首次就绪时按 {@link Bake} 声明，仅为当前选中的包准备数据。
 * 尚未选包时，依赖选包的方法直接结束。控制包重资产使用 {@link Cache.PersistentSource}
 * 和 {@link Cache.PersistentBaker}，再次加载同一版本时优先复用本地成品。
 * 实例存活期间首次选包或换包，由实际加载请求补齐新包缺少的产物，不重跑整组方法。
 *
 * <p>本模块负责监听当前包内的实际文件。文件修改、替换或删除时，置脏数据库转交的原标记。
 * 调用方下一次按原键读取时再取新数据。
 * 换包时置脏受影响的标记并停止旧包监听，下一次成功读取在新包内登记监听。
 *
 * <p>换包即使没有切号，也要使旧请求失效。旧请求不得向新绑定交付结果或写入其缓存，
 * 先切走再切回同一个包也不能恢复旧请求。
 */
public interface ControlPack extends FileModule {
    /** 数据库注册键，也是控制包文件读取键的前缀。 */
    String KEY = "controlPack";

    /** 账号快照中的非空白字符串字段。缺失表示尚未选择控制包。 */
    String ACCOUNT_FIELD = "controlPackKey";

    /** 当前有效绑定的控制包键。无绑定或未选包时为空，读取文件前无需查询。 */
    Optional<String> currentKey();
}
