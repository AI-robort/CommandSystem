package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.util.file_web.FileWebRuntime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** 按调用方的原标记记录整组文件的交付进度。只有调用方显式确认时才尝试置净。 */
final class FileSubscriptions {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileSubscriptions.class);

    private static final class Watch {
        final FileSource source;
        final BooleanSupplier valid;
        int pending;
        boolean lastFailed;
        FileSource.Identity identity;
        // 原文与处理结果共用监听，分别记录交付进度。
        final Map<String, Long> delivered = new HashMap<>();
        Graph deliveredGraph;

        Watch(FileSource source, BooleanSupplier valid) {
            this.source = source;
            this.valid = valid;
        }
    }

    /** 同一代次也可能发生多轮刷新。较早的异步结果不能替新一轮确认。 */
    private final class Graph implements FileWebRuntime.Graph {
        final WeakReference<DirtyMarkTransfer> mark;
        final BooleanSupplier valid;
        final long generation;
        int pending;
        boolean delivered;
        boolean failed;
        boolean published;

        Graph(DirtyMarkTransfer dirty, BooleanSupplier valid) {
            mark = new WeakReference<>(dirty);
            this.valid = valid;
            generation = DirtyMarkTransfer.Link.generation(dirty);
        }

        @Override
        public boolean current() {
            synchronized (FileSubscriptions.this) {
                DirtyMarkTransfer dirty = mark.get();
                return dirty != null && graphs.get(dirty) == this && valid.getAsBoolean()
                        && generation == DirtyMarkTransfer.Link.generation(dirty);
            }
        }

        @Override
        public boolean published() {
            synchronized (FileSubscriptions.this) {
                if (pending != 0 || !delivered || failed || !current()) return false;
                published = true;
                return true;
            }
        }
    }

    private record Read(Watch watch, Graph graph, long generation, String processor) {}

    private final Map<DirtyMarkTransfer, Map<String, Watch>> groups = new WeakHashMap<>();
    private final Map<DirtyMarkTransfer, Graph> graphs = new WeakHashMap<>();

    synchronized FileWebRuntime.Graph beginGraph(DirtyMarkTransfer dirty, BooleanSupplier valid) {
        if (!valid.getAsBoolean()) throw new SecurityException("文件根已切换");
        Graph graph = new Graph(dirty, valid);
        graphs.put(dirty, graph);
        return graph;
    }

    <S, T> CompletionStage<T> read(String key, String processor, DirtyMarkTransfer dirty, BooleanSupplier valid,
                                   FileSource source, BooleanSupplier cancelled, Supplier<CompletionStage<S>> call,
                                   Function<S, T> convert) {
        if (dirty == null) return call.get().thenApply(value -> checked(convert.apply(checked(value, valid)), valid));

        var reference = new WeakReference<>(dirty);
        Read read = begin(key, processor, dirty, source, valid);
        try {
            return call.get().handle((value, failure) -> {
                boolean delivered = false;
                try {
                    if (failure instanceof CompletionException wrapped) throw wrapped;
                    if (failure != null) throw new CompletionException(failure);
                    T result = checked(convert.apply(checked(value, valid)), valid);
                    delivered = !cancelled.getAsBoolean();
                    return result;
                } finally {
                    // 用原文记录实际文件身份，处理方法成功之后才确认本轮交付。
                    finish(key, reference.get(), read, value, delivered);
                }
            });
        } catch (RuntimeException | Error failure) {
            finish(key, dirty, read, null, false);
            throw failure;
        }
    }

    private static <T> T checked(T value, BooleanSupplier valid) {
        if (!valid.getAsBoolean()) throw new SecurityException("文件读取绑定已失效");
        return Objects.requireNonNull(value, "文件来源返回了空引用");
    }

    private synchronized Read begin(String key, String processor, DirtyMarkTransfer dirty,
                                    FileSource source, BooleanSupplier valid) {
        if (!valid.getAsBoolean()) throw new SecurityException("文件读取绑定已失效");
        Map<String, Watch> group = groups.computeIfAbsent(dirty, ignored -> new HashMap<>());
        Watch watch = group.get(key);
        if (watch == null || !watch.valid.getAsBoolean()) {
            watch = new Watch(source, valid);
            group.put(key, watch);
        }
        watch.pending++;
        Graph graph = graphs.get(dirty);
        if (graph != null) graph.pending++;
        return new Read(watch, graph, DirtyMarkTransfer.Link.generation(dirty), processor);
    }

    private void finish(String key, DirtyMarkTransfer dirty, Read read, Object value, boolean success) {
        Watch watch = read.watch;
        synchronized (this) {
            Map<String, Watch> group = groups.get(dirty);
            boolean attached = group != null && group.get(key) == watch;
            if (read.graph != null) {
                read.graph.pending--;
                if (attached && success) read.graph.delivered = true;
                else read.graph.failed = true;
            }
            if (!attached) return;
            watch.pending--;
            if (graphs.get(dirty) == read.graph) {
                // 失败保留已有监听，但本次不能拿上次交付的版本来置净。
                watch.lastFailed = !success;
                if (success) {
                    if (value instanceof FileSource.Snapshot file) watch.identity = file.identity();
                    watch.delivered.put(read.processor, read.generation);
                } else {
                    // 首次失败的读取没有加入订阅，不能阻止已有订阅下一轮的确认。
                    watch.delivered.replace(read.processor, -1L);
                }
                watch.deliveredGraph = read.graph;
            }
            if (watch.pending != 0 || !watch.delivered.isEmpty()) return;
            group.remove(key);
            if (group.isEmpty()) {
                groups.remove(dirty);
                // 首次读取即失败时没有根订阅，原标记应可重新用于普通读取。
                graphs.remove(dirty, read.graph);
            }
        }
        detach(watch, internal(key), dirty);
    }

    synchronized boolean confirm(DirtyMarkTransfer dirty) {
        Map<String, Watch> group = groups.get(dirty);
        if (group == null || group.isEmpty()) return false;
        Graph graph = graphs.get(dirty);
        long generation = DirtyMarkTransfer.Link.generation(dirty);
        // 先前已取消的轮次可以仍在等待底层文件。它不能阻止本轮确认，也不能改写本轮交付。
        if (graph != null && (!graph.published || graph.pending != 0 || graph.failed || !graph.current())) return false;
        for (Watch watch : group.values()) {
            if ((graph == null && watch.pending != 0) || watch.lastFailed || watch.deliveredGraph != graph
                    || !watch.valid.getAsBoolean()) return false;
            for (long delivered : watch.delivered.values()) if (delivered != generation) return false;
        }
        return DirtyMarkTransfer.Link.confirm(dirty, generation);
    }

    synchronized boolean listening(String module) {
        String prefix = module + ":";
        for (var group : groups.values()) {
            for (var entry : group.entrySet()) {
                if (entry.getKey().startsWith(prefix) && entry.getValue().valid.getAsBoolean()) return true;
            }
        }
        return false;
    }

    void unwatch(String key, DirtyMarkTransfer dirty, BooleanSupplier valid) {
        Watch watch;
        synchronized (this) {
            if (!valid.getAsBoolean()) return;
            Map<String, Watch> group = groups.get(dirty);
            if (group == null) {
                graphs.remove(dirty);
                return;
            }
            if ((watch = group.remove(key)) == null) return;
            // 来源按实际文件和原标记去重。还有路径别名时，只撤销本地的这一条登记。
            if (watch.identity != null) {
                for (Watch remaining : group.values()) {
                    if (remaining.source == watch.source && remaining.identity == watch.identity) return;
                }
            }
            if (group.isEmpty()) {
                groups.remove(dirty);
                graphs.remove(dirty);
            }
        }
        watch.source.unwatchFile(internal(key), dirty);
    }

    /** 关闭或切换绑定时主动解除监听，调用来源时不持有登记表的锁。 */
    void removeExpired() {
        var removals = new ArrayList<Runnable>();
        synchronized (this) {
            graphs.values().removeIf(graph -> !graph.valid.getAsBoolean());
            groups.forEach((dirty, group) -> group.entrySet().removeIf(entry -> {
                Watch watch = entry.getValue();
                if (watch.valid.getAsBoolean()) return false;
                String internal = internal(entry.getKey());
                removals.add(() -> detach(watch, internal, dirty));
                return true;
            }));
            groups.values().removeIf(Map::isEmpty);
        }
        removals.forEach(Runnable::run);
    }

    private static void detach(Watch watch, String internal, DirtyMarkTransfer dirty) {
        try {
            watch.source.unwatchFile(internal, dirty);
        } catch (RuntimeException failure) {
            LOGGER.warn("解除失效文件监听失败 {}", internal, failure);
        }
    }

    private static String internal(String key) {
        return key.substring(key.indexOf(':') + 1);
    }
}
