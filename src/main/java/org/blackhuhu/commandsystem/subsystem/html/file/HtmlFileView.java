package org.blackhuhu.commandsystem.subsystem.html.file;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFile;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.subsystem.file_web.LuaFileView;
import org.blackhuhu.commandsystem.subsystem.file_web.LuaWebParser;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.function.Function;

/** 一份授权视图中的 HTML 根。所有跨文件引用都从同一视图取回，不递归展开目标。 */
final class HtmlFileView extends LuaFileView implements FileRoot {
    private final HtmlDocument document;
    private final Function<String, FileWebImport> resolve;
    private final Lazy<List<FileNode>> roots;
    private final Lazy<List<Style>> styles;
    private final Lazy<List<Script>> scripts;
    private final Lazy<Code> code = Lazy.of(this::assemble);

    private record Code(String source, Map<String, LuaFile> imports) {}

    HtmlFileView(HtmlDocument document, FileWebImport file, Function<String, FileWebImport> resolve) {
        super(file);
        this.document = document;
        this.resolve = resolve;
        roots = Lazy.of(() -> nodes(document.roots(), null));
        styles = Lazy.of(() -> document.styles().stream().map(this::style).toList());
        scripts = Lazy.of(() -> document.scripts().stream().map(this::script).toList());
    }

    @Override public String getPath() { return path(); }
    EmbeddingFactory loader() { check(); return document.onLoad(); }
    @Override protected String source() { return code.get().source; }
    @Override protected Map<String, LuaFile> dependencies() { return code.get().imports; }
    @Override public List<FileNode> getRoots() { check(); return roots.get(); }
    @Override public List<Style> getStyles() { check(); return styles.get(); }
    @Override public List<Script> getScripts() { check(); return scripts.get(); }

    private Style style(HtmlDocument.Block block) {
        if (block.path().isEmpty()) {
            var imports = block.imports().stream().map(item -> resolve.apply(item.path())).toList();
            return new Style(this, block.source(), imports);
        }
        var css = resolve.apply(block.path());
        return new Style(css, css.data().get("content").orElseThrow().toJava(String.class), css.children());
    }

    private Script script(HtmlDocument.Block block) {
        var aliases = new LinkedHashMap<String, FileWebImport>();
        if (block.path().isEmpty()) {
            for (var entry : block.imports()) aliases.put(entry.nickname(), resolve.apply(entry.path()));
            return new Script(this, "", block.source(), Collections.unmodifiableMap(aliases));
        }
        var lua = (LuaFile) resolve.apply(block.path());
        aliases.putAll(lua.getLuaImports());
        return new Script(lua, block.alias(), lua.getLuaSource(),
                Collections.unmodifiableMap(aliases));
    }

    /** 具名外部脚本是独立子页；无别名的脚本按声明顺序并入本页，依赖保持原文件的基准目录。 */
    private Code assemble() {
        var source = new StringBuilder();
        var imports = new LinkedHashMap<String, LuaFile>();
        for (var script : getScripts()) {
            if (!script.alias().isEmpty()) {
                link(imports, script.alias(), script.origin());
            } else {
                source.append(script.source()).append('\n');
                script.imports().forEach((alias, child) -> link(imports, alias, child));
            }
        }
        return new Code(LuaWebParser.withFunctions(source.toString(), document.functions()),
                Collections.unmodifiableMap(imports));
    }

    private static void link(Map<String, LuaFile> imports, String key, FileWebImport target) {
        var old = imports.putIfAbsent(key, (LuaFile) target);
        if (old != null && old != target) throw new IllegalArgumentException("页面脚本导入冲突 " + key);
    }

    static Map<String, EmbeddingFactory> factories(FileNode file) {
        if (!(file instanceof Node node)) return Map.of();
        node.getRoot();
        return node.tag.factories();
    }

    private List<FileNode> nodes(List<HtmlDocument.Tag> tags, FileNode parent) {
        return tags.stream().<FileNode>map(tag -> new Node(tag, parent)).toList();
    }

    private final class Node implements FileNode {
        private final HtmlDocument.Tag tag;
        private final FileNode parent;
        private final Lazy<List<FileNode>> children;

        Node(HtmlDocument.Tag tag, FileNode parent) {
            this.tag = tag;
            this.parent = parent;
            children = Lazy.of(() -> nodes(tag.children(), this));
        }

        @Override public FileRoot getRoot() { check(); return HtmlFileView.this; }
        @Override public String getTag() { check(); return tag.name(); }
        @Override public Map<String, String> getAttributes() { check(); return tag.attributes(); }
        @Override public Map<String, String> getLuaBindings() { check(); return tag.bindings(); }
        @Override public Optional<FileNode> getParent() { check(); return Optional.ofNullable(parent); }
        @Override public List<FileNode> children() { check(); return children.get(); }

        @Override public Optional<FileRoot> getImport() {
            check();
            String alias = document.aliases().get(tag.name());
            if (tag.reference().isEmpty() && alias == null) return Optional.empty();
            var target = tag.reference().isEmpty() ? getNickname(alias).orElseThrow() : resolve.apply(tag.reference());
            if (target instanceof FileRoot root) return Optional.of(root);
            throw new IllegalStateException("HTML 导入未提供文件根 " + target.path());
        }

        @Override public DataObject getRenderData() {
            check();
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(tag.values());
        }

        // 文件阶段只准备声明。样式表匹配和组件实例化尚未产生可执行项。
        @Override public List<RenderFunction> getRenderMethods() { check(); return List.of(); }
        @Override public SequencedMap<String, LayoutMethod> getLayoutMethods() {
            check();
            return Collections.emptySortedMap();
        }
    }
}
