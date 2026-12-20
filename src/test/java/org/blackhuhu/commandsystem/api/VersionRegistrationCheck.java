package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModClassVisitor;
import net.neoforged.fml.util.thread.SidedThreadGroups;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.blackhuhu.commandsystem.version.VersionManager.Result;
import org.objectweb.asm.ClassReader;

import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 用本项目实际使用的 FML 扫描器验证版本归属和分发，不启动 Minecraft。 */
public final class VersionRegistrationCheck {
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    private @interface Module {}

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    private @interface Secondary {}

    @Version("1.9") @Module @Secondary
    static class Old {
        Old() { throw new AssertionError("落选类不应实例化"); }
        void follow() {}
    }

    @Module @Secondary @Version(" 1.10 ")
    static class New {
        @Module void patrol() {}
    }

    @Module @Version("1.10.0")
    static class Equal {}

    @Module @Secondary
    static class Missing extends Old {}

    @Version("") @Module @Secondary
    static class Empty {}

    @Version("  ") @Module @Secondary
    static class Blank {}

    @Target(ElementType.METHOD)
    private @interface FirstMember {}

    @Target(ElementType.METHOD)
    private @interface SecondMember {}

    @RegisterDataCodec(id = "test:missing")
    static class Unversioned {}

    public static void main(String[] args) throws Exception {
        logicalSides();
        registrationRules();
        memberPhase();
        check(Arrays.equals(Version.class.getAnnotation(Target.class).value(),
                new ElementType[]{ElementType.TYPE}), "版本只能标在类上");

        Map<String, Entry<Lazy<Object>>> entries = new HashMap<>();
        var constructions = new AtomicInteger();
        var versions = new VersionManager<>("server/test", entries);
        check(versions.currentVersion("entity").isEmpty(), "空注册表");
        List<Result> results = new ArrayList<>();
        List<String> received = new ArrayList<>();
        List<String> secondary = new ArrayList<>();
        AutoRegistry.VersionedRegistryHandler versioned = (data, dist, modId, version) -> {
            String name = data.clazz().getClassName();
            received.add(version);
            Lazy<Object> factory = Lazy.of(() -> {
                constructions.incrementAndGet();
                try {
                    return Class.forName(name).getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(name, e);
                }
            });
            results.add(versions.register("entity", new Entry<>(version, modId, name, factory)));
        };
        var handlers = RegistryScan.rules(() -> {
            AutoRegistry.registerVersionedHandler(Module.class, versioned);
            AutoRegistry.registerVersionedHandler(Secondary.class,
                    (data, dist, modId, version) -> secondary.add(data.clazz().getClassName()));
        });

        RegistryScan.scan(read(Old.class, Missing.class), Dist.DEDICATED_SERVER, "base", handlers);
        check(secondary.equals(List.of(Old.class.getName())), "子类不能继承上级注册版本");
        RegistryScan.scan(read(Empty.class, New.class, Blank.class, Equal.class), Dist.DEDICATED_SERVER, "addon", handlers);
        RegistryScan.scan(read(Old.class), Dist.DEDICATED_SERVER, "base", handlers);
        check(received.equals(List.of("1.9", "1.10", "1.10.0", "1.9")),
                "上级处理器只能收到有效且已去除首尾空白的版本 " + received);
        check(secondary.equals(List.of(Old.class.getName(), New.class.getName(), Old.class.getName())),
                "无版本类的所有注册注解都应跳过 " + secondary);
        check(results.equals(List.of(Result.INSERTED, Result.REPLACED, Result.SKIPPED_EQUAL, Result.SKIPPED_LOWER)),
                "版本顺序、缺失或空版本、方法过滤、同版本继续扫描 " + results);
        check(versions.currentVersion("entity").orElseThrow().equals("1.10"), "同版不能改写原声明");
        Entry<Lazy<Object>> selected = entries.get("entity");
        check(selected.provider().equals("addon") && selected.member().equals(New.class.getName()), "整条替换");

        check(constructions.get() == 0, "扫描、比较和查版本都不应构造实例");
        Object instance = concurrentFirstUse(selected.declaration());
        check(instance instanceof New && constructions.get() == 1, "只有胜出类应构造一次");
        var methods = Arrays.stream(instance.getClass().getDeclaredMethods()).map(m -> m.getName()).toList();
        check(methods.equals(List.of("patrol")), "旧类的 follow 不应留在新实例中");
        check(versions.compare("1.0-beta", "1.0") < 0, "预发布版本应低于正式版本");
        System.out.println("VersionRegistrationCheck passed");
    }

    private static void registrationRules() throws Exception {
        var rules = RegistryScan.rules();
        check(rules.containsKey(RegisterDataCodec.class.getName()), "缺少数据编解码器注册规则");
        RegistryScan.scan(read(Unversioned.class), Dist.CLIENT, "client", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        check(!AutoRegistry.isReady(), "登记规则不能提前发布扫描结果");
        try {
            AutoRegistry.registerVersionedHandler(Module.class, (data, dist, modId, version) -> {});
            throw new AssertionError("登记结束后仍可追加规则");
        } catch (IllegalStateException expected) {
            // 注册窗口在扫描前关闭。
        }
    }

    private static void memberPhase() throws Exception {
        var entries = new HashMap<String, Entry<String>>();
        var versions = new VersionManager<>("server/test", entries);
        var seen = new ArrayList<String>();
        Map<Class<? extends Annotation>, AutoRegistry.MemberHandler> members = new HashMap<>();
        members.put(FirstMember.class, (type, dist) -> {
            check(!AutoRegistry.isReady() && type == FirstMember.class && dist == Dist.CLIENT, "二段回调的上下文错误");
            seen.add(entries.get("work").member());
        });
        var rules = RegistryScan.rules(() -> {
            AutoRegistry.registerVersionedHandler(Module.class, (data, dist, mod, version) -> {
                var name = data.clazz().getClassName();
                versions.register("work", new Entry<>(version, mod, name, name));
            }, members);
            AutoRegistry.registerVersionedHandler(Secondary.class, (data, dist, mod, version) -> {},
                    Map.of(SecondMember.class, (type, dist) -> seen.add(type.getName())));
            AutoRegistry.registerVersionedHandler(RegisterDataCodec.class, (data, dist, mod, version) -> {}, null);
            AutoRegistry.registerVersionedHandler(Version.class, (data, dist, mod, version) -> {}, Map.of());
        });
        members.clear();
        RegistryScan.scan(read(Old.class), Dist.CLIENT, "first", rules);
        RegistryScan.scan(read(New.class, Missing.class, Blank.class), Dist.CLIENT, "last", rules);
        check(seen.isEmpty(), "扫描单个模组时抢先注册了下属方法");
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        check(seen.equals(List.of(New.class.getName(), SecondMember.class.getName())), "二段顺序、次数或映射快照错误");

        var failure = new IllegalArgumentException("失败原因");
        var failing = RegistryScan.rules(() -> {
            AutoRegistry.registerVersionedHandler(Module.class, (data, dist, mod, version) -> {},
                    Map.of(FirstMember.class, (type, dist) -> { throw failure; }));
            AutoRegistry.registerVersionedHandler(Secondary.class, (data, dist, mod, version) -> {},
                    Map.of(SecondMember.class, (type, dist) -> seen.add("unexpected")));
        });
        try {
            RegistryScan.registerMembers(failing, Dist.DEDICATED_SERVER);
            throw new AssertionError("忽略了下属注册失败");
        } catch (RuntimeException stopped) {
            check(stopped.getCause() == failure && seen.size() == 2 && !AutoRegistry.isReady(),
                    "下属注册失败后必须停止并保留失败原因");
        }
    }

    private static Object concurrentFirstUse(Lazy<Object> factory) throws Exception {
        int workers = 8;
        var start = new CyclicBarrier(workers);
        List<Future<Object>> calls = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(workers)) {
            for (int i = 0; i < workers; i++) {
                calls.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return factory.get();
                }));
            }
            Object first = calls.getFirst().get(10, TimeUnit.SECONDS);
            for (var call : calls) {
                check(call.get(10, TimeUnit.SECONDS) == first, "并发首次调用必须取得同一实例");
            }
            check(factory.get() == first, "后续调用应复用已构造的实例");
            return first;
        }
    }

    /** 保持 FML 的插入顺序，并让重复遍历同一文件的注解在测试中直接失败。 */
    private static final class SinglePassScanData extends ModFileScanData {
        private final Set<AnnotationData> annotations = new LinkedHashSet<>() {
            private boolean iterated;

            @Override
            public Iterator<AnnotationData> iterator() {
                check(!iterated, "同一文件的注解被重复扫描");
                iterated = true;
                return super.iterator();
            }
        };

        @Override
        public Set<AnnotationData> getAnnotations() {
            return annotations;
        }
    }

    static ModFileScanData read(Class<?>... types) throws Exception {
        var data = new SinglePassScanData();
        for (Class<?> type : types) {
            var visitor = new ModClassVisitor();
            new ClassReader(type.getName()).accept(visitor,
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            visitor.buildData(data.getClasses(), data.getAnnotations());
        }
        return data;
    }

    private static void logicalSides() throws Exception {
        check(Side.COMMON.directory().equals("common"), "公共目录名错误");
        try (var client = Executors.newSingleThreadExecutor(SidedThreadGroups.CLIENT);
             var server = Executors.newSingleThreadExecutor(SidedThreadGroups.SERVER);
             var virtual = Executors.newVirtualThreadPerTaskExecutor()) {
            check(client.submit(Side::current).get() == Side.CLIENT
                    && client.submit(Side::currentDirectory).get().equals("client"), "客户端目录错误");
            check(server.submit(Side::current).get() == Side.SERVER
                    && server.submit(Side::currentDirectory).get().equals("server"), "服务端目录错误");
            check(virtual.submit(VersionRegistrationCheck::unknownSide).get() && unknownSide(),
                    "无端别标记的线程不能猜测目录");
        }
    }

    private static boolean unknownSide() {
        try { Side.currentDirectory(); }
        catch (IllegalStateException expected) { return true; }
        return false;
    }

    private static void check(boolean passed, String message) {
        if (!passed) {
            throw new AssertionError(message);
        }
    }
}
