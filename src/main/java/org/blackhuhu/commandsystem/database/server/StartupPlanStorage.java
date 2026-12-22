package org.blackhuhu.commandsystem.database.server;

import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.Side;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 默认的系统恢复入口。世界快照只存目标，不保存玩家对象、运行帧或业务实例。 */
@Version("1.0")
@RegisterDatabase(value = StartupPlan.KEY, side = Side.SERVER)
public final class StartupPlanStorage implements StartupPlan {
    private Set<Target> requests = new LinkedHashSet<>();
    private DataNode node;

    @Override public synchronized boolean require(UUID account, String... path) {
        return change(new Target(account, List.of(path)), true);
    }

    @Override public synchronized boolean remove(UUID account, String... path) {
        return change(new Target(account, List.of(path)), false);
    }

    private boolean change(Target target, boolean add) {
        if (requests.contains(target) == add) return false;
        var next = new LinkedHashSet<>(requests);
        if (add) next.add(target);
        else next.remove(target);
        var entries = next.stream().map(item -> Map.of("account", item.account(), "path", item.path())).toList();
        node.put(BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(), Map.of("targets", entries)));
        requests = next;
        return true;
    }

    @Override public synchronized List<Target> targets() {
        return List.copyOf(requests);
    }

    @Override public void init(StorageContext context) {
        node = context.node();
        context.load();
    }

    @Override public synchronized void load(DataObject data) {
        List<?> entries = data.get("targets").orElseThrow(() ->
                new IllegalArgumentException("启动清单缺少 targets")).toJava(List.class);
        for (Object entry : entries) {
            var fields = ((ValueContainer) entry).toJava(DataObject.class);
            UUID account = fields.get("account").orElseThrow().toJava(UUID.class);
            List<?> keys = fields.get("path").orElseThrow().toJava(List.class);
            requests.add(new Target(account, keys.stream().map(key -> ((ValueContainer) key).toJava(String.class)).toList()));
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    @Override public boolean release(String key) { return false; }
}
