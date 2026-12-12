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
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 按调用方的原标记记录整组文件的交付进度。只有调用方显式确认时才尝试置净。 */
final class FileSubscriptions {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileSubscriptions.class);

    private static final class Watch {
        final FileSource source;
        final BooleanSupplier valid;
        int pending;
        long delivered = -1;

        Watch(FileSource source, BooleanSupplier valid) {
            this.source = source;
            this.valid = valid;
        }
    }

    private final Map<DirtyMarkTransfer, Map<String, Watch>> groups = new WeakHashMap<>();

    <T> CompletionStage<T> read(String key, DirtyMarkTransfer dirty, BooleanSupplier valid,
                                FileSource source, BooleanSupplier cancelled, Supplier<CompletionStage<T>> call) {
        if (dirty == null) return call.get().thenApply(value -> checked(value, valid));

        var reference = new WeakReference<>(dirty);
        Watch watch = begin(key, dirty, source, valid);
        // 只承认读取开始前已知的变更。读取期间的新通知必须留给调用方的下一轮。
        long generation = DirtyMarkTransfer.Link.generation(dirty);
        try {
            return call.get().thenApply(value -> checked(value, valid))
                    .whenComplete((value, failure) -> finish(key, reference.get(), watch, generation,
                            failure == null && !cancelled.getAsBoolean()));
        } catch (RuntimeException | Error failure) {
            finish(key, dirty, watch, generation, false);
            throw failure;
        }
    }

    private static <T> T checked(T value, BooleanSupplier valid) {
        if (!valid.getAsBoolean()) throw new SecurityException("文件读取绑定已失效");
        return Objects.requireNonNull(value, "文件来源返回了空引用");
    }

    private synchronized Watch begin(String key, DirtyMarkTransfer dirty, FileSource source, BooleanSupplier valid) {
        Map<String, Watch> group = groups.computeIfAbsent(dirty, ignored -> new HashMap<>());
        Watch watch = group.get(key);
        if (watch == null || !watch.valid.getAsBoolean()) {
            watch = new Watch(source, valid);
            group.put(key, watch);
        }
        watch.pending++;
        return watch;
    }

    private void finish(String key, DirtyMarkTransfer dirty, Watch watch, long generation, boolean success) {
        synchronized (this) {
            Map<String, Watch> group = groups.get(dirty);
            if (group == null || group.get(key) != watch) return;
            watch.pending--;
            if (success) watch.delivered = Math.max(watch.delivered, generation);
            if (watch.pending != 0 || watch.delivered != -1) return;
            group.remove(key);
            if (group.isEmpty()) groups.remove(dirty);
        }
        detach(watch, internal(key), dirty);
    }

    synchronized boolean confirm(DirtyMarkTransfer dirty) {
        Map<String, Watch> group = groups.get(dirty);
        if (group == null || group.isEmpty()) return false;
        long generation = DirtyMarkTransfer.Link.generation(dirty);
        for (Watch watch : group.values()) {
            if (watch.pending != 0 || watch.delivered != generation || !watch.valid.getAsBoolean()) return false;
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

    void unwatch(String key, DirtyMarkTransfer dirty) {
        Watch watch;
        synchronized (this) {
            Map<String, Watch> group = groups.get(dirty);
            if (group == null || (watch = group.remove(key)) == null) return;
            if (group.isEmpty()) groups.remove(dirty);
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
