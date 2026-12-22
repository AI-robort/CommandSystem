package org.blackhuhu.commandsystem.api.module;

import org.blackhuhu.commandsystem.api.Context;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.ModuleHandle;
import org.blackhuhu.commandsystem.module.ModuleChain;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

/** 直接使用项目的无参工厂、DataObject 与 NeoForge Lazy，无需启动客户端。 */
public final class ModuleHandleCheck {
    private static final DataCodecRegistry CODEC = DataObjectTypeRegister.builtins().create();
    private static final AtomicInteger constructions = new AtomicInteger();

    private static class Probe implements Module {
        private DataObject data;
        private Context received;
        private int initCalls;
        private int saves;
        private boolean rejectSave;

        private Probe() { constructions.incrementAndGet(); }

        @Override public void init(Context context) {
            var data = context.data();
            initCalls++;
            if (data.get("name").isPresent() && data.get("name").orElseThrow().toJava(String.class).equals("fail")) {
                throw new IllegalArgumentException("拒绝初始化");
            }
            this.data = data;
            received = context;
        }

        @Override public void saveOnRelease() {
            if (rejectSave) throw new IllegalStateException("保存失败");
            saves++;
        }

        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public boolean release(String key) { return false; }
    }

    private static final class NoDefaultConstructor extends Probe {
        private NoDefaultConstructor(DataObject ignored) {}
    }

    public static void main(String[] args) throws Exception {
        var first = fromMap(CODEC, Map.of("name", "first"));
        var second = fromMap(CODEC, Map.of("name", "second"));
        var failed = fromMap(CODEC, Map.of("name", "fail"));
        var handle = new ModuleHandle<>(Probe.class);
        check(handle.type() == Probe.class && !handle.release(), "未加载时不应释放");
        check(constructions.get() == 0, "登记、类型检查或释放意外触发构造");
        try {
            new ModuleHandle<>(NoDefaultConstructor.class);
            throw new AssertionError("登记时应拒绝缺少无参构造器的类");
        } catch (IllegalArgumentException expected) {
            check(expected.getCause() instanceof NoSuchMethodException, "缺少构造器时保留原因");
        }

        Probe a = concurrentFirstUse(handle);
        check(a.received.data() == a.data, "默认上下文多次取值应返回同一份初值");
        check(a.data.values().isEmpty() && constructions.get() == 1 && a.initCalls == 1,
                "并发首次访问只构造一次，并用空快照初始化一次");
        var pending = new CompletableFuture<String>();
        var waiting = handle.invoke(module -> {
            check(module == a && !handle.release(), "桥接执行中禁止释放");
            return pending;
        }).toCompletableFuture();
        waiting.cancel(false);
        check(!handle.release() && a.saves == 0, "取消等待不能释放仍挂起的工作");
        pending.complete("done");
        a.rejectSave = true;
        try {
            handle.release();
            throw new AssertionError("保存失败不能释放");
        } catch (IllegalStateException expected) {
            check(handle.get() == a && a.initCalls == 1, "保存失败应保留原实例");
        }
        a.rejectSave = false;
        check(handle.release() && !handle.release() && a.saves == 1, "重复释放不构造、不重复保存");
        Probe b = handle.invoke(CompletableFuture::completedFuture).toCompletableFuture().join();
        check(b != a && b.data.values().isEmpty() && b.initCalls == 1, "未指定数据时重建仍用空快照初始化一次");
        check(handle.get() == b && constructions.get() == 2, "重建后直接查询应共享实例");
        handle.init(first);
        check(b.data == first && b.initCalls == 2, "默认初始化后应立即将新快照交给原实例");
        check(handle.invoke(m -> { throw new IllegalStateException(); }).toCompletableFuture()
                .isCompletedExceptionally(), "同步异常应结束调用");
        check(handle.invoke(m -> CompletableFuture.failedFuture(new IllegalStateException()))
                .toCompletableFuture().isCompletedExceptionally() && handle.release(), "异常调用不能泄漏占用");

        var retry = new ModuleHandle<>(Probe.class);
        retry.init(failed);
        check(retry.invoke(m -> { throw new AssertionError("未初始化成功就执行桥接"); })
                .toCompletableFuture().isCompletedExceptionally(), "初始化失败应传给调用方");
        check(!retry.release() && constructions.get() == 3, "失败的实例不能进入缓存");
        retry.init(first);
        check(retry.get().data == first && constructions.get() == 4, "更新快照后使用全新实例重试");
        updateInitData(first, second, failed);
        typedContext(first, second, failed);
        chain(first, second, failed);
        System.out.println("ModuleHandleCheck passed");
    }

    private record NamedContext(DataObject data, String name) implements Context {}

    private static void typedContext(DataObject first, DataObject second, DataObject failed) {
        var handle = new ModuleHandle<>(Probe.class);
        var initial = new NamedContext(first, "initial");
        var update = new NamedContext(second, "update");
        handle.init(initial);
        var probe = handle.get();
        check(probe.received == initial && probe.initCalls == 1, "首次使用丢失自定义上下文");
        handle.init(update);
        check(probe.received == update && probe.data == second && initial.data() == first, "刷新未传递完整上下文");
        try {
            handle.init(new NamedContext(failed, "failed"));
            throw new AssertionError("错误上下文刷新应失败");
        } catch (IllegalStateException expected) {
            check(probe.received == update, "失败刷新替换了原上下文");
        }
        check(handle.release() && handle.get().received == update, "重建必须使用上次成功的自定义上下文");
    }

    private static final class Level extends Probe {
        static final List<String> events = new ArrayList<>();
        private String name;

        @Override public void init(Context context) {
            super.init(context);
            name = context.data().get("name").orElseThrow().toJava(String.class);
            events.add("init " + name);
        }

        @Override public void saveOnRelease() { events.add("save " + name); }
    }

    private static final class Node extends ModuleChain {
        private final List<Node> children = new ArrayList<>();

        Node(Node parent, DataObject data) {
            super(parent, new ModuleHandle<>(Level.class));
            if (parent != null) parent.children.add(this);
            initialize(data);
        }

        @Override protected List<Node> children() { return children; }

        CompletableFuture<Void> call(CompletableFuture<Void> work) {
            return invokeChain(module -> work).toCompletableFuture();
        }
    }

    private static void chain(DataObject first, DataObject second, DataObject failed) {
        var root = new Node(null, first);
        var branch = new Node(root, second);
        var leaf = new Node(branch, first.with("name", fromJava(CODEC, "leaf")));
        new Node(root, failed);
        var work = new CompletableFuture<Void>();
        var waiting = leaf.call(work);
        check(Level.events.equals(List.of("init first", "init second", "init leaf")),
                "叶节点首次调用按根到叶的顺序加载，兄弟节点不参与");
        waiting.cancel(false);
        check(!leaf.release() && !branch.release() && !root.release(),
                "取消等待后，异步工作仍需占用整条链");
        work.complete(null);
        check(root.release() && Level.events.equals(List.of("init first", "init second", "init leaf",
                "save leaf", "save second", "save first")), "保存与初始化的顺序相反");
        Level.events.clear();
        var bad = new Node(null, failed);
        check(new Node(bad, second).call(CompletableFuture.completedFuture(null)).isCompletedExceptionally()
                && Level.events.isEmpty(), "父项初始化失败时不能继续向下加载");
    }

    private static void updateInitData(DataObject first, DataObject second, DataObject failed) throws Exception {
        int before = constructions.get();
        var handle = new ModuleHandle<>(Probe.class);
        var registry = Map.of("probe", handle);
        registry.get("probe").init(first);
        registry.get("probe").init(second);
        check(constructions.get() == before && !handle.release(), "更新未加载句柄不能触发构造");

        Probe current = concurrentFirstUse(handle);
        check(current.data == second && current.initCalls == 1 && constructions.get() == before + 1,
                "只用最新快照初始化一次");
        registry.get("probe").init(first);
        check(current.data == first && current.initCalls == 2, "已加载实例应立即收到新快照");
        check(handle.get() == current && handle.invoke(m -> CompletableFuture.completedFuture(m.data))
                .toCompletableFuture().join() == first && current.initCalls == 2, "查询和桥接复用同一实例，不重复刷新");
        try {
            handle.init(failed);
            throw new AssertionError("刷新失败应向上级报告");
        } catch (IllegalStateException expected) {
            check(expected.getCause() instanceof IllegalArgumentException && handle.get() == current,
                    "刷新失败后应保留原实例和异常原因");
        }
        check(handle.release(), "刷新后应能释放");
        Probe restored = handle.invoke(CompletableFuture::completedFuture).toCompletableFuture().join();
        check(restored != current && restored.data == first && restored.initCalls == 1,
                "重建使用上次成功刷新的快照，不能使用失败的快照");
        check(handle.release(), "重建后应能再次释放");
        handle.init(second);
        check(constructions.get() == before + 2, "释放后更新快照不能提前重建");
        check(handle.get().data == second && handle.get().initCalls == 1, "下一轮创建使用释放后传入的数据");
    }

    private static Probe concurrentFirstUse(ModuleHandle<Probe> handle) throws Exception {
        int workers = 16;
        var start = new CyclicBarrier(workers);
        var results = new ArrayList<Future<Probe>>();
        try (var pool = Executors.newFixedThreadPool(workers)) {
            for (int i = 0; i < workers; i++) {
                boolean bridge = (i & 1) == 0;
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    Probe result = bridge
                            ? handle.invoke(CompletableFuture::completedFuture).toCompletableFuture().join()
                            : handle.get();
                    check(result.data != null && result.initCalls == 1, "调用方应收到已初始化一次的实例");
                    return result;
                }));
            }
            Probe first = results.getFirst().get(10, TimeUnit.SECONDS);
            for (var result : results) check(result.get(10, TimeUnit.SECONDS) == first, "多个入口应共用实例");
            return first;
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
