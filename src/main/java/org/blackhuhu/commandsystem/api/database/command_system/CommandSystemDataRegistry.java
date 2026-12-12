package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.control_pack.RegisterControlPackMethod;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;

/**
 * {@link CommandSystemData} 的外部业务快照注册表。登记只影响按键请求，
 * {@link CommandSystemFileReader} 和文件网读取源文件无需在这里登记。
 * 每个逻辑端装配一次，只保存声明。
 * 本端胜出的 {@link RegisterControlPackMethod} 内容键自动占用同名业务键，无需重复登记。
 * 控制包的外观、私有存储和缓存目录不导入。重载、切号和重连均沿用本端登记结果。
 *
 * <p>业务键非空白、区分大小写，按完整字符串匹配。每个键归一个注册组所有。
 * 同组可以给一个文件键配一个固定的本地缓存，两种声明的顺序不限。重复声明、
 * 与控制包内容重名、跨组拼接同一个键或不兼容的来源组合均导致装配失败。
 * 登记阶段不访问磁盘、不创建账号。所有声明收齐后统一核对本端文件工厂、缓存类型和方向。
 */
public interface CommandSystemDataRegistry {
    /** 由 {@link RegisterCommandSystemData} 选出的注册组。 */
    @FunctionalInterface
    interface Registration {
        /** 仅在本次装配回调内使用，返回后登记口失效。 */
        void register(CommandSystemDataRegistry registry);
    }

    /**
     * 将业务键绑定到配置根下的固定文件。依照后缀使用产出 {@link DataObject} 的
     * {@link WebNodeFactory}，内置 JSON 工厂接受普通 UTF-8 JSON 对象。沿用文件网的
     * 大小限制、共享节点、变更监听和重载失败时保留上一成功快照的行为。
     * 仅在需要文件时持有节点，最后一个读取和监听结束后归还。
     *
     * @param key 业务键，例如 ui.theme
     * @param relativePath 相对于 config/command_system 的规范文件名，例如 ui/theme.json。
     *                     禁止绝对路径、越界链接、归档和资源标识，也不能直接指向 cache、
     *                     builtin 或 custom 下的内部数据
     */
    void registerFile(String key, String relativePath);

    /**
     * 绑定单个已登记的公开缓存实例，调用方只传业务键。由读取器声明确定结果类型。
     * 与文件配对时，登记方保证两者代表同一份业务数据、字段含义一致，且缓存在本端生产和消费。
     * 跨端缓存只允许单独登记，未发布或已撤权时不能读本机同名文件。
     *
     * @param key 业务键
     * @param source 缓存的类型和固定实例标识
     */
    void registerCache(String key, ResourceCache.Key source);

    /**
     * 绑定一个公开缓存类型，调用方须额外传入实例 id。不能再为该键登记固定实例或文件。
     * id 只作为缓存实例标识使用，不参与路径解析。服务端读取客户端上传时，由宿主按实际
     * 连接身份限定实例范围，固定实例同样遵守此规则。
     *
     * @param key 业务键
     * @param type 已在本端登记读取器的缓存类型
     */
    void registerCacheType(String key, String type);
}
