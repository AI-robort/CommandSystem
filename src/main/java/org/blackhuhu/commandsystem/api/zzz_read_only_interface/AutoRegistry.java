package org.blackhuhu.commandsystem.api.zzz_read_only_interface;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.Type;

import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 自动注册分两阶段。第一阶段只分发直接声明非空 {@link Version} 的上级类。
 * 缺少版本或版本全为空白时，在调用处理器前跳过整个类。处理器仍自行判断端别，
 * 在各自的表中按键选版。全部模组扫描结束后，
 * 依次调用各处理器的 {@link MemberHandler}，由处理器直接遍历自己的表登记下属方法。
 *
 * <p>两阶段都只登记声明。各逻辑端启动时从已完成的声明表装配自己的运行时，
 * 业务实例仍按需创建。落选实现的下属方法从未进入可用表，无需为其保留失效入口。
 */
public final class AutoRegistry {

    private AutoRegistry() {
    }

    private static final Type VERSION = Type.getType(Version.class);
    private static Map<String, VersionedRegistryHandler> registering;
    private static boolean started;
    private static volatile boolean ready;

    /** 所有模组的上级声明和下属方法均已登记成功，允许各逻辑端装配。两阶段内均为 false。 */
    public static boolean isReady() {
        return ready;
    }

    /** 不需要下属扫描的版本化规则，等价于第三个参数传 null。 */
    public static void registerVersionedHandler(Class<? extends Annotation> annotation, VersionedRegistryHandler handler) {
        registerVersionedHandler(annotation, handler, null);
    }

    /**
     * 各物理端共用同一份规则清单。第一阶段由 handler 选版，全部模组扫描结束后才运行下属注册。
     * @param annotation 上级注册注解
     * @param handler 处理上级类声明的注册方法
     * @param members 方法注解到下属注册方法的映射，登记时复制。null 或空表表示跳过下属扫描
     */
    public static synchronized void registerVersionedHandler(Class<? extends Annotation> annotation,
                                                              VersionedRegistryHandler handler,
                                                              Map<Class<? extends Annotation>, MemberHandler> members) {
        if (registering == null) throw new IllegalStateException("仅允许在核心登记阶段添加扫描规则");
        Objects.requireNonNull(handler);
        String name = annotation.getName();
        var rule = members == null || members.isEmpty() ? handler : new WithMembers(handler, Map.copyOf(members));
        if (registering.putIfAbsent(name, rule) != null)
            throw new IllegalStateException("重复注册 AutoRegistry Handler: " + name);
    }

    private record WithMembers(VersionedRegistryHandler parent, Map<Class<? extends Annotation>, MemberHandler> members)
            implements VersionedRegistryHandler {
        @Override public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version)
                throws Throwable {
            parent.register(data, dist, modId, version);
        }
    }

    /** 一次扫描共用一张规则表，登记结束后不再接受新规则。 */
    static Map<String, VersionedRegistryHandler> rules() {
        return rules(AutoRegistryHandler::registerAll);
    }

    static synchronized Map<String, VersionedRegistryHandler> rules(Runnable register) {
        if (registering != null) throw new IllegalStateException("正在登记扫描规则");
        registering = new LinkedHashMap<>();
        try {
            register.run();
            return Collections.unmodifiableMap(registering);
        } finally {
            registering = null;
        }
    }

    /**
     * 模组构造期由主线程调用一次，扫描开始前关闭规则登记。
     * 所有模组文件的第一阶段都成功后才开始第二阶段。任一阶段失败即停止，
     * 保留失败原因，不发布就绪状态，也不自动回退或重复扫描。
     */
    public static synchronized void init() {
        if (started) {
            throw new IllegalStateException("AutoRegistry 已启动");
        }
        started = true;
        Dist dist = FMLEnvironment.dist;
        var handlers = rules();
        for (ModFileScanData scanData : ModList.get().getAllScanData()) {
            String modId = scanData.getIModInfoData()
                    .getFirst()
                    .getMods()
                    .getFirst()
                    .getModId();
            scan(scanData, dist, modId, handlers);
        }
        registerMembers(handlers, dist);
        ready = true;
    }

    static void registerMembers(Map<String, VersionedRegistryHandler> handlers, Dist dist) {
        for (var rule : handlers.entrySet()) {
            if (!(rule.getValue() instanceof WithMembers parent)) continue;
            for (var member : parent.members().entrySet()) {
                try {
                    member.getValue().register(member.getKey(), dist);
                } catch (Throwable failure) {
                    throw new RuntimeException("下属方法注册失败 " + rule.getKey() + " / " + member.getKey().getName(),
                            failure);
                }
            }
        }
    }

    private record Match(ModFileScanData.AnnotationData data, VersionedRegistryHandler handler) {}

    static void scan(ModFileScanData scanData, Dist dist, String modId,
                     Map<String, ? extends VersionedRegistryHandler> handlers) {
        // FML 4.0.45 的 ModClassVisitor 逐类写入 LinkedHashSet，类内注解顺序不固定。
        Type owner = null;
        String version = "";
        List<Match> matches = new ArrayList<>();
        for (var data : scanData.getAnnotations()) {
            if (data.targetType() != ElementType.TYPE) continue;
            if (!data.clazz().equals(owner)) {
                if (!matches.isEmpty()) {
                    dispatch(matches, version, dist, modId);
                    matches.clear();
                }
                owner = data.clazz();
                version = "";
            }
            if (VERSION.equals(data.annotationType())) {
                version = data.annotationData().get("value") instanceof String value ? value.strip() : "";
                continue;
            }
            var handler = handlers.get(data.annotationType().getClassName());
            if (handler != null) {
                matches.add(new Match(data, handler));
            }
        }
        dispatch(matches, version, dist, modId);
    }

    private static void dispatch(List<Match> matches, String version, Dist dist, String modId) {
        // 同一类可能带多条注册注解。统一检查一次，缺少版本时不调用任何上级处理器。
        if (matches.isEmpty()) return;
        if (!VersionManager.hasVersion(version, modId, matches.getFirst().data().clazz().getClassName())) return;
        for (Match match : matches) {
            var data = match.data();
            try {
                match.handler().register(data, dist, modId, version);
            } catch (Throwable e) {
                throw new RuntimeException("AutoRegistry 注册失败: " + modId + " / " + data.memberName(), e);
            }
        }
    }

    /** 接收具备版本的上级类声明。处理器自行判断端别和业务契约，按当前表的键比较版本。 */
    @FunctionalInterface
    public interface VersionedRegistryHandler {
        /** @param version 当前类直接声明的非空实现版本，扫描器已去除首尾空白。 */
        void register(ModFileScanData.AnnotationData annotation, Dist dist, String modId, String version) throws Throwable;
    }

    /**
     * 第二阶段按上级规则的登记顺序执行，每个映射项同步调用一次。各项不依赖 Map 的迭代顺序。
     * 处理器复用第一阶段保存的各端注册表，只扫描胜出类直接声明、带指定注解的方法。
     * 下属方法不要求版本注解，沿用胜出类的来源和版本，不再选版，也不递归扫描。
     */
    @FunctionalInterface
    public interface MemberHandler {
        /**
         * 登记未绑定的方法声明，跳过合成方法和编译器桥接方法。同名重载按 JVM 描述符区分。
         * 不修改上级表，不构造或调用业务实例。需要独立选版的类单独登记为上级。
         * @param annotation 本映射项指定的方法注解类型
         * @param dist 本轮扫描的物理端，独立服务端不得加载客户端业务类
         * @throws Throwable 下属方法扫描、校验或登记失败，终止本轮注册
         */
        void register(Class<? extends Annotation> annotation, Dist dist) throws Throwable;
    }
}
