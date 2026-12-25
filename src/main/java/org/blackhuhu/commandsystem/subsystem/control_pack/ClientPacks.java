package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.network.ClientDatabaseSession;
import org.blackhuhu.commandsystem.database.table.AccountTable;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** 只放在客户端 player 表的运行态里。每个读取句柄持有自己的订阅，共享同代入口的内存快照。 */
final class ClientPacks {
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private final Map<String, WeakReference<Entry>> entries = new HashMap<>();
    private long generation;

    synchronized Entry entry(AccountTable issuer, String pack, long version, String feature, BooleanSupplier access) {
        if (!access.getAsBoolean()) return null;
        if (generation != version) {
            entries.clear();
            generation = version;
        }
        var ref = entries.get(feature);
        var current = ref == null ? null : ref.get();
        if (current != null && current.issuer == issuer && current.pack.equals(pack)) return current;
        entries.values().removeIf(value -> value.get() == null);
        var next = new Entry(issuer, pack, feature, access);
        entries.put(feature, new WeakReference<>(next));
        return next;
    }

    private record Header(String partition, String digest, int size) {
        static Header read(DataObject data) {
            String partition = RemotePackSource.text(data, "cache");
            String digest = RemotePackSource.text(data, "digest");
            long size = data.get("size").orElseThrow().toJava(Long.class);
            if (!HASH.matcher(partition).matches() || !HASH.matcher(digest).matches()
                    || size <= 0 || size > RemotePackSource.maxBytes()) throw new IllegalArgumentException("无效快照摘要");
            return new Header(partition, digest, (int) size);
        }
    }

    static final class Entry {
        private final AccountTable issuer;
        private final String pack;
        private final String feature;
        private final BooleanSupplier access;
        private final ReentrantLock lock = new ReentrantLock();
        private final ChangeSignal readers = new ChangeSignal();
        private volatile DirtyMarkTransfer changed;
        private DataHandle remote;
        private PermissionBridge grant;
        private DataObject result;
        private Header verified;
        private RemotePackSource source;

        Entry(AccountTable issuer, String pack, String feature, BooleanSupplier access) {
            this.issuer = issuer;
            this.pack = pack;
            this.feature = feature;
            this.access = access;
        }

        private boolean live() {
            return access.getAsBoolean() && !changed.isDirty() && grant != null
                    && !grant.getDirtyMark().getAsBoolean();
        }

        /** 调用者只在读桥的虚拟线程上等待。 */
        DataObject read(ControlPack storage, DirtyMarkTransfer listener) {
            lock.lock();
            try {
                if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
                if (result == null || !live()) {
                    result = null;
                    changed = new DirtyMarkTransfer(readers::changed);
                    var answer = fetch(storage);
                    if (IssuedHandle.failed(answer)) return answer;
                    result = answer;
                }
                readers.watch(listener);
                if (!live()) return IssuedHandle.error("REAPPLY");
                return result.copy();
            } catch (IllegalArgumentException | NoSuchElementException | ClassCastException invalid) {
                return IssuedHandle.error("INVALID_SNAPSHOT");
            } catch (IllegalStateException expired) {
                return IssuedHandle.error("REAPPLY");
            } catch (CompletionException failure) {
                return IssuedHandle.error(live() ? "READ_FAILED" : "REAPPLY");
            } finally {
                lock.unlock();
            }
        }

        private DataObject fetch(ControlPack storage) {
            if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
            if (grant == null) {
                remote = issuer.issueRemote(ControlPack.KEY, null);
                grant = remote.getBridges().get("client");
                if (grant == null) return IssuedHandle.error("DISCONNECTED");
            }
            var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", feature));
            var check = remote.get("client", input.withLocal("check", true)).toCompletableFuture().join();
            if (IssuedHandle.failed(check)) return check;
            if (check.values().isEmpty() || !access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
            ClientDatabaseSession.watch(grant, changed);
            if (!live()) return IssuedHandle.error("REAPPLY");
            var header = Header.read(check);
            // 只复用当前授权下的内存快照。网络输入不写盘。
            var next = source;
            if (!header.equals(verified)) {
                var full = remote.get("client", input).toCompletableFuture().join();
                if (IssuedHandle.failed(full)) return full;
                if (!live() || !header.equals(Header.read(full))) return IssuedHandle.error("REAPPLY");
                byte[] bytes = full.get("snapshot").orElseThrow().toJava(byte[].class);
                if (bytes.length != header.size) return IssuedHandle.error("INVALID_SNAPSHOT");
                next = new RemotePackSource(bytes, header.digest, pack, feature, readers);
            }
            var answer = rebuild(storage, next);
            if (!live()) return IssuedHandle.error("REAPPLY");
            if (!IssuedHandle.failed(answer)) {
                verified = header;
                source = next;
            }
            return answer;
        }

        private DataObject rebuild(ControlPack storage, RemotePackSource source) {
            if (!source.graph) return source.read(source.entry, null);
            var web = FileWebStorage.inPack(issuer, storage.builds(), source, source.entry, access);
            if (web == null) return IssuedHandle.error("NO_PARSER");
            var answer = web.get("read", null).toCompletableFuture().join();
            if (IssuedHandle.failed(answer)) return answer;
            var handle = answer.get(FileWebHandle.ROOT).orElseThrow().toJava(FileWebHandle.class);
            return new org.blackhuhu.commandsystem.util.data_object.DataObject().withLocal(FileWebHandle.ROOT, handle.root());
        }
    }
}
