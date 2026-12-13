package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.*;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.*;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.auto_register.file_web.HtmlFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.Publication;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.subsystem.gui_vm.html.Publication.revision;

/** 只编译模板和脚本输入。每次编译的编号、别名、旧声明匹配表彼此独立。 */
public final class SimpleHtmlCompiler implements HtmlCompiler {
    @Override public CompiledFile compile(HtmlRegister registry, ParsedFile file, List<CssRuleList> styles, CompiledFile previous) {
        File old = previous instanceof File f && f.path().equals(file.path()) ? f : null;
        if (old != null && old.features().equals(file.features()) && old.cssLists().equals(styles)) return old;
        return new Build(registry, file, old).compile(List.copyOf(styles));
    }

    private record Event(String key, String body, List<String> params) {}

    private static final class Build {
        final HtmlRegister registry;
        final ParsedFile file;
        final File old;
        final Map<String, String> aliases = new HashMap<>();
        final Map<String, Integer> counters = new HashMap<>();
        final TemplateIndex<String, CompiledTree> templates = new TemplateIndex<>();
        final List<LuaEventSource> events = new ArrayList<>();
        final Map<Event, Deque<LuaEventSource>> available = new HashMap<>();

        Build(HtmlRegister registry, ParsedFile file, File old) {
            this.registry = registry;
            this.file = file;
            this.old = old;
            for (var item : file.importDeclarations()) {
                if (item.kind() == HtmlImport.Kind.HTML && !item.alias().isBlank())
                    aliases.put(item.alias().toLowerCase(Locale.ROOT), item.path());
            }
            if (old != null) for (var event : old.eventSources()) {
                available.computeIfAbsent(new Event(event.eventKey(), event.body(), event.params()),
                        ignored -> new ArrayDeque<>()).add(event);
            }
        }

        File compile(List<CssRuleList> styles) {
            if (file.template().scopeBoundary()) throw new IllegalArgumentException("template 根不能声明分域属性 " + file.path());
            boolean sameImports = old != null && file.features().imports().equals(old.features().imports());
            CompiledTree main;
            TemplateTable<String, CompiledTree> table;
            if (sameImports && file.features().template().equals(old.features().template())) {
                main = old.mainTemplate();
                table = old.templates();
                events.addAll(old.eventSources());
            } else {
                main = tree("", file.template());
                templates.freeze();
                table = templates;
            }
            LuaFileDetail.Source script;
            try { script = HtmlFileNodeFactory.lua(file); }
            catch (IOException ex) { throw new UncheckedIOException(ex); }
            var source = new StringBuilder(script.source());
            for (var event : events) {
                source.append("\n_ENV[\"").append(event.functionKey()).append("\"] = function(");
                for (String param : event.params()) source.append(param).append(", ");
                source.append("...)\n").append(event.body()).append("\nend\n");
            }
            var input = new Input(source.toString(), script.imports());
            boolean sameCss = old != null && old.cssLists().equals(styles);
            return new File(file.path(), file.features(), file.parameterKeys(), main, table,
                    sameImports ? old.importStamp() : revision(),
                    old != null && old.templates().keys().equals(table.keys()) ? old.treeStamp() : revision(),
                    sameCss ? old.cssStamp() : revision(), old != null && input.equals(old.luaInput()) ? old.luaStamp() : revision(),
                    input, sameCss ? old.cssLists() : styles, List.copyOf(events), old == null ? new Publication<>() : old.updates());
        }

        Tree tree(String name, ElementData host) {
            var signature = new StringBuilder();
            var prev = old == null ? null : (Tree) old.template(name);
            var changes = new Changes(prev == null ? null : prev.stamp());
            var nodes = nodes(host.children(), signature, prev == null ? List.of() : prev.nodes(), changes);
            var feature = ContentFeature.of(signature.toString());
            String key = file.path() + (name.isEmpty() ? "" : "::" + name);
            if (prev != null && prev.key().equals(key) && feature.equals(prev.feature()) && prev.nodes() == nodes) return prev;
            return new Tree(key, revision(), feature, nodes, prev == null ? new Publication<>() : prev.updates(), changes);
        }

        List<CompiledTree.Node> nodes(List<ContentNode> children, StringBuilder signature,
                                      List<CompiledTree.Node> previous, Changes changes) {
            boolean equal = previous.size() == children.size();
            if (!equal) changes.reorder = true;
            var siblings = new LinkedHashMap<NodeKey,Deque<Declaration>>();
            for (var item : previous) siblings.computeIfAbsent(item.matchKey(), ignored -> new ArrayDeque<>()).add((Declaration) item);
            var result = new ArrayList<CompiledTree.Node>();
            for (var node : children) {
                ElementData el = node instanceof ElementData element ? element : null;
                String tag = el == null ? "text" : el.tag();
                var attrs = el == null ? Map.of("text", ((TextData) node).text()) : el.attrs();
                String path = tag.equals("import") ? attrs.getOrDefault("path", "") : aliases.getOrDefault(tag, "");
                Component component = registry.component(path.isEmpty() ? tag : "import");
                if (component == null) throw new IllegalArgumentException(file.path() + " 未注册 HTML 组件 " + tag);
                var classes = new LinkedHashSet<>(Arrays.asList(attrs.getOrDefault("class", "").trim().split("\\s+")));
                classes.remove("");
                var key = new NodeKey(tag, attrs.getOrDefault("id", ""), classes);
                var reuse = siblings.get(key);
                var prior = reuse == null ? null : reuse.pollFirst();
                if (prior != null && prior.component() != component) prior = null;
                if (prior == null || result.size() >= previous.size() || previous.get(result.size()) != prior) {
                    changes.reorder = true;
                    equal = false;
                }
                var handlers = new LinkedHashMap<String, LuaEventSource>();
                attrs.forEach((name, body) -> {
                    var info = registry.registration(HtmlRegister.Domain.EVENT, name);
                    if (info == null || body.isBlank()) return;
                    var candidates = available.get(new Event(name, body, info.params()));
                    var event = candidates == null || candidates.isEmpty()
                            ? new LuaEventSource(name, body, info.params()) : candidates.removeFirst();
                    events.add(event);
                    handlers.put(name, event);
                });
                var id = el == null ? "" : el.scopeId();
                Tree content = null;
                List<CompiledTree.Node> nested = List.of();
                signature.append('<').append(tag).append(path).append(attrs).append(id);
                if (el != null) {
                    signature.append(el.watchExpressions());
                    if (el.scopeBoundary() || !path.isEmpty()) {
                        String position = tag + ":" + (counters.merge(tag, 1, Integer::sum) - 1);
                        String name = id.isEmpty() ? position : "@" + id;
                        if (templates.contains(name)) throw new IllegalArgumentException("重复的 scope " + name);
                        templates.put(position, null);
                        if (!id.isEmpty()) templates.put(name, null);
                        content = tree(name, el);
                        templates.put(position, content);
                        if (!id.isEmpty()) templates.put(name, content);
                        signature.append(content.key()).append(content.feature().digest());
                    } else nested = nodes(el.children(), signature, prior == null ? List.of() : prior.children(), changes);
                }
                signature.append('>');
                Map<String,String> expressions = el == null ? Map.of() : el.watchExpressions();
                boolean sameScope = prior != null && prior.scopeId().equals(id) && prior.importPath().equals(path)
                        && prior.expressions().equals(expressions) && (prior.content() == null) == (content == null);
                if (!sameScope) changes.reorder = true;
                if (sameScope && prior.children() == nested && prior.content() == content
                        && prior.data().equals(attrs) && prior.events().equals(handlers)) {
                    result.add(prior);
                } else {
                    var next = new Declaration(key, component, path, attrs, nested, Map.copyOf(handlers), content, id,
                            sameScope ? prior.watchFactories() : el == null ? Map.of() : el.watchFactories(), expressions);
                    if (!changes.reorder) changes.items.add(new Edit(new java.lang.ref.WeakReference<>(prior), next));
                    result.add(next);
                    equal = false;
                }
            }
            return equal ? previous : List.copyOf(result);
        }
    }

    // 文件解析期间记录直接差异。弱引用不让最新的模板永久保留全部历史版本。
    record Edit(java.lang.ref.WeakReference<CompiledTree.Node> old, CompiledTree.Node next) {}
    static final class Changes {
        final Stamp base;
        final List<Edit> items = new ArrayList<>();
        boolean reorder;
        Changes(Stamp base) { this.base = base; }
    }

    static Map<String,String> expressions(CompiledTree.Node node) {
        return node instanceof Declaration d ? d.expressions : Map.of();
    }

    private record Declaration(NodeKey matchKey, Component component, String importPath, Map<String,String> data,
                               List<CompiledTree.Node> children, Map<String,LuaEventSource> events, CompiledTree content,
                               String scopeId, Map<String,NodeWatch.Factory> watchFactories,
                               Map<String,String> expressions) implements CompiledTree.Node {
        public String templateKey() { return content == null ? "" : content.key(); }
    }
    private record Input(String source, Map<String, String> imports) implements LuaFileDetail.Source {}

    record Tree(String key, Stamp stamp, ContentFeature feature, List<Node> nodes,
                Publication<CompiledTree> updates, Changes changes) implements CompiledTree {
        public RenderRoot.Draft newRoot(long generation, HtmlLua lua, List<CssRuleList> css) {
            return new SimpleRenderRoot(generation, this, lua, css);
        }
        public NotificationToken<CompiledTree> subscribe(Consumer<? super CompiledTree> listener) { return updates.subscribe(listener); }
        public void notifySubscribers() { updates.broadcast(); }
    }

    record File(String path, FileFeatures features, Set<String> parameterKeys, CompiledTree mainTemplate,
                TemplateTable<String,CompiledTree> templates, Stamp importStamp, Stamp treeStamp, Stamp cssStamp,
                Stamp luaStamp, LuaFileDetail.Source luaInput, List<CssRuleList> cssLists, List<LuaEventSource> eventSources,
                Publication<CompiledFile> updates) implements CompiledFile, HtmlFileDetail, CssFileDetail {
        public List<CssRuleList> cssRuleLists() { return cssLists; }
        public CompiledTree template(String key) { return key.isEmpty() ? mainTemplate : templates.get(key); }
        public String luaSource() { return luaInput.source(); }
        public LuaCodePage codePage(LuaRuntime runtime) {
            return runtime.library().exists(path) ? runtime.library().load(path) : null;
        }
        public NotificationToken<CompiledFile> subscribe(Consumer<? super CompiledFile> listener) { return updates.subscribe(listener); }
        public void notifySubscribers() { updates.broadcast(); }
    }
}
