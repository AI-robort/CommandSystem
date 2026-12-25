package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.scope.HtmlScope;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod.Row;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 解析外部字段路径与作用域局部值，给嵌入函数提供独立的参数表。 */
record ScopeData(FileNode owner, DataObject values, ScopeData parent, boolean row) {
    ScopeData(FileNode owner, DataObject values, ScopeData parent) { this(owner, values, parent, false); }
    private static final Pattern FIELD = Pattern.compile("\\{\\{\\s*([\\w.-]+)\\s*}}");

    Optional<ValueContainer> find(String key) {
        for (ScopeData cursor = this; cursor != null; cursor = cursor.parent) {
            var result = cursor.values.get(key);
            if (result.isPresent()) return result;
            int dot = key.indexOf('.');
            if (dot > 0 && dot + 1 < key.length()) {
                var first = cursor.values.get(key.substring(0, dot));
                if (first.isEmpty()) continue;
                var value = first.get();
                for (String part : key.substring(dot + 1).split("\\.", -1)) {
                    if (part.isEmpty() || value.current().isNull()
                            || !(value.toJava(Object.class) instanceof DataObject object)) return Optional.empty();
                    value = object.get(part).orElse(null);
                    if (value == null) return Optional.empty();
                }
                return Optional.of(value);
            }
        }
        return Optional.empty();
    }

    String substitute(String text) {
        if (!text.contains("{{")) return text;
        return FIELD.matcher(text).replaceAll(match -> Matcher.quoteReplacement(
                find(match.group(1)).filter(value -> !value.current().isNull())
                        .map(value -> String.valueOf(value.toJava(Object.class))).orElse("")));
    }

    static void references(String value, Consumer<String> accept) {
        var fields = FIELD.matcher(value);
        while (fields.find()) accept.accept(fields.group(1));
    }

    /** 保留局部变量和插槽声明方，只替换这次读取的外部参数。 */
    ScopeData withInput(DataObject input) {
        if (parent == null) return input == values ? this : new ScopeData(null, input, null);
        var outer = parent.withInput(input);
        return outer == parent ? this : new ScopeData(owner, values, outer, row);
    }

    DataObject arguments() {
        var fields = new java.util.LinkedHashMap<String, ValueContainer>();
        for (ScopeData cursor = this; cursor != null; cursor = cursor.parent)
            cursor.values.values().forEach(fields::putIfAbsent);
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
    }

    /** 事件携带已发布的循环行，沿父链取最近的作用域。页面整张查询结果不进入输入帧。 */
    DataObject operation(DataObject payload) {
        var data = payload == null ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : payload;
        for (var cursor = this; cursor.parent != null; cursor = cursor.parent) {
            if (cursor.row)
                return data.withLocal("scope", cursor.values.copy());
        }
        return data;
    }

    private record Read(int depth, String key) {}

    /** 一次展开只跟踪该绑定实际读取的字段，未命中也记录，字段新增时才能重新展开。 */
    record Expansion(FileNode file, ScopeMethod.Binding binding, Map<Read, Optional<ValueContainer>> reads,
                     List<Row> rows) {
        void index(InputIndex inputs) { reads.keySet().forEach(read -> inputs.structural(read.key)); }

        boolean reusable(FileNode next, ScopeData input) {
            if (file != next) return false;
            for (var entry : reads.entrySet()) {
                var cursor = input;
                for (int i = 0; i < entry.getKey().depth; i++) {
                    cursor = cursor.parent;
                    if (cursor == null) return false;
                }
                if (!NodeData.same(entry.getValue().orElse(null), cursor.find(entry.getKey().key).orElse(null))) return false;
            }
            return true;
        }
    }

    Expansion expand(FileNode file, ScopeMethod.Binding binding) throws Exception {
        var reads = new ConcurrentHashMap<Read, Optional<ValueContainer>>();
        var result = binding.expand(new Access(file, this, 0, reads)).toCompletableFuture().get();
        var keys = new HashSet<String>();
        var rows = new ArrayList<Row>(result.size());
        for (var row : result) {
            if (row.key() == null || row.key().isEmpty() || !keys.add(row.key()))
                throw new IllegalArgumentException("无效或重复的 HTML 展开键 " + row.key());
            rows.add(new Row(row.key(), NodeData.snapshot(row.locals())));
        }
        return new Expansion(file, binding, Map.copyOf(reads), List.copyOf(rows));
    }

    private record Access(FileNode getNode, ScopeData scope, int depth,
                          Map<Read, Optional<ValueContainer>> reads) implements HtmlScope {
        @Override public Optional<HtmlScope> getParent() {
            if (scope.parent == null) return Optional.empty();
            return Optional.of(new Access(Objects.requireNonNullElse(scope.parent.owner, getNode),
                    scope.parent, depth + 1, reads));
        }

        @Override public CompletionStage<Optional<ValueContainer>> get(String key) {
            var value = scope.find(key);
            reads.put(new Read(depth, key), value);
            return CompletableFuture.completedStage(value);
        }
    }
}
