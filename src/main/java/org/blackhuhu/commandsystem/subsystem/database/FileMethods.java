package org.blackhuhu.commandsystem.subsystem.database;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** 单个根在本端的声明。路径按注册模板关联子项，不从调用路径猜测模块层级。 */
final class FileMethods implements FileModule.Registry {
    private final Map<String, Lazy<Class<? extends Module>>> types = new HashMap<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Map<String, List<String>> chains = new HashMap<>();

    void register(String key, String parent, Supplier<Class<? extends Module>> type, List<String> paths) {
        if (!parent.isEmpty() && !chains.containsKey(parent)) throw new IllegalArgumentException("上级未登记 " + parent);
        for (String path : paths) {
            if (owners.containsKey(path)) throw new IllegalArgumentException("重复的下属读取路径 " + path);
        }
        registerFileMethod(key, type);
        if (!parent.isEmpty()) {
            var chain = new ArrayList<>(chains.get(parent));
            chain.add(key);
            chains.put(key, List.copyOf(chain));
        }
        for (String path : paths) owners.put(path, key);
    }

    @Override public void registerFileMethod(String key, Supplier<Class<? extends Module>> type) {
        if (key.isBlank() || key.indexOf(':') >= 0) throw new IllegalArgumentException("非法子模块键 " + key);
        if (types.putIfAbsent(key, Lazy.of(Objects.requireNonNull(type))) != null) {
            throw new IllegalArgumentException("重复的文件子模块 " + key);
        }
        chains.put(key, List.of(key));
    }

    List<String> chain(String key) { return chains.getOrDefault(key, List.of()); }

    String owner(String template) { return owners.get(template); }

    Class<? extends Module> type(String key) {
        var type = types.get(key);
        return type == null ? null : type.get();
    }
}
