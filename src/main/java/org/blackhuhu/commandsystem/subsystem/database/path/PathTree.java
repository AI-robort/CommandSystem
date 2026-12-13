package org.blackhuhu.commandsystem.subsystem.database.path;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** 一个存储前缀下的规则树。共享分支只记录匹配条件，参数名属于各自的终点。 */
public final class PathTree<T> {
    private static final String PARAMETER = "<>";
    private static final String RECURSIVE = "**";

    private record Parameter(String name, int index, int suffixLength) {}

    private record Template(List<String> shape, List<Parameter> parameters) {
        static Template parse(String path) {
            String[] parts = path.split("/", -1);
            var parameters = new ArrayList<Parameter>();
            var names = new HashSet<String>();
            boolean recursive = false;
            for (int i = 0; i < parts.length; i++) {
                String part = parts[i];
                if (part.equals(RECURSIVE) && !recursive && i < parts.length - 1) {
                    recursive = true;
                    continue;
                }
                if (literal(part)) continue;
                int end = part.indexOf('>');
                if (!part.startsWith("<") || end < 2) throw invalid(path);
                String name = part.substring(1, end);
                String suffix = part.substring(end + 1);
                if (!name.codePoints().allMatch(c -> Character.isLetterOrDigit(c) || c == '_')
                        || !names.add(name) || !suffix.isEmpty() && (!suffix.startsWith(".") || !literal(suffix))) {
                    throw invalid(path);
                }
                // ** 后的参数从末尾定位，零级和多级目录共用同一套绑定信息。
                parameters.add(new Parameter(name, recursive ? i - parts.length : i, suffix.length()));
                parts[i] = PARAMETER + suffix;
            }
            return new Template(List.of(parts), List.copyOf(parameters));
        }

        private static IllegalArgumentException invalid(String path) {
            return new IllegalArgumentException("非法数据库路径模板 " + path);
        }
    }

    private static boolean literal(String part) {
        return !part.isBlank() && !part.equals(".") && !part.equals("..")
                && part.indexOf('\\') < 0 && part.indexOf('\0') < 0 && part.indexOf('*') < 0
                && part.indexOf('<') < 0 && part.indexOf('>') < 0;
    }

    /** 注册桥在发布存储前，用规范化的分支序列检查整类声明。 */
    public static List<String> shape(String template) {
        return Template.parse(template).shape;
    }

    private record Target<T>(T value, List<Parameter> parameters) {}

    /** 只在本地业务方法执行前提取参数，预热、文件读取和权限检查只取终点。 */
    public static final class Match<T> {
        private final Target<T> target;
        private final String[] parts;

        private Match(Target<T> target, String[] parts) {
            this.target = target;
            this.parts = parts;
        }

        public T value() {
            return target.value;
        }

        public Map<String, String> parameters() {
            if (target.parameters.isEmpty()) return Map.of();
            var args = new LinkedHashMap<String, String>();
            for (Parameter param : target.parameters) {
                String part = parts[param.index < 0 ? parts.length + param.index : param.index];
                args.put(param.name, part.substring(0, part.length() - param.suffixLength));
            }
            return args;
        }
    }

    private static final class Node<T> {
        final Map<String, Node<T>> literals = new HashMap<>();
        // 空后缀是普通参数，在所有带后缀的分支之后尝试。
        final Map<String, Node<T>> suffixes = new TreeMap<>(
                Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
        Node<T> recursive;
        Target<T> target;
        boolean preload;

        Node<T> child(String part) {
            if (part.equals(RECURSIVE)) {
                if (recursive == null) recursive = new Node<>();
                return recursive;
            }
            if (part.startsWith(PARAMETER)) {
                return suffixes.computeIfAbsent(part.substring(PARAMETER.length()), ignored -> new Node<>());
            }
            return literals.computeIfAbsent(part, ignored -> new Node<>());
        }

        Target<T> find(String[] parts, int index) {
            if (index == parts.length) return target;
            String part = parts[index];
            Node<T> fixed = literals.get(part);
            if (fixed != null) {
                Target<T> match = fixed.find(parts, index + 1);
                if (match != null) return match;
            }
            for (var entry : suffixes.entrySet()) {
                if (!matches(part, entry.getKey())) continue;
                Target<T> match = entry.getValue().find(parts, index + 1);
                if (match != null) return match;
            }
            if (recursive != null) {
                for (int next = index; next < parts.length; next++) {
                    Target<T> match = recursive.find(parts, next);
                    if (match != null) return match;
                }
            }
            return null;
        }

        private static boolean matches(String part, String suffix) {
            return part.length() > suffix.length() && part.endsWith(suffix);
        }

        /** 目录可能同时命中固定分支和参数分支，完整文件名出现前不能丢弃后者。 */
        boolean collect(String[] directory, int index, Set<String> names) {
            if (!preload) return true;
            if (recursive != null && recursive.preload) return false;
            if (index == directory.length) {
                for (var child : suffixes.values()) if (child.preload) return false;
                literals.forEach((name, child) -> { if (child.preload) names.add(name); });
                return true;
            }
            String part = directory[index];
            Node<T> fixed = literals.get(part);
            if (fixed != null && !fixed.collect(directory, index + 1, names)) return false;
            for (var entry : suffixes.entrySet()) {
                if (matches(part, entry.getKey()) && !entry.getValue().collect(directory, index + 1, names)) {
                    return false;
                }
            }
            return true;
        }
    }

    private final Node<T> root = new Node<>();
    private final Map<String, T> declarations = new HashMap<>();

    public synchronized void register(String path, T value, boolean preload) {
        Template template = Template.parse(path);
        Node<T> node = root;
        var branch = new ArrayList<Node<T>>();
        branch.add(root);
        for (String part : template.shape) {
            node = node.child(part);
            branch.add(node);
        }
        if (node.target != null) throw new IllegalArgumentException("读取路径冲突 " + path);
        node.target = new Target<>(value, template.parameters);
        declarations.put(path, value);
        if (preload) branch.forEach(item -> item.preload = true);
    }

    public synchronized T declaration(String template) {
        return declarations.get(template);
    }

    public synchronized List<T> values() {
        return List.copyOf(declarations.values());
    }

    public synchronized Match<T> find(String path) {
        if (path == null) return null;
        String[] parts = path.split("/", -1);
        for (String part : parts) if (!literal(part)) return null;
        Target<T> target = root.find(parts, 0);
        return target == null ? null : new Match<>(target, parts);
    }

    /** 空 Optional 需要枚举当前层。存在的集合只含待检查的直接子项，空集合表示剪枝。 */
    public synchronized Optional<Set<String>> children(String directory) {
        String[] parts = directory.isEmpty() ? new String[0] : directory.split("/", -1);
        var names = new HashSet<String>();
        return root.collect(parts, 0, names) ? Optional.of(Set.copyOf(names)) : Optional.empty();
    }
}
