package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.subsystem.html.lua.LuaEmbedding;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaPrivateFunctionTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.database.lua.LuaReads;
import org.blackhuhu.commandsystem.subsystem.file_web.LuaFileView;
import org.blackhuhu.commandsystem.subsystem.html.file.EmbeddingFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** 一次文件展开独享一个 Ref。模板内普通节点共用它，导入的每个实例各自申请。 */
final class PageScript implements AutoCloseable {
    private final HtmlPage owner;
    private final luaRef ref;
    private volatile boolean closed;

    private PageScript(HtmlPage owner, luaRef ref) {
        this.owner = owner;
        this.ref = ref;
    }

    /** 仅更新线程等待签发。中断和关闭后才到达的独占实例也须释放。 */
    static PageScript open(HtmlPage owner, PageSource files, FileRoot file, PageScript prior)
            throws InterruptedException, ExecutionException {
        String path = ((LuaFileView) file).address();
        var previous = prior == null ? null : prior.ref;
        var read = files.script.apply(path, previous).get("read", null);
        DataObject result;
        try {
            result = read.toCompletableFuture().get();
        } catch (InterruptedException cancelled) {
            read.thenAccept(reply -> reply.get("ref").ifPresent(field -> {
                var late = field.toJava(luaRef.class);
                if (late != previous) late.destroy();
            }));
            throw cancelled;
        }
        var code = result.get("errorCode");
        if (code.isPresent()) throw new IllegalArgumentException(path + " " + code.get().toJava(String.class)
                + " " + result.get("detail").map(v -> v.toJava(String.class)).orElse(""));
        var ref = result.get("ref").orElseThrow().toJava(luaRef.class);
        if (ref == previous) return prior;
        try {
            if (owner.sender != null)
                result.get("functions").orElseThrow().toJava(LuaPrivateFunctionTable.class).put("mail.send", owner.sender);
            return new PageScript(owner, ref);
        } catch (RuntimeException failed) {
            ref.destroy();
            throw failed;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        ref.destroy();
    }

    /** 加载结果和本次实际读取的桥一起发布。旧快照在新一批成功前仍可用。 */
    record Load(PageScript script, EmbeddingFactory factory, DataObject arguments, DataObject data,
                DirtyMarkTransfer fields, List<PermissionBridge> queries) {
        boolean dirty() {
            if (fields.isDirty()) return true;
            for (var query : queries) if (query.getDirtyMark().getAsBoolean()) return true;
            return false;
        }
    }

    Load load(EmbeddingFactory factory, ScopeData scope, Load previous) throws InterruptedException, ExecutionException {
        var input = factory.usesInput() ? scope.arguments() : new org.blackhuhu.commandsystem.util.data_object.DataObject();
        if (previous != null && previous.script == this && previous.factory == factory
                && !previous.dirty() && NodeData.sameFields(previous.arguments, input)) return previous;
        var queries = new ArrayList<PermissionBridge>();
        var fields = new DirtyMarkTransfer();
        var values = LuaReads.load(ref, fields, queries::add, () -> factory.bind(ref).call(input));
        if (closed || owner.isClosed()) throw new IllegalStateException("页面已释放");
        var result = values.isEmpty() || values.getFirst().current().isNull()
                ? new org.blackhuhu.commandsystem.util.data_object.DataObject()
                : values.getFirst().toJava(DataObject.class);
        return new Load(this, factory, input, NodeData.snapshot(result), fields, List.copyOf(queries));
    }

    /** 节点移除时单独废弃该处绑定，不影响同文件的兄弟节点。 */
    final class Bindings implements AutoCloseable {
        private final long nodeId;
        private final Map<String, EmbeddingFactory> factories;
        private final Map<String, Style> styles = new LinkedHashMap<>();
        final Map<String, LuaEmbedding> events;
        private volatile boolean removed;

        Bindings(long nodeId, Map<String, EmbeddingFactory> factories) {
            this.nodeId = nodeId;
            this.factories = factories;
            var handlers = new LinkedHashMap<String, LuaEmbedding>();
            factories.forEach((name, factory) -> {
                var method = factory.bind(ref);
                if (factory.style()) {
                    String key = name.toLowerCase(Locale.ROOT);
                    styles.put(key, new Style(key, factory, method));
                }
                else handlers.put(name, data -> {
                    if (!active()) return CompletableFuture.failedStage(new IllegalStateException("HTML 嵌入已经失效"));
                    return method.call(data).whenComplete((reply, failure) -> {
                        if (closed || owner.isClosed()) return;
                        if (failure != null && !removed) owner.scriptError(failure);
                    });
                });
            });
            events = Collections.unmodifiableMap(handlers);
        }

        boolean active() { return !removed && !closed && !owner.isClosed() && !ref.isDestroyed(); }
        boolean compatible(PageScript script, Map<String, EmbeddingFactory> next) {
            return script == PageScript.this && factories.equals(next);
        }

        void index(InputIndex inputs) {
            styles.forEach((key, style) -> inputs.style(nodeId, key, style.variable, style.withData));
        }

        Map<String, String> resolve(ScopeData scope, Set<String> dirty, Map<String, String> published)
                throws InterruptedException, ExecutionException {
            if (styles.isEmpty() || dirty != null && dirty.isEmpty()) return published;
            var result = new LinkedHashMap<String, String>();
            for (var entry : styles.entrySet()) {
                String key = entry.getKey();
                String value = dirty == null || dirty.contains(key) ? entry.getValue().read(scope) : published.get(key);
                if (value != null) result.put(key, value);
            }
            return published.equals(result) ? published : Collections.unmodifiableMap(result);
        }

        @Override public void close() { removed = true; }

        /** 只由串行更新帧读写缓存。通知先置脏再请求新版本，不在回调或绘制帧中执行 Lua。 */
        private final class Style {
            final String key;
            final String variable;
            final boolean withData;
            final LuaEmbedding method;
            volatile Read read;
            DataObject input;
            boolean ready;
            String cached;

            /** 每次求值只保留本次实际经过的分支。旧订阅即使尚未被回收也不能再触发刷新。 */
            private final class Read {
                final DirtyMarkTransfer dirty = new DirtyMarkTransfer(() -> {
                    if (read == this && !removed && !closed) owner.scriptChanged(nodeId, key, Bindings.this);
                });
            }

            Style(String key, EmbeddingFactory factory, LuaEmbedding method) {
                this.key = key;
                variable = factory.variable();
                this.method = method;
                withData = factory.usesInput();
            }

            String read(ScopeData scope) throws InterruptedException, ExecutionException {
                DataObject next = withData ? scope.arguments() : null;
                if (!ready || read.dirty.isDirty() || next != null && !NodeData.sameFields(next, input)) {
                    ready = false;
                    read = new Read();
                    var args = next == null ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : next;
                    var values = LuaReads.evaluate(ref, read.dirty, () -> method.call(args));
                    cached = values.isEmpty() ? null : scalar(values.getFirst());
                    input = next;
                    ready = true;
                }
                if (cached != null || variable == null) return cached;
                return scope.find(variable).map(Style::scalar).orElse(null);
            }

            private static String scalar(ValueContainer value) {
                if (value.current().isNull()) return null;
                Object raw = value.toJava(Object.class);
                if (raw instanceof String || raw instanceof Boolean || raw instanceof Number) return raw.toString();
                throw new IllegalArgumentException("CSS 嵌入需要文本、数字、布尔值或 nil");
            }
        }
    }
}
