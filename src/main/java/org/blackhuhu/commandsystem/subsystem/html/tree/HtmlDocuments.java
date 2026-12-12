package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.html.file.HtmlImport;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlFileNodeFactory;

import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 文件级静态成果仅在帧边界替换。旧帧、未轮到更新的其他页面都能继续使用旧快照。 */
final class HtmlDocuments {
    final ReentrantReadWriteLock lock;

    HtmlDocuments(Runnable afterRelease) {
        lock = new FrameLock(afterRelease);
    }

    // 外部也可用 RenderRoot.treeLock() 读完整快照。即使在该区间关闭最后一页，
    // 也要在解锁后回收，无需等待下次渲染或模块卸载。
    private static final class FrameLock extends ReentrantReadWriteLock {
        private final ReadLock read;
        private final WriteLock write;

        FrameLock(Runnable afterRelease) {
            super(true);
            read = new ReadLock(this) {
                @Override public void unlock() {
                    super.unlock();
                    if (getReadHoldCount() == 0 && !isWriteLockedByCurrentThread()) afterRelease.run();
                }
            };
            write = new WriteLock(this) {
                @Override public void unlock() {
                    super.unlock();
                    if (getReadHoldCount() == 0 && !isWriteLockedByCurrentThread()) afterRelease.run();
                }
            };
        }

        @Override public ReadLock readLock() { return read; }
        @Override public WriteLock writeLock() { return write; }
    }
    private final Map<WebNode<?>, Document> cache = new WeakHashMap<>();

    record Document(ParsedFile file, CompiledTree template, List<CssRuleList> styles,
                    Map<String, Document> imports) {
        boolean scripted() {
            return file instanceof LuaFileDetail script && (!script.source().isBlank() || !script.imports().isEmpty());
        }
        boolean sameStructure(Document other) {
            if (this == other) return true;
            if (other == null || template != other.template || scripted() != other.scripted()
                    || !file.parameterKeys().equals(other.file.parameterKeys()) || !imports.keySet().equals(other.imports.keySet())) return false;
            for (var entry : imports.entrySet()) {
                if (!entry.getValue().sameStructure(other.imports.get(entry.getKey()))) return false;
            }
            return true;
        }
    }

    Document read(WebNode<ParsedFile> entry, DirtyMarkTransfer dirty) {
        if (!lock.isWriteLockedByCurrentThread()) throw new IllegalStateException("文件装载需要写锁");
        return load(entry, entry.read(dirty), new IdentityHashMap<>(), new HashSet<>());
    }

    private Document load(WebNode<?> node, WebNode.Snapshot<?> raw, Map<WebNode<?>, Document> seen, Set<String> path) {
        if (seen.containsKey(node)) return seen.get(node);
        if (!path.add(node.path())) throw new IllegalArgumentException("循环 HTML 导入 " + node.path());
        if (!(raw instanceof ImportWebNode.Snapshot<?> snapshot) || !(raw.data() instanceof ParsedFile file)) {
            throw new IllegalArgumentException("HTML 文件需要可导入的解析节点 " + node.path());
        }
        var imports = new LinkedHashMap<String, Document>();
        var css = new ArrayList<CssRuleList>();
        for (var item : file.importDeclarations()) {
            if (item.kind() == HtmlImport.Kind.CSS) {
                css.add((CssRuleList) snapshot.children().get(item.path()).read().data());
            }
        }
        for (var item : snapshot.children().entrySet()) {
            WebNode<?> target = item.getValue();
            if (target.path().toLowerCase(Locale.ROOT).endsWith(".html")) {
                imports.put(item.getKey(), load(target, target.read(), seen, path));
            }
        }
        path.remove(node.path());
        Document old = cache.get(node);
        boolean reuse = old != null && file.template().equals(old.file.template())
                && aliases(file).equals(aliases(old.file));
        CompiledTree template = reuse ? old.template : new SimpleHtmlCompiler(file).compile(file.template());
        if (!file.styleSource().isBlank()) css.add(HtmlFileNodeFactory.css(file));
        Document result = old != null && old.file == file && old.styles.equals(css) && old.imports.equals(imports)
                ? old : new Document(file, template, List.copyOf(css), Map.copyOf(imports));
        cache.put(node, result);
        seen.put(node, result);
        return result;
    }

    private static List<HtmlImport> aliases(ParsedFile file) {
        return file.importDeclarations().stream().filter(i -> i.kind() == HtmlImport.Kind.HTML).toList();
    }
}
