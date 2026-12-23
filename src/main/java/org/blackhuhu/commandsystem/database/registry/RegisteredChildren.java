package org.blackhuhu.commandsystem.database.registry;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.ModuleChildren;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 路径随所属存储固定。每次读取最新的声明快照，不缓存子实例。 */
final class RegisteredChildren implements ModuleChildren {
    private final DatabaseRegistryImpl registry;
    private final List<String> parent;

    RegisteredChildren(DatabaseRegistryImpl registry, List<String> parent) {
        this.registry = registry;
        this.parent = List.copyOf(parent);
    }

    DataObject initData() {
        return new DataObject(Map.of(DataStorage.FILE_REGISTRY, registry.fileRegistry(),
                DataStorage.CHILDREN, this, DataStorage.CHANGES, registry.changes(parent)));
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
