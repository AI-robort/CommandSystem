package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.file.BuildReaderImpl;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 每端一份版本索引。只重读变动的清单，按胜出身份分别通知使用它的读取桥。 */
final class PackIndex {
    private static final System.Logger LOG = System.getLogger(PackIndex.class.getName());
    private static final String BUILD = "build.json";
    private final Side side;
    private final BuildReaderImpl builds;
    private final ChangeSignal catalog = new ChangeSignal();
    private final Map<String, ChangeSignal> missing = new LinkedHashMap<>();
    private volatile Scan current;

    PackIndex(Side side, BuildReaderImpl builds) {
        this.side = side;
        this.builds = builds;
    }

    void replace(BuildReaderImpl.Sources files, PackDefaults defaults) {
        List<Runnable> notify;
        synchronized (this) {
            if (files != builds.sources()) return;
            notify = publish(new Scan(files, defaults, current));
        }
        notify.forEach(Runnable::run);
    }

    Scan snapshot() {
        var scan = current;
        if (scan != null && scan.dirty.isDirty()) refresh(scan);
        scan = current;
        return scan == null || scan.files != builds.sources() ? null : scan;
    }

    // 身份和版本都可能变化。先重选，再对比新旧胜者，不能只通知改动前的身份。
    private void refresh(Scan before) {
        List<Runnable> notify;
        synchronized (this) {
            if (current != before || before.files != builds.sources()) return;
            notify = publish(new Scan(before.files, before.defaults, before));
        }
        notify.forEach(Runnable::run);
    }

    private List<Runnable> publish(Scan scan) {
        var before = current;
        var notify = new ArrayList<Runnable>();
        if (before != null && !before.listings.equals(scan.listings)) notify.add(catalog::changed);
        missing.entrySet().removeIf(entry -> {
            if (scan.get(entry.getKey()) == null) return false;
            notify.add(entry.getValue()::changed);
            return true;
        });
        if (before != null) before.winners.forEach((key, old) -> {
            if (scan.get(key) != old) notify.add(old.changes::changed);
            else if (scan.files != before.files && old.pack.source() instanceof ResourcePackSource resource)
                resource.reload(scan.files.resources(), notify);
        });
        current = scan;
        // 先交接回调目标，再检查组装期间发生的变化，避免读到半新半旧的清单。
        if (scan.local.values().stream().anyMatch(item -> item.dirty.isDirty())) scan.dirty.markDirty();
        return notify;
    }

    synchronized void watchMissing(String key, DirtyMarkTransfer mark) {
        if (current == null || current.get(key) != null) mark.markDirty();
        else missing.computeIfAbsent(key, ignored -> new ChangeSignal()).watch(mark);
    }

    synchronized void close() { current = null; missing.clear(); }

    /** 未换版的包沿用原有对象，其他身份的刷新不会撤销该包的在途读取或依赖订阅。 */
    final class Choice {
        final PackBuild pack;
        final PackSummary summary;
        private final ChangeSignal changes = new ChangeSignal();

        Choice(PackBuild pack) {
            this.pack = pack;
            summary = PackSummary.of(pack);
        }

        boolean live() {
            var scan = current;
            return scan != null && scan.files == builds.sources() && scan.get(pack.key()) == this;
        }

        /** 提交点不做文件 IO。检查后又有清单变化时不能按旧版本建号。 */
        boolean ready() {
            var scan = current;
            return scan != null && !scan.dirty.isDirty() && live();
        }

        void watch(DirtyMarkTransfer mark) {
            changes.watch(mark);
            if (!live()) mark.markDirty();
        }
    }

    /** 即使文件损坏或刚被删除也保留监听，以便下次修复同一路径时重新参与选版。 */
    private final class Local {
        final DirtyMarkTransfer dirty;
        final PackBuild pack;

        Local(BuildReaderImpl.Sources files, String name) {
            dirty = new DirtyMarkTransfer(() -> {
                var scan = current;
                if (scan != null && scan.local.get(name) == this) scan.dirty.markDirty();
            });
            var source = new LocalPackSource(files.root(), files.files(), name);
            PackBuild parsed = null;
            try {
                var data = source.read(BUILD, dirty);
                if (!IssuedHandle.failed(data)) parsed = PackBuild.parse(source, data);
                else {
                    var code = data.get("errorCode").orElseThrow().toJava(String.class);
                    if (!code.equals("FILE_NOT_FOUND")) throw new IOException(code);
                }
            } catch (IOException | RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "跳过控制包清单 " + source.address(BUILD) + "，" + failure.getMessage());
            }
            pack = parsed;
        }
    }

    final class Scan {
        private final BuildReaderImpl.Sources files;
        private final PackDefaults defaults;
        // 公共监听回调只安排一次刷新，不在监听线程上读取文件或执行调用方的通知。
        private final DirtyMarkTransfer dirty = new DirtyMarkTransfer(
                () -> Thread.startVirtualThread(() -> refresh(this)));
        private final Map<String, Choice> winners;
        private final List<PackSummary> listings;
        private final Map<String, Local> local;

        private Scan(BuildReaderImpl.Sources files, PackDefaults defaults, Scan previous) {
            this.files = files;
            this.defaults = defaults;
            var entries = new LinkedHashMap<String, VersionManager.Entry<PackBuild>>();
            var versions = new VersionManager<>(side.directory() + "/control_pack", entries);
            var candidates = new LinkedHashMap<String, Local>();
            var originals = new IdentityHashMap<PackBuild, PackBuild>();
            for (var name : defaults.folders()) {
                var candidate = previous == null || previous.files != files ? null : previous.local.get(name);
                if (candidate == null || candidate.dirty.isDirty()) candidate = new Local(files, name);
                candidates.put(name, candidate);
                if (candidate.pack != null) register(versions, "custom", candidate.pack);
            }
            local = Map.copyOf(candidates);
            for (var resource : defaults.bundled()) {
                var first = entries.get(resource.key());
                if (first != null && first.declaration().source() instanceof LocalPackSource local
                        && resource.source() instanceof ResourcePackSource original
                        && local.folder.equals(original.copyFolder())
                        && versions.compare(first.implementationVersion(), resource.version()) == 0) {
                    // 单人游戏两端可能共用只有一端分区的副本。只允许对应的原包补齐整个缺失分区。
                    originals.putIfAbsent(first.declaration(), resource);
                } else register(versions, "resource", resource);
            }
            var selected = new LinkedHashMap<String, Choice>();
            entries.forEach((key, entry) -> {
                var winner = entry.declaration();
                var pack = winner.section(side) != null ? winner : originals.getOrDefault(winner, winner);
                var old = previous == null ? null : previous.get(key);
                selected.put(key, old != null && sameSource(previous, old.pack, pack) ? old : new Choice(pack));
            });
            winners = Map.copyOf(selected);
            listings = winners.values().stream().map(choice -> choice.summary).filter(java.util.Objects::nonNull)
                    .sorted(Comparator.comparing(PackSummary::key)).toList();
        }

        List<PackSummary> listings(DirtyMarkTransfer dirty) {
            catalog.watch(dirty);
            var latest = current;
            if (latest == null || latest != this && !latest.listings.equals(listings)) dirty.markDirty();
            return listings;
        }

        private boolean sameSource(Scan previous, PackBuild old, PackBuild next) {
            if (old == next) return true;
            if (files.files() != previous.files.files() || !old.source().address(BUILD).equals(next.source().address(BUILD))
                    || !old.manifest().equals(next.manifest())) return false;
            return !(next.source() instanceof LocalPackSource) || files.root().equals(previous.files.root());
        }

        private static void register(VersionManager<String, PackBuild> versions, String provider, PackBuild pack) {
            versions.register(pack.key(), new VersionManager.Entry<>(pack.version(), provider, pack.source().address(BUILD), pack));
        }

        Choice get(String key) { return winners.get(key); }
    }
}
