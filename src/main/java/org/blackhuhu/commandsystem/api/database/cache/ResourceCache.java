package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.Optional;

/**
 * 数据库直属的资源缓存方法。以 {@link RegisterDatabase} 在两端登记，通过
 * {@code database.get(ResourceCache.KEY, ResourceCache.class)} 取得本端已发布数据。
 * 每个数据库主表持有一份独立的 {@link ResourceCacheRegistry}，启动时即可装配和烘焙，
 * 无需玩家登录、绑定账号或选包。账号入口只共享本端缓存，不拥有磁盘目录和工作线程。
 *
 * <p>读取只查询当前入口获准访问的内存快照，不启动磁盘读取、烘焙、传输或 Java 类加载。
 * 磁盘存在成品不代表已发布或有权读取。源系统自行管理的私有成品只经过该系统的授权入口交付，
 * 不因写入缓存而出现在公共查询中。关闭账号入口不清盘，关闭运行时使其全部旧入口失效。
 */
public interface ResourceCache extends Module {
    /** 与文件网、控制包并列的数据库方法键。 */
    String KEY = "cache";

    /** 目标端的类型和实例标识。两者均非空白、区分大小写，id 作为不透明字符串处理。 */
    record Key(String type, String id) {}

    /**
     * 一份完整成品的内容身份。sha256 为正文的 SHA-256 小写十六进制字符串，
     * sizeBytes 为非负实际字节数。格式单独参与校验，同一份正文可以被多个入口引用。
     */
    record Artifact(ResourceCacheType.Definition format, String sha256, long sizeBytes) {}

    /** 同次发布的成品引用、业务字段和已解码对象，三者不可拆开更新。 */
    record Published<T>(Key key, Artifact artifact, DataObject fields, T value) {}

    /**
     * 读取当前版本。尚未就绪或已撤回时返回空。对已登记、获准读取的键，即使尚未就绪，
     * 也可弱监听首次发布、内容变化和撤回。读取和订阅覆盖同一版本，调用方负责置净。
     *
     * @param key 目标端的资源键
     * @param type 本地读取器声明的结果类型
     * @param dirty 可空的持续监听标记
     * @param <T> 可共享的只读业务对象类型
     * @return 不可变发布快照，未授权或未发布时为空
     * @throws IllegalArgumentException 键非法、类型未登记或结果类型不匹配
     * @throws IllegalStateException 数据库已关闭
     */
    <T> Optional<Published<T>> current(Key key, Class<T> type, DirtyMarkTransfer dirty);

    /**
     * 按键和确切成品版本读取。版本不匹配、已退役或不再有权访问时返回空，
     * 不回退到同键的其他版本。过期快照不得用作新的授权凭证。
     *
     * @param key 原发布键
     * @param expected 消费方持有的完整成品身份
     * @param type 预期的本地结果类型
     * @param <T> 可共享的只读业务对象类型
     * @return 仍可用的对应版本
     */
    <T> Optional<T> get(Key key, Artifact expected, Class<T> type);
}
