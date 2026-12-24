package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.subsystem.file_web.CssWebParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 属于一个文件版本的选择器。只在更新阶段匹配，不访问磁盘或游戏对象。 */
final class StyleSheet {
    record Target(long instance, String tag, String id, List<String> classes, Set<String> states, Target parent) {
        static Target of(long instance, String tag, Map<String, String> attributes, Set<String> states, Target parent) {
            String names = attributes.getOrDefault("class", "").strip();
            return new Target(instance, tag, attributes.get("id"), names.isEmpty() ? List.of() :
                    Arrays.asList(names.split("\\s+")), states, parent);
        }

        Target hovered(Set<Long> active) {
            var above = parent == null ? null : parent.hovered(active);
            boolean hover = active.contains(instance);
            if (above == parent && hover == states.contains("hover")) return this;
            return new Target(instance, tag, id, classes, hover ? Set.of("hover") : Set.of(), above);
        }
    }

    private static final Pattern PART = Pattern.compile("([#.:]?)([\\p{L}\\p{N}_-]+|\\*)");
    private record Compound(List<String> parts, boolean direct) {
        boolean matches(Target target) { return matches(target, false); }

        boolean matches(Target target, boolean ignoreState) {
            for (String part : parts) {
                boolean matched = switch (part.charAt(0)) {
                    case '#' -> part.substring(1).equals(target.id);
                    case '.' -> target.classes.contains(part.substring(1));
                    case ':' -> ignoreState || target.states.contains(part.substring(1));
                    default -> part.equals("*") || part.equalsIgnoreCase(target.tag);
                };
                if (!matched) return false;
            }
            return true;
        }
    }

    private record Rule(List<Compound> path, long weight, Map<String, String> fields) {
        boolean matches(Target node) {
            // 从最右段反向匹配。祖先中有多个候选时保留可达路径，避免贪心错过直接父子组合。
            int index = path.size() - 1;
            if (!path.get(index).matches(node)) return false;
            if (index == 0) return true;
            var possible = new boolean[index + 1];
            possible[index] = true;
            for (Target parent = node.parent; parent != null; parent = parent.parent) {
                for (int i = 1; i <= index; i++) {
                    if (!possible[i]) continue;
                    possible[i] = !path.get(i).direct;
                    if (path.get(i - 1).matches(parent)) {
                        if (i == 1) return true;
                        possible[i - 1] = true;
                    }
                }
            }
            return false;
        }
    }

    private final List<Rule> rules = new ArrayList<>();
    private final List<Rule> hoverRules = new ArrayList<>();

    StyleSheet(FileRoot root) throws IOException {
        Set<FileWebImport> loaded = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var style : root.getStyles()) {
            for (var imported : style.imports()) include(imported, loaded, 0);
            CssWebParser.rules(style.source(), this::add);
        }
        // 稳定排序，同权重时靠后的声明覆盖前面的同名字段。
        rules.sort(Comparator.comparingLong(Rule::weight));
    }

    private void include(FileWebImport file, Set<FileWebImport> loaded, int depth) throws IOException {
        if (!loaded.add(file)) return;
        if (depth > 256) throw new IOException("CSS 导入层级过深");
        for (var child : file.children()) include(child, loaded, depth + 1);
        CssWebParser.rules(file.data().get("content").orElseThrow().toJava(String.class), this::add);
    }

    private void add(String selectors, Map<String, String> fields) {
        for (String selector : selectors.split(",", -1)) {
            var path = new ArrayList<Compound>();
            long weight = 0;
            boolean direct = false;
            for (String word : selector.replace(">", " > ").strip().split("\\s+")) {
                if (word.equals(">")) {
                    if (path.isEmpty() || direct) throw invalid(selector);
                    direct = true;
                    continue;
                }
                var parts = new ArrayList<String>();
                var matcher = PART.matcher(word);
                int pos = 0;
                while (matcher.find()) {
                    if (matcher.start() != pos || !parts.isEmpty() && matcher.group(1).isEmpty()) throw invalid(selector);
                    String part = matcher.group();
                    parts.add(part);
                    weight += switch (part.charAt(0)) {
                        case '#' -> 1L << 40;
                        case '.', ':' -> 1L << 20;
                        case '*' -> 0;
                        default -> 1;
                    };
                    pos = matcher.end();
                }
                if (pos == 0 || pos != word.length()) throw invalid(selector);
                path.add(new Compound(List.copyOf(parts), direct));
                direct = false;
            }
            if (direct || path.size() > 256) throw invalid(selector);
            var rule = new Rule(List.copyOf(path), weight, fields);
            rules.add(rule);
            if (path.subList(0, path.size() - 1).stream().anyMatch(part -> part.parts.contains(":hover")))
                hoverRules.add(rule);
        }
    }

    /** 建树时记录祖先状态可能影响的选择器，导入页、插槽沿用各自选择器的边界。 */
    void indexHover(Target target, int index, Map<Long, Set<Integer>> dependents) {
        for (var rule : hoverRules) {
            if (!rule.path.getLast().matches(target, true)) continue;
            var ancestor = target.parent;
            for (int i = rule.path.size() - 2; i >= 0 && ancestor != null; i--, ancestor = ancestor.parent) {
                var part = rule.path.get(i);
                if (!part.parts.contains(":hover")) continue;
                for (var candidate = ancestor; candidate != null; candidate = candidate.parent)
                    if (part.matches(candidate, true))
                        dependents.computeIfAbsent(candidate.instance, ignored -> new HashSet<>()).add(index);
            }
        }
    }

    private static IllegalArgumentException invalid(String selector) {
        return new IllegalArgumentException("无效或不支持的 CSS 选择器 " + selector);
    }

    void apply(Target target, Map<String, String> values) {
        for (var rule : rules) if (rule.matches(target))
            rule.fields.forEach((key, value) -> put(values, key, value));
    }

    /** 高优先级简写覆盖低优先级的分项。两个背景键只允许一个产生最终绘制项。 */
    static void put(Map<String, String> values, String key, String value) {
        switch (key) {
            case "background" -> values.remove("background-color");
            case "background-color" -> values.remove("background");
            case "padding", "margin" -> {
                values.remove(key + "-top");
                values.remove(key + "-right");
                values.remove(key + "-bottom");
                values.remove(key + "-left");
            }
        }
        values.put(key, value);
    }
}
