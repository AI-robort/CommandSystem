package org.blackhuhu.commandsystem.database.server;

import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 系统表只保存需要恢复的目标。路径逐段编码，避免含斜杠的注册键被重新拆分。 */
@Version("1.0")
@RegisterDatabase(value = StartupPlan.KEY, side = Side.SERVER)
public final class StartupStorage implements StartupPlan {
    @Override public synchronized boolean require(DataNode system, UUID account, String... path) {
        var entries = new LinkedHashSet<>(targets(system));
        if (!entries.add(new Target(account, List.of(path)))) return false;
        save(system, entries);
        return true;
    }

    @Override public synchronized boolean remove(DataNode system, UUID account, String... path) {
        var entries = new LinkedHashSet<>(targets(system));
        if (!entries.remove(new Target(account, List.of(path)))) return false;
        save(system, entries);
        return true;
    }

    /** 账号任务停止后，删除该账号所有恢复目标，其他账号的登记保持不变。 */
    public synchronized void forget(DataNode system, java.util.Set<UUID> retired) {
        var entries = new LinkedHashSet<>(targets(system));
        if (entries.removeIf(target -> retired.contains(target.account()))) save(system, entries);
    }

    private static void save(DataNode system, Iterable<Target> targets) {
        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        int n = 0;
        for (var target : targets) {
            var path = new org.blackhuhu.commandsystem.util.data_object.DataObject();
            for (int i = 0; i < target.path().size(); i++) path.put(Integer.toString(i), target.path().get(i));
            data.put(Integer.toString(n++), new org.blackhuhu.commandsystem.util.data_object.DataObject(
                    Map.of("account", target.account(), "path", path)));
        }
        system.put(data);
    }

    @Override public synchronized List<Target> targets(DataNode system) {
        if (!system.isSystem() || !KEY.equals(system.key())) throw new IllegalArgumentException("需要系统表的启动清单");
        var targets = new LinkedHashSet<Target>();
        system.get().ifPresent(data -> data.values().values().forEach(field -> {
            var entry = field.toJava(DataObject.class);
            var segments = entry.get("path").orElseThrow().toJava(DataObject.class);
            var path = new ArrayList<String>();
            int count = segments.values().size();
            for (int i = 0; i < count; i++) path.add(segments.get(Integer.toString(i)).orElseThrow().toJava(String.class));
            targets.add(new Target(entry.get("account").orElseThrow().toJava(UUID.class), path));
        }));
        return List.copyOf(targets);
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要键和接口");
        for (var contract : required) if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }
}
