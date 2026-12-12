package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Reader;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** 一个逻辑运行时的内容索引。冻结后可并发查询，枚举声明不触发构造。 */
public final class ControlPackRegistryImpl implements ControlPackRegistry {
    private final Side side;
    private final Table<String, MethodInfo, ControlPackBaker> methods = new Table<>();
    private final Table<String, RenderInfo, ControlPackRenderBaker> bakers = new Table<>();
    private final Table<Format, RenderInfo, Reader<?>> readers = new Table<>();
    private volatile boolean frozen;

    public ControlPackRegistryImpl(Side side) {
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        this.side = side;
    }

    public Side side() { return side; }

    @Override
    public synchronized void registerMethod(MethodInfo info, Supplier<? extends ControlPackBaker> factory) {
        requireOpen();
        requireText(info.key(), "内容键");
        validate(info.implementationVersion(), info.provider());
        methods.add(info.key(), info, factory);
    }

    @Override
    public synchronized void registerRenderBaker(RenderInfo info, Supplier<? extends ControlPackRenderBaker> factory) {
        requireOpen();
        validate(info);
        Objects.requireNonNull(factory);
        if (side != Side.SERVER) throw new IllegalArgumentException("外观生成器只能登记在服务端");
        bakers.add(info.format().type(), info, factory);
    }

    @Override
    public synchronized void registerRenderReader(RenderInfo info, Supplier<? extends Reader<?>> factory) {
        requireOpen();
        validate(info);
        Objects.requireNonNull(factory);
        if (side != Side.CLIENT) throw new IllegalArgumentException("外观读取器只能登记在客户端");
        readers.add(info.format(), info, factory);
    }

    @Override
    public synchronized void freeze() {
        // 最后一次登记与查询之间通过 volatile 发布，业务线程不需要持有登记锁。
        frozen = true;
    }

    public Map<String, MethodInfo> methods() { requireFrozen(); return methods.view; }
    public Map<String, RenderInfo> renderBakers() { requireFrozen(); return bakers.view; }
    public Map<Format, RenderInfo> renderReaders() { requireFrozen(); return readers.view; }

    /** 未登记时返回 null。每个登记项有独立的 Lazy，构造失败后下次可重试。 */
    public ControlPackBaker method(String key) { requireFrozen(); return methods.find(key); }
    public ControlPackRenderBaker renderBaker(String type) { requireFrozen(); return bakers.find(type); }
    public Reader<?> renderReader(Format format) { requireFrozen(); return readers.find(format); }

    private void requireOpen() {
        if (frozen) throw new IllegalStateException("控制包内容登记已结束");
    }

    private void requireFrozen() {
        if (!frozen) throw new IllegalStateException("控制包内容登记尚未结束");
    }

    private static void validate(RenderInfo info) {
        requireText(info.format().type(), "资源类型");
        if (info.format().version() <= 0) throw new IllegalArgumentException("格式版本必须为正整数");
        validate(info.implementationVersion(), info.provider());
    }

    private static void validate(String implementationVersion, String provider) {
        requireText(implementationVersion, "实现版本");
        requireText(provider, "来源模组");
    }

    private static void requireText(String value, String field) {
        if (Objects.requireNonNull(value, field).isBlank()) throw new IllegalArgumentException(field + "不能为空");
    }

    private static final class Table<K, D, T> {
        final Map<K, D> declarations = new LinkedHashMap<>();
        final Map<K, D> view = Collections.unmodifiableMap(declarations);
        final Map<K, Lazy<T>> instances = new LinkedHashMap<>();

        void add(K key, D info, Supplier<? extends T> factory) {
            Objects.requireNonNull(factory);
            if (declarations.putIfAbsent(key, info) != null) {
                throw new IllegalArgumentException("控制包内容登记重复 " + key);
            }
            instances.put(key, Lazy.of(factory::get));
        }

        T find(K key) {
            var instance = instances.get(Objects.requireNonNull(key));
            return instance == null ? null : instance.get();
        }
    }
}
