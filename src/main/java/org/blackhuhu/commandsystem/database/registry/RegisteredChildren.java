package org.blackhuhu.commandsystem.database.registry;

import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.ModuleChildren;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObject;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 路径随所属存储固定。每次读取最新的声明快照，不缓存子实例。 */
@ApiStatus.Internal
public final class RegisteredChildren implements ModuleChildren {
    private final DatabaseRegistryImpl registry;
    private final List<String> parent;

    RegisteredChildren(DatabaseRegistryImpl registry, List<String> parent) {
        this.registry = registry;
        this.parent = List.copyOf(parent);
    }

    DataObject initData() {
        var changes = registry.changes(parent);
        return new DataObject(Map.of(DataStorage.FILE_REGISTRY, registry.fileRegistry(),
                DataStorage.CHILDREN, this, DataStorage.CHANGES, changes,
                DataStorage.BUILD_READER, registry.buildReader(changes)));
    }

    /** 懒加载可能发生在普通工作线程，端别始终取自本注册表。 */
    public Side side() { return registry.side(); }

    /** 按键只取一条直属声明，避免首次解析某个后缀时把所有兄弟模块一并构造。 */
    public DatabaseRegistry.Storage declaration(String key) {
        var path = new ArrayList<>(parent);
        path.add(key);
        return registry.storages().get(path);
    }

    @Override public <T> List<T> children(Class<T> type, Class<?>... required) {
        checkInterface(type);
        var extra = List.of(required);
        extra.forEach(RegisteredChildren::checkInterface);

        // 取得快照后在注册表锁外初始化。按段匹配，注册键本身可以包含斜杠。
        var result = new ArrayList<T>();
        registry.storages().forEach((path, child) -> {
            if (path.size() != parent.size() + 1 || !path.subList(0, parent.size()).equals(parent)) return;
            if (!type.isAssignableFrom(child.type())) return;
            for (var contract : extra) {
                if (!contract.isAssignableFrom(child.type())) return;
            }
            result.add(type.cast(child.get()));
        });
        return List.copyOf(result);
    }

    private static void checkInterface(Class<?> type) {
        if (!type.isInterface()) throw new IllegalArgumentException("子模块筛选需要接口类型 " + type.getName());
    }
}
