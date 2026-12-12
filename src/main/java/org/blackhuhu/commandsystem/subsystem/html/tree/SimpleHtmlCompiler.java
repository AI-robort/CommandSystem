package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.html.file.*;
import org.blackhuhu.commandsystem.api.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.html.tree.NodeKey;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssParser;
import java.util.*;

/** 只把静态声明编入模板。组件值、事件目标和 if/for 的展开均留到更新帧。 */
final class SimpleHtmlCompiler {
    private final Map<String, String> aliases = new HashMap<>();
    private final Set<String> ids = new HashSet<>();
    private final String path;
    private int sequence;

    SimpleHtmlCompiler(ParsedFile file) {
        path = file.path();
        for (HtmlImport item : file.importDeclarations()) {
            if (item.kind() == HtmlImport.Kind.HTML && !item.alias().isEmpty()) {
                aliases.put(item.alias().toLowerCase(Locale.ROOT), item.path());
            }
        }
    }

    CompiledTree compile(ElementData template) {
        if (scope(template)) throw new IllegalArgumentException("template 根不能声明分域属性 " + path);
        return new Tree(path, compile(template.children()));
    }

    private boolean scope(ElementData element) {
        return element.attrs().containsKey("if") || element.attrs().containsKey("for")
                || element.attrs().containsKey("if:") || element.attrs().containsKey("for:") || element.attrs().containsKey("scope")
                || aliases.containsKey(element.tag()) || element.tag().equals("import") || element.tag().equals("slot");
    }

    private List<CompiledTree.Node> compile(List<ContentNode> elements) {
        var nodes = new ArrayList<CompiledTree.Node>();
        for (var item : elements) {
            if (item instanceof TextData text) {
                nodes.add(new Declaration(new NodeKey("text", "", Set.of()), Map.of("text", text.text()),
                        List.of(), Map.of(), "", null));
                continue;
            }
            var el = (ElementData) item;
            var attrs = el.attrs();
            if (attrs.containsKey("style")) {
                var merged = new LinkedHashMap<>(SimpleCssParser.parseDeclarations(attrs.get("style")));
                merged.putAll(attrs);
                attrs = Map.copyOf(merged);
            }
            String id = attrs.getOrDefault("id", "");
            var classes = new LinkedHashSet<>(Arrays.asList(attrs.getOrDefault("class", "").trim().split("\\s+")));
            classes.remove("");
            var key = new NodeKey(el.tag(), id, classes);
            var events = new LinkedHashMap<String, String>();
            attrs.forEach((name, value) -> {
                String event = HtmlEvents.event(name);
                if (event != null && !value.isBlank()) events.put(event, HtmlEvents.function(name, value));
            });
            String relative = el.tag().equals("import") ? attrs.getOrDefault("path", "") : aliases.getOrDefault(el.tag(), "");
            CompiledTree content = null;
            var nested = compile(el.children());
            if (scope(el)) {
                if (!id.isEmpty() && !ids.add(id)) throw new IllegalArgumentException("重复模板 id " + id + " / " + path);
                String label = id.isEmpty() ? el.tag() + ":" + sequence++ : "@" + id;
                content = new Tree(path + "::" + label, nested);
                nested = List.of();
            }
            nodes.add(new Declaration(key, attrs, nested, Map.copyOf(events), relative, content));
        }
        return List.copyOf(nodes);
    }

    private record Tree(String key, List<Node> nodes) implements CompiledTree {}
    private record Declaration(NodeKey matchKey, Map<String, String> data, List<CompiledTree.Node> children,
                               Map<String, String> events, String importPath, CompiledTree content) implements CompiledTree.Node {}
}
