package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.RenderCache;
import org.blackhuhu.commandsystem.api.sub_system.file_web.*;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.*;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.auto_register.file_web.HtmlFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.backend.lua.EmbeddedLua;

import java.util.*;

/** 一个 HTML 模块共享已编译的文件。导入按声明路径解析，宿主的依赖图只持有到页面归还。 */
public final class HtmlDocuments {
    private final Map<WebNode<?>,CompiledFile> versions = new WeakHashMap<>();
    private final HtmlCompiler compiler = new SimpleHtmlCompiler();

    record Document(WebNode<?> node, CompiledFile file, Map<String,Document> imports) {}
    record Graph(Document main, Map<String,Document> files) {
        Map<String,LuaCodePage> load(EmbeddedLua.Batch batch, DirtyMarkTransfer dirty) {
            var pages = new HashMap<String,LuaCodePage>();
            for (var doc : files.values()) {
                pages.put(doc.file.path(), batch.load(doc.node, doc.file.luaInput(), dirty));
            }
            return pages;
        }
    }

    /** 编译后静态数据和文件持有属于同一次后端构建。 */
    public record Asset(Graph graph, DirtyMarkTransfer mark) implements RenderCache.Snapshot<CompiledFile> {
        @Override public String path() { return data().path(); }
        @Override public CompiledFile data() { return graph.main.file; }
    }

    public Asset prepare(HtmlRegister registry, WebNode<?> entry, DirtyMarkTransfer dirty) {
        return new Asset(read(registry, entry, dirty), dirty);
    }

    synchronized Graph read(HtmlRegister registry, WebNode<?> entry, DirtyMarkTransfer dirty) {
        var files = new LinkedHashMap<String,Document>();
        var main = read(registry, entry, dirty, files, new HashSet<>());
        return new Graph(main, Collections.unmodifiableMap(files));
    }

    private Document read(HtmlRegister registry, WebNode<?> node, DirtyMarkTransfer dirty,
                          Map<String,Document> seen, Set<String> visiting) {
        if (seen.containsKey(node.path())) return seen.get(node.path());
        if (!visiting.add(node.path())) throw new IllegalArgumentException("循环引用 " + node.path());
        var raw = node.read(dirty);
        if (!(raw instanceof ImportWebNode.Snapshot<?> snapshot) || !(raw.data() instanceof ParsedFile file))
            throw new IllegalArgumentException("需要 HTML 文件节点 " + node.path());
        var imports = new LinkedHashMap<String,Document>();
        var styles = new ArrayList<CssRuleList>();
        for (var item : file.importDeclarations()) {
            if (item.kind() == HtmlImport.Kind.CSS) {
                styles.add((CssRuleList) snapshot.children().get(item.path()).read(dirty).data());
            }
        }
        for (var item : snapshot.children().entrySet()) {
            var target = item.getValue();
            if (target.path().toLowerCase(Locale.ROOT).endsWith(".html"))
                imports.put(item.getKey(), read(registry, target, dirty, seen, visiting));
        }
        visiting.remove(node.path());
        if (!file.styleSource().isBlank()) styles.add(HtmlFileNodeFactory.css(file));
        var compiled = compiler.compile(registry, file, styles, versions.get(node));
        var result = new Document(node, compiled, Map.copyOf(imports));
        seen.put(node.path(), result);
        return result;
    }

    void publish(Graph graph) {
        List<Runnable> notifications = new ArrayList<>();
        synchronized (this) {
            for (var doc : graph.files.values()) {
                var next = (SimpleHtmlCompiler.File) doc.file;
                var old = versions.put(doc.node, next);
                if (old == next) continue;
                if (next.updates().select(next)) notifications.add(next::notifySubscribers);
                var templates = new LinkedHashSet<>(next.templates().entries().values());
                templates.add(next.mainTemplate());
                for (var candidate : templates) {
                    var tree = (SimpleHtmlCompiler.Tree) candidate;
                    if (tree.updates().select(tree)) notifications.add(tree::notifySubscribers);
                }
                if (old != null) for (var entry : old.templates().entries().entrySet()) {
                    var tree = (SimpleHtmlCompiler.Tree) entry.getValue();
                    if (!next.templates().contains(entry.getKey()) && templates.stream().noneMatch(t ->
                            ((SimpleHtmlCompiler.Tree) t).updates() == tree.updates()) && tree.updates().select(null))
                        notifications.add(tree::notifySubscribers);
                }
            }
        }
        for (var notify : notifications) {
            try { notify.run(); }
            catch (RuntimeException error) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "HTML 更新通知失败", error);
            }
        }
    }
}
