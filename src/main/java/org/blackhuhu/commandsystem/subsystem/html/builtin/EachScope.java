package org.blackhuhu.commandsystem.subsystem.html.builtin;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.subsystem.html.scope.HtmlScope;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/** each="packs" 按列表或对象的显示顺序展开。行内提供 item、key 和从 1 开始的 index。 */
@Version("1.0")
@RegisterScope("each")
public final class EachScope implements ScopeMethod {
    @Override public Binding create(FileNode node, String expression) {
        String path = expression.strip();
        if (path.isEmpty()) throw new IllegalArgumentException("each 需要字段路径");
        return new Items(path);
    }

    private record Items(String path) implements Binding {
        @Override public CompletionStage<List<Row>> expand(HtmlScope scope) {
            return scope.get(path).thenApply(field -> {
                if (field.isEmpty() || field.get().current().isNull()) return List.of();
                var source = field.get().toJava(Object.class);
                var rows = new ArrayList<Row>();
                if (source instanceof DataObject object) {
                    object.values().forEach((key, item) -> add(rows, key, item));
                } else if (source instanceof List<?> list) {
                    for (var item : list) {
                        Object raw = item instanceof ValueContainer value ? value.toJava(Object.class) : item;
                        String key = Integer.toString(rows.size() + 1);
                        if (raw instanceof DataObject object && object.get("key").isPresent()) {
                            var value = object.get("key").orElseThrow();
                            Object id = value.current().isNull() ? null : value.toJava(Object.class);
                            if (!(id instanceof String || id instanceof Number))
                                throw new IllegalArgumentException("each 的 key 必须是字符串或数字");
                            key = id.toString();
                        }
                        add(rows, key, item);
                    }
                } else throw new IllegalArgumentException("each 需要列表或对象 " + path);
                return List.copyOf(rows);
            });
        }

        private static void add(List<Row> rows, String key, Object value) {
            if (key.isBlank()) throw new IllegalArgumentException("each 的 key 不能为空");
            rows.add(new Row(key, new org.blackhuhu.commandsystem.util.data_object.DataObject(
                    Map.of("item", value, "key", key, "index", rows.size() + 1L))));
        }

        @Override public void close() {}
    }
}
