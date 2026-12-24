package org.blackhuhu.commandsystem.subsystem.html.file;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.function.Function;

/** 一份授权视图中的 HTML 根。所有跨文件引用都从同一视图取回，不递归展开目标。 */
final class HtmlFileView implements FileRoot {
    private final HtmlDocument document;
    private final FileWebImport file;
    private final Function<String, FileWebImport> resolve;
    private final Lazy<List<FileNode>> roots;
    private final Lazy<List<Style>> styles;
    private final Lazy<List<Script>> scripts;

    HtmlFileView(HtmlDocument document, FileWebImport file, Function<String, FileWebImport> resolve) {
        this.document = document;
        this.file = file;
        this.resolve = resolve;
        roots = Lazy.of(() -> nodes(document.roots(), null));
        styles = Lazy.of(() -> document.styles().stream().map(this::style).toList());
        scripts = Lazy.of(() -> document.scripts().stream().map(this::script).toList());
    }

    @Override public String path() { return file.path(); }
    @Override public String getPath() { return path(); }
    @Override public DataObject data() { return file.data(); }
    @Override public List<String> imports() { return file.imports(); }
    @Override public List<FileWebImport> parents() { return file.parents(); }
    @Override public List<FileWebImport> children() { return file.children(); }
    @Override public Optional<FileWebImport> getNickname(String name) { return file.getNickname(name); }

    // path() 与其他文件网入口共用授权检查，命中已构建的列表时也要检查。
    private void check() { file.path(); }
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
        var lua = resolve.apply(block.path());
        var data = lua.data();
        var imports = data.get("import").orElseThrow().toJava(DataObject.class);
        for (String alias : imports.values().keySet())
            aliases.put(alias, lua.getNickname(alias).orElseThrow());
        return new Script(lua, block.alias(), data.get("source").orElseThrow().toJava(String.class),
                Collections.unmodifiableMap(aliases));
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
