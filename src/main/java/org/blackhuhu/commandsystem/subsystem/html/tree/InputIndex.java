package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** 结构展开时建立输入的反向索引。普通插值和嵌入按节点定位，作用域形状与选择器身份需要重新核对。 */
final class InputIndex {
    private record Target(long id, String style) {}

    private final Map<String, Set<Target>> fields = new HashMap<>();
    private final Set<Target> wholeTable = new HashSet<>();
    private final Set<String> structure = new HashSet<>();

    private static void keys(String path, Consumer<String> accept) {
        accept.accept(path);
        int dot = path.indexOf('.');
        if (dot > 0) accept.accept(path.substring(0, dot));
    }

    void structural(String path) { keys(path, structure::add); }

    private void listen(String path, Target target) {
        keys(path, key -> fields.computeIfAbsent(key, ignored -> new HashSet<>()).add(target));
    }

    void literal(long id, FileNode file, String key, String raw) {
        if (!raw.contains("{{")) return;
        boolean structural = key.equals("class") || key.equals("id") || file.getImport().isPresent();
        ScopeData.references(raw, path -> {
            if (structural) structural(path);
            else listen(path, new Target(id, null));
        });
    }

    void style(long id, String key, String variable, boolean withData) {
        var target = new Target(id, key);
        if (variable != null) listen(variable, target); // 同名外部字段也是 nil 的回退来源。
        if (!withData) return;
        if (variable != null && variable.startsWith("data.")) listen(variable.substring(5), target);
        else wholeTable.add(target);
    }

    boolean needsStructure(Set<String> changed) { return changed.stream().anyMatch(structure::contains); }

    boolean reads(String key) { return !wholeTable.isEmpty() || structure.contains(key) || fields.containsKey(key); }

    void collect(Set<String> changed, Map<Long, Set<String>> bindings, Set<Long> literals) {
        if (changed.isEmpty()) return;
        Consumer<Target> add = target -> {
            if (target.style == null) literals.add(target.id);
            else bindings.computeIfAbsent(target.id, ignored -> new HashSet<>()).add(target.style);
        };
        wholeTable.forEach(add);
        for (var key : changed) fields.getOrDefault(key, Set.of()).forEach(add);
    }
}
