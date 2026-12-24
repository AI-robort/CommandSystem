package org.blackhuhu.commandsystem.database.file_web;

import org.blackhuhu.commandsystem.api.database.file.FileWebDocumentParser;
import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.database.file.FileWebParser.Import;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** 一次完整发布的依赖图。不同根可以共用同代文件，反向边只在各自的图内建立。 */
final class WebGraph extends WebGraphCache.Version {
    static final class File extends WebGraphCache.Version {
        final DataObject data;
        final List<Import> declarations;
        final FileWebDocumentParser.Document document;

        File(WebPath path, WebGraphCache.Signal signal, DataObject data, FileWebParser parser) throws IOException {
            super(path, signal);
            document = parser instanceof FileWebDocumentParser typed ? typed.parseDocument(data) : null;
            declarations = List.copyOf(document == null ? parser.parse(data) : document.imports());
            this.data = data.copy();
        }
    }

    record Node(File file, List<String> imports, List<WebPath> parents, List<WebPath> children,
                Map<String, WebPath> nicknames, Map<String, WebPath> references) {}

    private static final class Draft {
        File file;
        final LinkedHashSet<WebPath> parents = new LinkedHashSet<>();
        final LinkedHashSet<WebPath> children = new LinkedHashSet<>();
        final Map<String, WebPath> names = new LinkedHashMap<>();
        final Map<String, WebPath> references = new LinkedHashMap<>();

        Node freeze() {
            return new Node(file, file.declarations.stream().map(Import::path).toList(),
                    List.copyOf(parents), List.copyOf(children), Map.copyOf(names), Map.copyOf(references));
        }
    }

    final Map<WebPath, Node> nodes;
    // 共享代码库可保活这个版本并判断是否过期，无需保存某个玩家的授权视图。
    final BooleanSupplier current = () -> !signal.dirty.isDirty();

    WebGraph(WebPath root, Function<WebPath, File> load) {
        super(root, new WebGraphCache.Signal());
        var drafts = new LinkedHashMap<WebPath, Draft>();
        var pending = new ArrayDeque<WebPath>();
        drafts.put(root, new Draft());
        pending.add(root);
        while (!pending.isEmpty()) {
            var path = pending.removeFirst();
            var current = drafts.get(path);
            current.file = load.apply(path);
            // 对每个可达文件只订阅一次。先登记再检查，避免漏掉构建期间的变化。
            current.file.signal.subscribe(signal.dirty);
            if (signal.dirty.isDirty()) throw new WebGraphCache.Failure("REAPPLY");
            for (var ref : current.file.declarations) {
                var target = path.relative(ref.path());
                var child = drafts.get(target);
                if (child == null) {
                    child = new Draft();
                    drafts.put(target, child);
                    pending.addLast(target);
                }
                current.children.add(target);
                child.parents.add(path);
                if (current.file.document != null) current.references.put(ref.path(), target);
                if (!ref.nickname().isEmpty()) {
                    var old = current.names.putIfAbsent(ref.nickname(), target);
                    if (old != null && !old.equals(target)) throw new WebGraphCache.Failure("DUPLICATE_ALIAS");
                }
            }
        }
        var ready = new LinkedHashMap<WebPath, Node>();
        drafts.forEach((path, draft) -> ready.put(path, draft.freeze()));
        nodes = Map.copyOf(ready);
    }
}
