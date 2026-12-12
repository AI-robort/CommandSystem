package org.blackhuhu.commandsystem.subsystem.html.tree;

import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.html.file.CssFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.html.layout.SimpleLayoutEngine;
import org.blackhuhu.commandsystem.subsystem.html.tree.render.BasicText;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 用实际文件图与两个 GUI 上下文检查页面读写边界。仅替换字体度量，不启动游戏。 */
public final class HtmlFrameCheck {
    private static final DataObjectCodecImpl CODEC = DataObjectTypeRegister.builtins().create();
    private static final RenderArea BOUNDS = new RenderArea(0, 0, 240, 120);
    private static final String PAGE = "main.html";
    private static final String STYLE = "theme.css";
    private static final String SOURCE = """
            <import>theme.css</import>
            <template><text id="caption" text:="label"/></template>
            """;

    private record Context(int guiVmId) implements RenderContext {
        @Override public boolean isOpen() { return true; }
        @Override public boolean hasLayer(String key) { return "html".equals(key); }
        @Override public CompletionStage<DataObject> execute(String input) {
            throw new AssertionError("静态页面不应发送后端指令");
        }
    }

    private static final class Metrics implements BasicText.Metrics {
        final AtomicBoolean failNext = new AtomicBoolean();
        final AtomicReference<Runnable> onMeasure = new AtomicReference<>();
        int measurements;
        @Override public int width(String text) { return text.length() * 5; }
        @Override public int lineHeight() {
            measurements++;
            if (failNext.getAndSet(false)) throw new IllegalStateException("模拟本帧测量失败");
            Runnable action = onMeasure.getAndSet(null);
            if (action != null) action.run();
            return 9;
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("html-frames-");
        var metrics = new Metrics();
        BasicText.configureMetrics(metrics);
        try (var runtime = new FileWebRuntime(dir, () -> ResourceProvider.EMPTY, suffix -> switch (suffix) {
            case "html" -> new HtmlFileNodeFactory();
            case "css" -> new CssFileNodeFactory();
            default -> null;
        })) {
            var files = new FileWebImpl();
            files.bind(runtime);
            Files.writeString(dir.resolve(PAGE), SOURCE);
            Files.writeString(dir.resolve(STYLE), "#caption { width: 70px; }");
            run(dir, files, metrics);
            files.collect();
            check(files.getNode(PAGE).isEmpty() && files.getNode(STYLE).isEmpty(), "关闭后回收页面和样式引用");
        } finally {
            BasicText.configureMetrics(null);
            try (var paths = Files.walk(dir)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("HtmlFrameCheck passed");
    }

    private static void run(Path dir, FileWeb files, Metrics metrics) throws Exception {
        var module = new HtmlModule();
        var left = new Context(11);
        var right = new Context(12);
        try (var a = module.open(left, files, PAGE, data("A"), () -> null);
             var b = module.open(right, files, PAGE, data("B"), () -> null)) {
            check(module.page(left).orElseThrow() == a && module.page(right).orElseThrow() == b
                    && module.page(new Context(11)).isEmpty(), "同编号不能冒用另一界面的上下文");
            RenderRoot first = draw(a), second = draw(b);
            check(first != second && first.template() == second.template(), "同文件共享编译模板");
            check(first.treeLock() == second.treeLock() && first.reloadForest() != second.reloadForest()
                    && caption(first) != caption(second) && caption(first).cssIdentity() != caption(second).cssIdentity(),
                    "页面共享文件锁，节点和通知队列独立");
            check("A".equals(text(first)) && "B".equals(text(second)) && caption(first).frame().w() == 70,
                    "两页使用独立数据并应用外部样式");
            check(a.structureFrames == 1 && a.layouts == 1, "首帧完成结构更新与布局");
            long dataFrames = a.dataFrames;
            int measured = metrics.measurements;
            draw(a);
            check(a.dataFrames == dataFrames && a.structureFrames == 1 && a.layouts == 1
                    && measured == metrics.measurements, "干净帧不更新、不重复测量");

            var target = (SimpleLayoutEngine.Target) caption(first);
            var lock = (ReentrantReadWriteLock) first.treeLock();
            Runnable forged = () -> target.layout(BOUNDS, BOUNDS, BOUNDS);
            rejected(forged);
            lock.writeLock().lock();
            try {
                rejected(forged);
                rejected(first.reloadForest()::begin);
            } finally {
                lock.writeLock().unlock();
            }
            a.frame(BOUNDS, root -> {
                check(lock.getReadHoldCount() > 0 && !lock.isWriteLocked(), "绘制期间只持读锁");
                rejected(forged);
                rejected(caption(root).cssIdentity()::clearExecutors);
                rejected(root.reloadForest()::begin);
                a.submit(data("overwritten"));
                a.submit(data("queued"));
                check("A".equals(text(root)), "绘制回调提交不得立即改树");
            });
            check(a.dataDirty().isDirty() && !b.dataDirty().isDirty(), "数据只通知所属页面");
            check("queued".equals(text(draw(a))) && "B".equals(text(draw(b)))
                    && a.dataFrames == dataFrames + 1, "下一帧只消费最新快照");
            check(caption(first) == target, "只改绑定值保留节点身份");

            var drawError = new IllegalStateException("模拟绘制失败");
            try {
                a.frame(BOUNDS, root -> { throw drawError; });
                throw new AssertionError("绘制异常被吞掉");
            } catch (IllegalStateException expected) {
                check(expected == drawError, "保留原始绘制异常");
            }
            check(lock.getReadLockCount() == 0 && !lock.isWriteLocked(), "绘制失败释放锁");
            parallel(a, b, lock);
            metrics.onMeasure.set(() -> a.submit(data("next")));
            a.submit(data("current"));
            check("current".equals(text(draw(a))) && a.dataDirty().isDirty(),
                    "当前写帧不能清除测量期间收到的新通知");
            check("next".equals(text(draw(a))) && !a.dataDirty().isDirty(), "下一帧消费测量期间的新通知");
            retry(a, metrics, lock);
            reload(dir, files, a, b);
            a.frame(BOUNDS, root -> {
                module.page(right).orElseThrow().close();
                check(module.page(right).isEmpty() && second.ready(), "读帧关闭其他页面先注销，再延迟释放");
            });
            check(!second.ready() && b.root().isEmpty(), "最后一个读帧退出后释放关停页面");
            projectedRows(dir, files, a);
            wheel(dir, files, a);
            lock.readLock().lock();
            try {
                module.page(left).orElseThrow().close();
                check(first.ready() && a.root().isEmpty(), "外部读取期间暂缓清理");
            } finally {
                lock.readLock().unlock();
            }
            check(!first.ready(), "外部最后一次解锁后即使没有下一帧也要清理");
        }
        check(module.page(left).isEmpty() && module.page(right).isEmpty(), "关闭页面清理上下文记录");
    }

    private static void parallel(HtmlPageImpl a, HtmlPageImpl b, ReentrantReadWriteLock lock) throws Exception {
        var readers = new CountDownLatch(2);
        var exitA = new CountDownLatch(1);
        var exitB = new CountDownLatch(1);
        var writerThread = new AtomicReference<Thread>();
        var executor = Executors.newFixedThreadPool(3, Thread.ofPlatform().daemon().factory());
        try {
            var left = executor.submit(() -> a.frame(BOUNDS, root -> hold(readers, exitA)));
            var right = executor.submit(() -> b.frame(BOUNDS, root -> hold(readers, exitB)));
            await(readers);
            check(lock.getReadLockCount() >= 2, "两次长绘制可以并行");
            a.submit(data("written"));
            var writer = executor.submit(() -> {
                writerThread.set(Thread.currentThread());
                return text(draw(a));
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while ((writerThread.get() == null || !lock.hasQueuedThread(writerThread.get()))
                    && !writer.isDone() && System.nanoTime() < deadline) LockSupport.parkNanos(500_000);
            check(!writer.isDone() && writerThread.get() != null && lock.hasQueuedThread(writerThread.get()),
                    "写帧进入共享锁等待队列");
            exitA.countDown();
            left.get(5, TimeUnit.SECONDS);
            check(!writer.isDone() && lock.hasQueuedThread(writerThread.get()), "另一页仍在绘制，不能提前写入");
            exitB.countDown();
            right.get(5, TimeUnit.SECONDS);
            check("written".equals(writer.get(5, TimeUnit.SECONDS)), "两读都退出后写帧发布");
        } finally {
            exitA.countDown();
            exitB.countDown();
            executor.shutdownNow();
            check(executor.awaitTermination(5, TimeUnit.SECONDS), "并发检查未正常退出");
        }
    }

    private static void hold(CountDownLatch entered, CountDownLatch exit) {
        entered.countDown();
        await(exit);
    }

    private static void await(CountDownLatch gate) {
        try {
            check(gate.await(15, TimeUnit.SECONDS), "等待并行读帧超时");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("读帧意外中断", interrupted);
        }
    }

    private static void retry(HtmlPageImpl page, Metrics metrics, ReentrantReadWriteLock lock) {
        metrics.failNext.set(true);
        long layouts = page.layouts;
        page.submit(data("retry"));
        page.frame(BOUNDS, root -> { throw new AssertionError("失败帧不应绘制半成品"); });
        check(page.lastError().isPresent() && !metrics.failNext.get() && page.layouts == layouts,
                "测量失败不能记作已发布");
        check(!lock.isWriteLocked() && lock.getReadLockCount() == 0, "写帧失败释放全部锁");
        int afterFailure = metrics.measurements;
        check("retry".equals(text(draw(page))) && page.layouts == layouts + 1 && metrics.measurements > afterFailure,
                "没有再次提交通知时也要重新测量和发布");
    }

    private static void reload(Path dir, FileWeb files, HtmlPageImpl a, HtmlPageImpl b) throws IOException {
        var original = a.root().orElseThrow();
        var template = original.template();
        var oldNode = caption(original);
        var other = b.root().orElseThrow();
        long structures = a.structureFrames;
        Files.writeString(dir.resolve(STYLE), "#caption { width: 91px; }");
        files.getNode(STYLE).orElseThrow().retryReload();
        check(oldNode.frame().w() == 70 && caption(other).frame().w() == 70, "样式通知不在回调中改树");
        check(caption(draw(a)) == oldNode && oldNode.frame().w() == 91 && original.template() == template
                && structures == a.structureFrames, "样式更新保留模板和节点");
        check(caption(other).frame().w() == 70 && caption(draw(b)).frame().w() == 91,
                "共享样式的另一页面等到自己的更新帧");

        Files.writeString(dir.resolve(PAGE), """
                <import>theme.css</import>
                <template><div if="visible"><text text="shown"/></div><div for="row in rows"><text text:="row"/></div></template>
                """);
        files.getNode(PAGE).orElseThrow().retryReload();
        a.submit(rows(true, List.of("one", "two")));
        b.submit(rows(false, List.of("other")));
        RenderRoot updated = draw(a);
        check(updated.template() != template && a.structureFrames == structures + 1
                && other.template() == template, "结构重载按各页面的帧边界发布");
        check(childText(updated).equals(List.of("shown", "one", "two")), "条件和循环分别展开独立作用域");
        RenderRoot peer = draw(b);
        check(peer.template() == updated.template() && childText(peer).equals(List.of("other")),
                "新模板跨页复用，条件和循环数据保持隔离");
        a.submit(rows(false, List.of("last")));
        check(childText(draw(a)).equals(List.of("last")) && childText(peer).equals(List.of("other")),
                "收缩循环和移除条件不影响其他页面");
    }

    private static void wheel(Path dir, FileWeb files, HtmlPageImpl page) throws IOException {
        Files.writeString(dir.resolve(PAGE), """
                <template>
                    <div height="120px"><div height="200px" background="red" /></div>
                </template>
                """);
        files.getNode(PAGE).orElseThrow().retryReload();
        var panel = caption(draw(page));
        var layouts = page.layouts;
        page.frame(BOUNDS, root -> {
            check(page.mouseScrolled(30, 30, 0, -1), "滚动应命中溢出的父容器");
            check(panel.canvas().y() == 0, "滚轮事件不能修改正在绘制的画布");
        });
        draw(page);
        check(panel.canvas().y() == -16 && layouts == page.layouts, "下帧只移动画布，无需重新排布");
    }

    private static void projectedRows(Path dir, FileWeb files, HtmlPageImpl page) throws IOException {
        Files.writeString(dir.resolve("cell.html"), """
                <parameters>x y</parameters>
                <template><text text="{{x}}/{{y}}"/><slot/></template>
                """);
        Files.writeString(dir.resolve(PAGE), """
                <import>cell.html as cell</import>
                <template>
                    <cell for:="row, i in rows" track-by="id" x:="y" y:="x" row-height="28px">
                        <text text="{{i}}:{{row.name}}"/>
                    </cell>
                </template>
                """);
        files.getNode(PAGE).orElseThrow().retryReload();
        var left = Map.of("id", "a", "name", "left");
        var right = Map.of("id", "b", "name", "right");
        var initial = CODEC.fromMap(Map.of("x", "X", "y", "Y", "rows", List.of(left, right)));
        page.submit(initial);
        var rows = draw(page).rootList();
        check(childText(rows.getFirst()).equals(List.of("1:left")) && text(rows.getFirst()).equals("Y/X"),
                "组件参数按原始行交叉绑定，插槽保留父作用域的行变量");
        page.submit(initial.with("rows", List.of(right, left)));
        var reordered = draw(page).rootList();
        check(reordered.getFirst() == rows.getLast() && childText(reordered.getFirst()).equals(List.of("1:right")),
                "track-by 重排复用对应行并更新投影序号");
    }

    private static List<String> childText(RenderRoot root) {
        return root.rootList().stream().map(HtmlFrameCheck::text).toList();
    }

    private static DataObject rows(boolean visible, List<String> rows) {
        return CODEC.fromMap(Map.of("visible", visible, "rows", rows));
    }

    private static DataObject data(String label) {
        return CODEC.builder().put("label", label).build();
    }

    private static RenderNode caption(RenderRoot root) { return root.nodes().getFirst(); }
    private static String text(RenderRoot root) { return caption(root).values().get("text"); }

    private static RenderRoot draw(HtmlPageImpl page) {
        var rendered = new AtomicReference<RenderRoot>();
        page.frame(BOUNDS, rendered::set);
        if (page.lastError().isPresent()) throw new AssertionError("页面更新失败", page.lastError().get());
        check(rendered.get() != null && rendered.get().ready(), "本帧未绘制已完成的页面");
        return rendered.get();
    }

    private static void rejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("更新帧之外不得写入树");
        } catch (IllegalStateException expected) {
            // 应由页面实际更新帧提供写入资格。
        }
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}
