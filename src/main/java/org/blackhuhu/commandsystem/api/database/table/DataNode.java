package org.blackhuhu.commandsystem.api.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 账号表按调用交付的受限节点。只接受单个子键，不能返回上级或切换账号。
 * 账号绑定释放、表关闭或节点被移除后，旧入口失效，继续访问抛出 IllegalStateException。
 */
public interface DataNode {
    /** 本层键。 */
    String key();

    /** 服务端返回所属账号，客户端没有服务端账号 UUID。 */
    UUID getAccount();

    boolean isSystem();

    /** 本次绑定的运行态字段。普通 Java 引用保持原身份，释放时丢弃，不写入世界或配置文件。 */
    Optional<ValueContainer> local(String key);

    /** 只允许在账号生命周期回调或授权成功的同步提交中写入。 */
    void putLocal(String key, Object value);

    /** 仅服务端节点绑定世界存档。 */
    boolean hasWorld();

    /** 读取自身快照的独立副本，尚未提交时返回空。 */
    Optional<DataObject> get();

    /** 仅替换自己的快照。数据必须可编码，失败时保留旧值。服务端随账号存档，客户端限本表生命周期。 */
    void put(DataObject data);

    /** 按相对键读取本节点的配置快照。账号配置随表保存，不读取本机公共配置文件。 */
    Optional<DataObject> getConfig(String file);

    /** 相同键保留本节点最后一次提交，服务端随世界保存，客户端仅在本地表内保留。 */
    void putConfig(String file, DataObject data);

    /** 取得直属子节点。仅定位，不加载业务实例，也不会生成存档记录。 */
    DataNode child(String key);

    /** 有快照或含有下属快照的直属子键。 */
    Set<String> childKeys();

    /** 删除直属子节点及其下属快照，同时撤销旧的子节点入口。 */
    void remove(String key);

    default Optional<DataObject> get(String key) { return child(key).get(); }

    default void put(String key, DataObject data) { child(key).put(data); }
}
