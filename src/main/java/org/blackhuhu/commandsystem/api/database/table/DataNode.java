package org.blackhuhu.commandsystem.api.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.Optional;
import java.util.Set;

/**
 * 账号表交给存储实例的快照节点。只接受单个子键，不能返回上级或切换账号。
 * 实例释放、表关闭或节点被移除后，旧入口失效，继续访问抛出 IllegalStateException。
 */
public interface DataNode {
    /** 本层键。 */
    String key();

    /** 仅服务端节点绑定世界存档。 */
    boolean hasWorld();

    /** 读取自身快照的独立副本，尚未提交时返回空。 */
    Optional<DataObject> get();

    /** 仅替换自己的快照。数据必须可编码，失败时保留旧值。服务端随账号存档，客户端限本表生命周期。 */
    void put(DataObject data);

    /** 优先取本节点未落盘的配置，缺少时读取本表配置目录下的相对文件。 */
    Optional<DataObject> getConfig(String file);

    /** 提交配置快照。相同文件只保留本节点最后一次提交，由表在保存、释放或关闭时统一写入。 */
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
