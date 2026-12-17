package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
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

        Watch(FileSource source, BooleanSupplier valid) {
            this.source = source;
            this.valid = valid;
        }
    }

    private record Read(Watch watch, long generation, String processor) {}

    private final Map<DirtyMarkTransfer, Map<String, Watch>> groups = new WeakHashMap<>();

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
        return new Read(watch, DirtyMarkTransfer.Link.generation(dirty), processor);
    }

    private void finish(String key, DirtyMarkTransfer dirty, Read read, Object value, boolean success) {
        Watch watch = read.watch;
        synchronized (this) {
            Map<String, Watch> group = groups.get(dirty);
            boolean attached = group != null && group.get(key) == watch;
            if (!attached) return;
            watch.pending--;
            // 失败保留已有监听，但本次不能拿上次交付的版本来置净。
            watch.lastFailed = !success;
            if (success) {
                if (value instanceof FileSource.Snapshot file) watch.identity = file.identity();
                watch.delivered.put(read.processor, read.generation);
            } else {
                // 首次失败的读取没有加入订阅，不能阻止已有订阅下一轮的确认。
                watch.delivered.replace(read.processor, -1L);
            }
            if (watch.pending != 0 || !watch.delivered.isEmpty()) return;
            group.remove(key);
            if (group.isEmpty()) {
                groups.remove(dirty);
            }
        }
        detach(watch, internal(key), dirty);
    }

    synchronized boolean confirm(DirtyMarkTransfer dirty) {
        Map<String, Watch> group = groups.get(dirty);
        if (group == null || group.isEmpty()) return false;
        long generation = DirtyMarkTransfer.Link.generation(dirty);
        for (Watch watch : group.values()) {
            if (watch.pending != 0 || watch.lastFailed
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
            }
        }
        watch.source.unwatchFile(internal(key), dirty);
    }

    /** 关闭或切换绑定时主动解除监听，调用来源时不持有登记表的锁。 */
    void removeExpired() {
        var removals = new ArrayList<Runnable>();
        synchronized (this) {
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
