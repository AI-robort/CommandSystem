package org.blackhuhu.commandsystem.database.file_web;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** 只向本次申请暴露从入口可达的节点。保留完整版本，重新读取不会改动旧视图。 */
final class WebView implements FileWebHandle {
    private final WebGraph graph;
    private final BooleanSupplier valid;
    private final Map<WebPath, FileWebImport> nodes = new HashMap<>();

    WebView(WebGraph graph, BooleanSupplier valid) {
        this.graph = graph;
        this.valid = valid;
        graph.nodes.forEach((path, node) -> {
            var raw = new Node(path, node);
            var document = node.file().document;
            nodes.put(path, document == null ? raw : document.view(raw, raw::resolve));
        });
    }

    private void check() {
        if (!valid.getAsBoolean()) throw new IllegalStateException("文件网授权已失效");
    }

    BooleanSupplier revision() {
        check();
        return graph.current;
    }

    static String address(FileWebImport file) {
        var raw = (Node) file;
        raw.path(); // 先复核当前视图的授权。相对路径本身不包含包根和资源命名空间。
        var target = raw.node.file().path;
        return target.namespace().isEmpty() ? target.path() : target.handle() + ":" + target.request();
    }

    @Override public FileWebImport root() {
        check();
        return nodes.get(graph.path);
    }

    @Override public Optional<FileWebImport> node(String path) {
        check();
        try {
            return Optional.ofNullable(nodes.get(graph.path.relative(path)));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    @Override public Optional<DataObject> get(String path) { return node(path).map(FileWebImport::data); }

    private final class Node implements FileWebImport {
        private final String path;
        private final WebGraph.Node node;

        Node(WebPath path, WebGraph.Node node) {
            this.path = graph.path.describe(path);
            this.node = node;
        }

        private FileWebImport resolve(String reference) {
            check();
            var target = node.references().get(reference);
            if (target == null) throw new IllegalArgumentException("未声明的文件引用 " + reference);
            return nodes.get(target);
        }

        @Override public String path() { check(); return path; }
        @Override public DataObject data() { check(); return node.file().data.copy(); }
        @Override public List<String> imports() { check(); return node.imports(); }
        @Override public List<FileWebImport> parents() { check(); return node.parents().stream().map(nodes::get).toList(); }
        @Override public List<FileWebImport> children() { check(); return node.children().stream().map(nodes::get).toList(); }

        @Override public Optional<FileWebImport> getNickname(String name) {
            check();
            if (name == null || name.isEmpty()) return Optional.empty();
            return Optional.ofNullable(node.nicknames().get(name)).map(nodes::get);
        }
    }
}
