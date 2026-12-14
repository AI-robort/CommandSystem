package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** 已选包和详情各自持有一个实例，远端先确认版本，本地缓存未命中才下载正文。 */
public final class TransferredFiles implements FileSource, AutoCloseable {
    private record Revision(long value) implements Stamp {
        public boolean same(Stamp other) { return other != null && value == other.value(); }
    }
    private record Body(Identity identity, Stamp stamp, byte[] bytes) implements Snapshot {
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    private final String prefix;
    private final ControlPackTransfer transfer;
    private final Cache cache;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public TransferredFiles(String key, ControlPackTransfer transfer, CacheImpl cache) {
        prefix = (transfer.scope() == ControlPackTransfer.Scope.PREVIEW ? "controlPackPreview:" : "controlPack:") + key + "/";
        this.transfer = transfer;
        this.cache = cache.observed(() -> {}, () -> !closed);
    }

    private volatile List<String> known = List.of();
    List<String> knownKeys() { return known; }
    List<String> syncKeys() {
        var current = transfer.files().toCompletableFuture().join();
        if (closed) throw new CancellationException();
        known = current;
        return current;
    }

    @Override public CompletionStage<Snapshot> readFile(String path, DirtyMarkTransfer dirty) {
        return request(path, dirty, cache::read);
    }

    @Override public <T> CompletionStage<T> bakeFile(String path, Cache.Baker<Snapshot,T> baker, DirtyMarkTransfer dirty) {
        return request(path, dirty, source -> cache.bake(source, baker));
    }

    private <T> CompletionStage<T> request(String path, DirtyMarkTransfer dirty, Function<Entry, CompletionStage<T>> load) {
        if (closed) return CompletableFuture.failedFuture(new CancellationException());
        return transfer.describe(path, dirty).thenCompose(version -> {
            if (closed) throw new CancellationException();
            return load.apply(entries.compute(path, (name, old) -> old != null && old.version.equals(version)
                    ? old : new Entry(path, version, old)));
        });
    }

    private final class Entry implements Cache.PersistentSource<Snapshot> {
        final String path;
        final ControlPackTransfer.Version version;
        final Identity identity;
        final Stamp stamp;
        Entry(String path, ControlPackTransfer.Version version, Entry before) {
            this.path = path;
            this.version = version;
            identity = before != null && before.version.fileId().equals(version.fileId()) ? before.identity : new Identity() {};
            var clock = new ProducerStamp();
            clock.now();
            stamp = new Revision(clock.value());
        }
        public String key() { return prefix + path; }
        public Stamp stamp() {
            if (closed || entries.get(path) != this) throw new CancellationException("文件版本已失效");
            return stamp;
        }
        public String fingerprint(Stamp expected) {
            if (!stamp().same(expected)) throw new CancellationException();
            return version.sha256();
        }
        public CompletionStage<Snapshot> load(Stamp expected) {
            String digest = fingerprint(expected);
            return transfer.read(path, version.revision()).thenApplyAsync(bytes -> {
                if (bytes.length != version.size() || !digest.equals(Hashing.sha256().hashBytes(bytes).toString()))
                    throw new IllegalArgumentException("控制包文件校验失败");
                return new Body(identity, stamp(), bytes);
            });
        }
    }

    @Override public void unwatchFile(String path, DirtyMarkTransfer dirty) {
        if (transfer.scope() == ControlPackTransfer.Scope.PREVIEW) {
            String context = prefix.substring(prefix.indexOf(':') + 1);
            if (path.startsWith(context)) path = path.substring(context.length());
        }
        transfer.unwatch(path, dirty);
    }

    @Override public void close() {
        closed = true;
        entries.clear();
        transfer.close();
    }
}
