package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.sub_system.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.auto_register.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.file_web.FileWebRuntime;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 用真实数据库和文件网检查调用方按根刷新。内存来源只交付文件快照和变更通知。 */
public final class FileWebCheck {
    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    private record Frame(FileSource.Identity identity, Stamp stamp, String text) implements FileSource.Snapshot {
        @Override public byte[] bytes() { return text.getBytes(UTF_8); }
    }

    private static final class Pause {
        final String key;
        final CompletableFuture<Void> started = new CompletableFuture<>();
        final CompletableFuture<Void> resume = new CompletableFuture<>();

        Pause(String key) { this.key = key; }
    }

    private static final class Source implements Module, FileSource {
        private final Map<String, Frame> files = new HashMap<>();
        private final Map<String, String> aliases = new HashMap<>();
        private final Map<String, Map<DirtyMarkTransfer, Integer>> watches = new HashMap<>();
        private Pause pause;
        private int reads;

        synchronized Pause delay(String key) {
            check(pause == null, "上一次延迟读取未开始");
            return pause = new Pause(key);
        }

        void put(String key, String text) { write(key, text, false); }

        synchronized void alias(String name, String file) { aliases.put(name, file); }

        void write(String key, String text, boolean replace) {
            List<DirtyMarkTransfer> notify;
            synchronized (this) {
                Frame old = files.get(key);
                Frame frame = old == null || replace
                        ? new Frame(new Identity() {}, new Revision(1), text)
                        : new Frame(old.identity(), new Revision(old.stamp().value() + 1), text);
                files.put(key, frame);
                notify = List.copyOf(watches.getOrDefault(key, Map.of()).keySet());
            }
            notify.forEach(DirtyMarkTransfer::markDirty);
        }

        synchronized Stamp version(String key) { return files.get(key).stamp(); }
        synchronized int reads() { return reads; }

        synchronized int reads(String key, DirtyMarkTransfer dirty) {
            return watches.getOrDefault(key, Map.of()).getOrDefault(dirty, 0);
        }

        synchronized Set<String> watched(DirtyMarkTransfer dirty) {
            var keys = new HashSet<String>();
            watches.forEach((key, marks) -> { if (marks.containsKey(dirty)) keys.add(key); });
            return keys;
        }

        @Override public synchronized CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
            reads++;
            check(dirty != null, "文件网读取必须携带根标记");
            key = aliases.getOrDefault(key, key);
            Frame captured = files.get(key);
            if (captured == null) return CompletableFuture.failedFuture(new IOException("缺少文件 " + key));
            watches.computeIfAbsent(key, ignored -> new WeakHashMap<>()).merge(dirty, 1, Integer::sum);
            if (pause == null || !pause.key.equals(key)) return CompletableFuture.completedFuture(captured);
            Pause pending = pause;
            pause = null;
            pending.started.complete(null);
            return pending.resume.thenApply(ignored -> captured);
        }

        @Override public synchronized void unwatchFile(String key, DirtyMarkTransfer dirty) {
            var marks = watches.get(aliases.getOrDefault(key, key));
            if (marks != null) marks.remove(dirty);
            notifyAll();
        }

        synchronized void awaitRemoval(String key, DirtyMarkTransfer dirty) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (reads(key, dirty) != 0) {
                long remaining = deadline - System.nanoTime();
                check(remaining > 0, "等待撤销监听超时 " + key);
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
        }

        @Override public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker,
                                                         DirtyMarkTransfer dirty) {
            throw new AssertionError("文件网应使用文件获取方法读取快照");
        }

        @Override public void init(DataObject data) {}
        @Override public void saveOnRelease() {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
    }

    private static final class Links implements WebNodeFactory.WithImports<String> {
        final AtomicInteger parses = new AtomicInteger();

        @Override public Class<String> type() { return String.class; }
        @Override public String parse(String path, byte[] bytes) throws IOException {
            parses.incrementAndGet();
            String text = new String(bytes, UTF_8);
            if (text.equals("!")) throw new IOException("模拟解析失败 " + path);
            return text;
        }

        @Override public List<String> imports(String data) {
            return data.lines().filter(line -> line.startsWith(">")).map(line -> line.substring(1)).toList();
        }
    }

    private static final class Binary implements WebNodeFactory<byte[]> {
        byte[] parsed;
        @Override public Class<byte[]> type() { return byte[].class; }
        @Override public byte[] parse(String path, byte[] bytes) { return parsed = bytes; }
    }

    private final DatabaseRegistryImpl database = new DatabaseRegistryImpl();
    private final Links links = new Links();
    private final Binary binary = new Binary();
    private final Source files;
    private final FileWebReader web;

    private FileWebCheck() {
        register(database);
        files = (Source) filesOf(database).get("raw", FileSource.class).orElseThrow();
        web = database.get(FileWeb.KEY, FileWebReader.class).orElseThrow();
    }

    private void register(DatabaseRegistryImpl database) {
        database.registerDatabaseMethod(FileWeb.KEY, () -> FileWebImpl.class);
        database.registerFileSource("raw", () -> Source.class);
        database.attachFileWeb(new FileWebRuntime(suffix -> switch (suffix) {
            case "list" -> links;
            case "bin" -> binary;
            default -> null;
        }));
        database.init(DataObjectTypeRegister.builtins().create().builder().build());
    }

    public static void main(String[] args) throws InterruptedException {
        var test = new FileWebCheck();
        try (test.database) {
            test.diamond();
            test.sharedMiddle();
            test.concurrentRoots();
            test.aliases();
            test.invalidImports();
            test.failedBuild();
            test.cycle();
            test.identityAndArrays();
            test.interruptedRead();
            test.cancelDuringRead();
            test.retryBeforeOldReadFinishes();
            test.switchAccounts();
            test.closeDuringRead();
        }
        System.out.println("FileWebCheck OK");
    }

    private void diamond() {
        files.put("a.list", ">lib/left.list\n>lib/right.list");
        files.put("lib/left.list", ">../x.list");
        files.put("lib/right.list", ">../x.list");
        files.put("b.list", ">x.list");
        files.put("x.list", "1");
        var a = new DirtyMarkTransfer();
        var b = new DirtyMarkTransfer();
        var other = new DirtyMarkTransfer();
        reject(() -> await(web.retainRoot("raw:a.list", null)));
        reject(() -> await(web.retainRoot("raw:a.list", String.class, null)));
        reject(() -> await(web.retainRoot("raw:a.list", byte[].class, a)));
        check(web.getNode("raw:a.list").isEmpty() && files.reads() == 0, "类型和标记检查先于读取");
        var first = await(web.retainRoot("raw:a.list", String.class, a));
        var start = first.read(a);
        var branches = children(first, a);
        check(List.copyOf(branches.keySet()).equals(List.of("lib/left.list", "lib/right.list")), "保留声明顺序");
        var x = children(branches.get("lib/left.list"), a).get("../x.list");
        check(x == children(branches.get("lib/right.list"), a).get("../x.list") && x.parents().size() == 2
                && files.reads("x.list", a) == 1, "菱形的两条路径只展开一次同一文件");
        check(web.getNode("raw:x.list").orElseThrow() == x, "查询已发布的依赖节点");
        int reads = files.reads();
        reject(() -> first.read(null));
        reject(() -> first.read(b));
        reject(() -> await(web.read(first, null)));
        reject(() -> await(web.read(first, b)));
        reject(() -> await(web.read(x, a)));
        reject(() -> web.releaseRoot(first, null));
        check(files.reads() == reads, "查询快照和拒绝未授权操作不读文件");
        reject(() -> await(web.retainRoot("raw:b.list", a)));
        var second = await(web.retainRoot("raw:b.list", b));
        check(children(second, b).get("x.list") == x && files.reads("x.list", b) == 1,
                "新根复用共享节点仍需登记原标记");
        reject(() -> first.read(b));
        check(await(web.retainRoot("raw:a.list", a)) == first
                && await(web.retainRoot("raw:a.list", other)) == first, "重复持有和不同标记均复用根节点");
        check(links.parses.get() == 5 && files.reads("x.list", other) == 1, "同版不重新解析，仍穿透到叶子");
        var before = x.read(a);
        reads = files.reads();
        files.put("x.list", "2");
        check(a.isDirty() && b.isDirty() && other.isDirty() && files.reads() == reads, "来源变化只通知各根");
        check(!x.needsRebuild(before.stamp()) && x.needsRebuild(files.version("x.list"))
                && x.read(a).data().equals("1") && files.reads() == reads, "比较戳和读取快照不触发重建");
        var after = await(web.read(first, a));
        check(after.stamp().same(start.stamp()) && x.read(a).stamp().same(files.version("x.list"))
                && x.read(a).data().equals("2") && before.data().equals("1") && links.parses.get() == 6,
                "只改孩子应保留父戳、旧快照，并只解析该孩子");
        confirm(a);
        check(b.isDirty() && other.isDirty() && !database.markCleanIfCurrent(b), "共享发布不能替其他根确认");
        await(web.read(second, b));
        check(files.reads("x.list", b) == 2 && links.parses.get() == 6, "第二个根重新交付同版共享文件");
        confirm(b);
        web.releaseRoot(first, a);
        await(web.read(first, a));
        web.releaseRoot(first, a);
        reject(() -> first.read(a));
        check(files.watched(a).isEmpty() && other.isDirty() && first.read(other).data().equals(start.data()),
                "刷新不增加持有次数，最后归还只撤销对应标记");
        web.releaseRoot(first, other);
        check(other.isDirty() && files.watched(other).isEmpty(), "归还不置净");
        var independent = new DirtyMarkTransfer();
        check(await(web.retainRoot("raw:x.list", independent)) == x, "依赖也可以成为独立根");
        files.put("x.list", "2");
        await(web.read(x, independent));
        check(links.parses.get() == 7 && x.read(independent).stamp().same(files.version("x.list")),
                "即使解析值相同也要采用最新文件戳");
        confirm(independent);
        web.releaseRoot(second, b);
        check(b.isDirty() && x.read(independent).data().equals("2"), "释放父根不能回收另一个根");
        web.releaseRoot(x, independent);
    }

    private void sharedMiddle() {
        files.put("one.list", ">mid.list\n>old.list");
        files.put("two.list", ">mid.list");
        files.put("mid.list", ">old.list");
        files.put("old.list", "old");
        files.put("new.list", "new");
        var a = new DirtyMarkTransfer();
        var b = new DirtyMarkTransfer();
        var one = await(web.retainRoot("raw:one.list", a));
        var two = await(web.retainRoot("raw:two.list", b));
        files.put("mid.list", ">new.list");
        await(web.read(one, a));
        confirm(a);
        var added = web.getNode("raw:new.list").orElseThrow();
        check(added.read(a).data().equals("new") && b.isDirty()
                && files.watched(a).equals(Set.of("one.list", "mid.list", "old.list", "new.list"))
                && files.watched(b).equals(Set.of("two.list", "mid.list", "old.list")),
                "改边只影响本根，另一路仍引用的旧文件继续监听");
        reject(() -> added.read(b));
        int parsed = links.parses.get();
        await(web.read(two, b));
        confirm(b);
        check(links.parses.get() == parsed && added.read(b).data().equals("new")
                && files.watched(b).equals(Set.of("two.list", "mid.list", "new.list")),
                "第二个根穿透同版中间节点，切换自己的监听和读取权限");
        files.put("one.list", ">mid.list");
        await(web.read(one, a));
        confirm(a);
        files.put("old.list", "retired");
        check(!a.isDirty() && !b.isDirty(), "最后一条路径消失后停止通知");
        files.put("new.list", "changed");
        check(a.isDirty() && b.isDirty(), "新增依赖应通知两个有效根");
        web.releaseRoot(one, a);
        web.releaseRoot(two, b);
    }

    private void concurrentRoots() {
        var a = new DirtyMarkTransfer();
        var b = new DirtyMarkTransfer();
        files.put("alpha.list", ">common.list\n>last.list");
        files.put("beta.list", ">common.list");
        files.put("common.list", "shared");
        files.put("last.list", "delayed");
        int parsed = links.parses.get();
        var delay = files.delay("last.list");
        var first = web.retainRoot("raw:alpha.list", a);
        await(delay.started);
        check(web.getNode("raw:common.list").isEmpty(), "尚未完成的根不能提前发布共享节点");
        var second = await(web.retainRoot("raw:beta.list", b));
        var shared = children(second, b).get("common.list");
        reject(() -> shared.read(a));
        delay.resume.complete(null);
        var root = await(first);
        check(links.parses.get() == parsed + 4 && children(root, a).get("common.list") == shared,
                "并发的两个根只需解析一次同版共享文件");
        files.put("common.list", "changed");
        check(a.isDirty() && b.isDirty(), "复用在途解析时两个根仍各自完成订阅");
        web.releaseRoot(root, a);
        web.releaseRoot(second, b);
    }

    private void aliases() {
        var mark = new DirtyMarkTransfer();
        files.put("original.list", "first");
        files.alias("alias.list", "original.list");
        files.put("aliases.list", ">original.list\n>alias.list");
        var root = await(web.retainRoot("raw:aliases.list", mark));
        var links = children(root, mark);
        check(links.get("original.list") == links.get("alias.list"), "同一实际文件的路径别名共享节点");
        files.put("aliases.list", ">alias.list");
        await(web.read(root, mark));
        confirm(mark);
        files.put("original.list", "second");
        check(mark.isDirty(), "撤销一条路径别名不能撤销另一条路径仍需的监听");
        await(web.read(root, mark));
        check(children(root, mark).get("alias.list").read(mark).data().equals("second"), "通过剩余别名刷新");
        confirm(mark);
        web.releaseRoot(root, mark);
        check(files.watched(mark).isEmpty(), "归还最后一条路径别名时解除实际监听");
    }

    private void invalidImports() {
        var mark = new DirtyMarkTransfer();
        for (String relative : List.of("../outside.list", "/absolute.list", "other:file.list",
                "dir\\file.list", "archive.zip!/target.list")) {
            files.put("invalid.list", ">" + relative);
            int before = files.reads();
            reject(() -> await(web.retainRoot("raw:invalid.list", mark)));
            check(files.reads() == before + 1 && files.watched(mark).isEmpty(), "拒绝越界依赖 " + relative);
        }
        for (String key : List.of("zip:pack.zip!/entry.list", "pack.zip/entry.list")) {
            files.put(key, ">../outside.list");
            int before = files.reads();
            reject(() -> await(web.retainRoot("raw:" + key, mark)));
            check(files.reads() == before + 1 && files.watched(mark).isEmpty(), "依赖不能回退至归档外");
        }
    }

    private void failedBuild() {
        files.put("entry.list", ">branch.list");
        files.put("branch.list", ">missing.list");
        var mark = new DirtyMarkTransfer();
        reject(() -> await(web.retainRoot("raw:entry.list", mark)));
        check(files.watched(mark).isEmpty() && web.getNode("raw:entry.list").isEmpty()
                && web.getNode("raw:branch.list").isEmpty(), "首次失败不能发布半张图或遗留监听");
        files.put("missing.list", "ready");
        var root = await(web.retainRoot("raw:entry.list", mark));
        var before = root.read(mark);
        files.put("candidate.list", "!");
        files.put("entry.list", ">candidate.list");
        reject(() -> await(web.read(root, mark)));
        check(root.updateError().isPresent() && root.read(mark).stamp().same(before.stamp())
                && root.read(mark).data().equals(before.data()) && children(root, mark).containsKey("branch.list")
                && files.watched(mark).equals(Set.of("entry.list", "branch.list", "missing.list"))
                && web.getNode("raw:candidate.list").isEmpty(), "解析失败保留旧图和监听，撤销候选依赖");
        check(mark.isDirty() && !database.markCleanIfCurrent(mark), "失败的整图刷新不能确认");
        files.put("candidate.list", "ok");
        await(web.read(root, mark));
        check(root.updateError().isEmpty() && children(root, mark).containsKey("candidate.list")
                && files.watched(mark).equals(Set.of("entry.list", "candidate.list")), "重试成功后整体切换");
        confirm(mark);
        files.put("candidate.list", "!");
        reject(() -> await(web.read(root, mark)));
        check(mark.isDirty() && !database.markCleanIfCurrent(mark)
                && children(root, mark).get("candidate.list").read(mark).data().equals("ok"),
                "即使全部原文都已交付，解析失败仍须保留旧版并拒绝置净");
        files.put("candidate.list", "fixed");
        await(web.read(root, mark));
        confirm(mark);
        web.releaseRoot(root, mark);
        check(files.watched(mark).isEmpty(), "失败的首次持有不能增加计数");
    }

    private void cycle() {
        files.put("cycle.list", ">back.list");
        files.put("back.list", ">cycle.list");
        var mark = new DirtyMarkTransfer();
        var root = await(web.retainRoot("raw:cycle.list", mark));
        var back = children(root, mark).get("back.list");
        check(children(back, mark).get("cycle.list") == root && files.reads("cycle.list", mark) == 1
                && files.reads("back.list", mark) == 1, "遇到环不重复展开");
        web.collect();
        check(back.read(mark).data().equals(">cycle.list"), "根仍持有时循环可达");
        web.releaseRoot(root, mark);
        web.collect();
        check(files.watched(mark).isEmpty() && web.getNode("raw:cycle.list").isEmpty()
                && web.getNode("raw:back.list").isEmpty(), "无根环应整体回收");
        reject(() -> back.read(mark));
    }

    private void identityAndArrays() {
        files.put("image.list", ">pixels.bin");
        files.put("pixels.bin", "A");
        var mark = new DirtyMarkTransfer();
        var root = await(web.retainRoot("raw:image.list", mark));
        var original = children(root, mark).get("pixels.bin");
        var snapshot = original.read(mark);
        binary.parsed[0] = 0;
        ((byte[]) snapshot.data())[0] = 1;
        check(((byte[]) snapshot.data())[0] == 'A', "发布和交付均须隔离工厂及调用方持有的数组");
        files.write("pixels.bin", "B", true);
        await(web.read(root, mark));
        var replacement = children(root, mark).get("pixels.bin");
        check(replacement != original && ((byte[]) replacement.read(mark).data())[0] == 'B',
                "文件生命周期改变时，即使刻度相同也不能复用旧节点");
        reject(() -> original.read(mark));
        confirm(mark);
        web.releaseRoot(root, mark);
    }

    private void interruptedRead() {
        files.put("async.list", ">slow.list");
        files.put("slow.list", "child");
        var mark = new DirtyMarkTransfer();
        var root = await(web.retainRoot("raw:async.list", mark));
        files.put("async.list", "first\n>slow.list");
        var pause = files.delay("slow.list");
        var pending = web.read(root, mark);
        await(pause.started);
        files.put("async.list", "latest\n>slow.list");
        pause.resume.complete(null);
        await(pending.handle((snapshot, failure) -> null));
        check(mark.isDirty() && !database.markCleanIfCurrent(mark), "读取期间的再次变化不能被旧请求置净");
        check(await(web.read(root, mark)).data().equals("latest\n>slow.list"), "下一轮应交付最新数据");
        confirm(mark);

        // 缓存复核时发现依赖已变化，旧请求会异常完成。保留上次可用的图，由下一轮读取新版本。
        files.put("slow.list", "partial");
        var changed = files.delay("slow.list");
        var outdated = web.read(root, mark);
        await(changed.started);
        files.put("slow.list", "finished");
        changed.resume.completeExceptionally(new IllegalStateException("旧文件戳已过期"));
        var error = await(outdated.handle((snapshot, failure) -> failure));
        check(error instanceof java.util.concurrent.CancellationException && root.updateError().isEmpty()
                && children(root, mark).get("slow.list").read(mark).data().equals("child")
                && mark.isDirty() && !database.markCleanIfCurrent(mark), "过期读取不应污染控制包页面或吞掉新通知");
        await(web.read(root, mark));
        check(children(root, mark).get("slow.list").read(mark).data().equals("finished"), "应可重读最新依赖");
        confirm(mark);

        var held = files.delay("slow.list");
        var late = web.read(root, mark);
        await(held.started);
        web.releaseRoot(root, mark);
        held.resume.complete(null);
        reject(() -> await(late));
        check(files.watched(mark).isEmpty(), "归还后迟到的读取不能恢复订阅");
        web.collect();
        var replacement = await(web.retainRoot("raw:async.list", mark));
        web.releaseRoot(root, mark);
        check(replacement.read(mark).data().equals("latest\n>slow.list"), "旧节点不能释放重新持有的入口");
        web.releaseRoot(replacement, mark);
    }

    private void cancelDuringRead() throws InterruptedException {
        var mark = new DirtyMarkTransfer();
        files.put("cancel.list", "stable");
        files.put("pending.list", "child");
        var root = await(web.retainRoot("raw:cancel.list", mark));
        files.put("cancel.list", ">pending.list");
        var pause = files.delay("pending.list");
        var read = web.read(root, mark).toCompletableFuture();
        await(pause.started);
        check(read.cancel(false), "应能取消尚未交付的刷新");
        pause.resume.complete(null);
        files.awaitRemoval("pending.list", mark);
        check(read.isCancelled() && mark.isDirty() && !database.markCleanIfCurrent(mark)
                && root.read(mark).data().equals("stable") && web.getNode("raw:pending.list").isEmpty()
                && files.watched(mark).equals(Set.of("cancel.list")), "取消后保留旧图、旧监听和脏状态");
        retry(root, mark);
        check(children(root, mark).get("pending.list").read(mark).data().equals("child"), "取消后可以重试");
        confirm(mark);
        web.releaseRoot(root, mark);
    }

    private void retryBeforeOldReadFinishes() throws InterruptedException {
        var mark = new DirtyMarkTransfer();
        files.put("retry.list", ">existing.list");
        files.put("existing.list", "first");
        var root = await(web.retainRoot("raw:retry.list", mark));
        files.put("existing.list", "second");
        var pause = files.delay("existing.list");
        var pending = web.read(root, mark).toCompletableFuture();
        await(pause.started);
        check(pending.cancel(false), "允许取消已订阅的依赖读取");
        files.put("existing.list", "third");
        retry(root, mark);
        confirm(mark);
        pause.resume.complete(null);
        check(!mark.isDirty() && children(root, mark).get("existing.list").read(mark).data().equals("third"),
                "已取消轮次的迟到交付不影响新一轮的结果和确认");
        web.releaseRoot(root, mark);
    }

    private void retry(WebNode<?> root, DirtyMarkTransfer mark) throws InterruptedException {
        // 取消等待后，工作线程还需结束本轮占用。
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            try {
                await(web.read(root, mark));
                break;
            } catch (IllegalStateException busy) {
                if (System.nanoTime() >= deadline) throw busy;
                TimeUnit.MILLISECONDS.sleep(1);
            }
        }
    }

    private void switchAccounts() {
        try (var server = new ServerDatabaseRegistryImpl()) {
            register(server);
            var data = DataObjectTypeRegister.builtins().create().builder().build();
            UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
            server.putAccount(a, data.with("playerId", player).with("accountId", a));
            server.putAccount(b, data.with("playerId", player).with("accountId", b));
            var original = server.forPlayer(player);
            var source = (Source) filesOf(original).get("raw", FileSource.class).orElseThrow();
            var old = original.get(FileWeb.KEY, FileWebReader.class).orElseThrow();
            var mark = new DirtyMarkTransfer();
            source.put("account.list", "old");
            source.put("child.list", "waiting");
            var root = await(old.retainRoot("raw:account.list", mark));
            source.put("account.list", ">child.list");
            var pause = source.delay("child.list");
            var pending = old.read(root, mark);
            await(pause.started);
            server.bindAccount(player, b);
            var other = server.forPlayer(player).get(FileWeb.KEY, FileWebReader.class).orElseThrow();
            check(other.getNode("raw:account.list").isEmpty() && source.watched(mark).isEmpty(),
                    "切换账号应立即撤销旧订阅并隔离文件图");
            server.bindAccount(player, a);
            var current = server.forPlayer(player).get(FileWeb.KEY, FileWebReader.class).orElseThrow();
            reject(() -> old.getNode("raw:account.list"));
            reject(() -> root.read(mark));
            check(current.getNode("raw:account.list").isEmpty(), "切回原账号不能恢复旧根");
            source.put("account.list", "fresh");
            var active = new DirtyMarkTransfer();
            var fresh = await(current.retainRoot("raw:account.list", active));
            pause.resume.complete(null);
            reject(() -> await(pending));
            check(fresh.read(active).data().equals("fresh") && current.getNode("raw:child.list").isEmpty()
                    && source.watched(mark).isEmpty() && source.watched(active).equals(Set.of("account.list")),
                    "旧作用域的迟到结果不得改写新图或恢复旧监听");
            current.releaseRoot(fresh, active);
        }
    }

    private void closeDuringRead() {
        var mark = new DirtyMarkTransfer();
        var root = await(web.retainRoot("raw:async.list", mark));
        var pause = files.delay("slow.list");
        var pending = web.read(root, mark);
        await(pause.started);
        database.close();
        pause.resume.complete(null);
        reject(() -> await(pending));
        reject(() -> root.read(mark));
        check(files.watched(mark).isEmpty(), "关闭数据库后迟到的结果不得恢复订阅");
    }

    private void confirm(DirtyMarkTransfer mark) {
        check(mark.isDirty() && database.markCleanIfCurrent(mark) && !mark.isDirty(),
                "刷新成功后仍由持有者显式确认");
    }

    private static Map<String, WebNode<?>> children(WebNode<?> node, DirtyMarkTransfer mark) {
        return ((ImportWebNode<?>) node).read(mark).children();
    }

    private static <T> T await(CompletionStage<T> stage) {
        try {
            return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
        } catch (ExecutionException error) {
            throw new CompletionException(error.getCause());
        } catch (TimeoutException timeout) {
            throw new AssertionError("等待文件网操作超时", timeout);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static void reject(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            Throwable cause = failure;
            while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof IOException || cause instanceof IllegalArgumentException
                    || cause instanceof IllegalStateException || cause instanceof SecurityException
                    || cause instanceof NullPointerException) return;
            throw failure;
        }
        throw new AssertionError("无效或过期操作应被拒绝");
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
