package org.blackhuhu.commandsystem.subsystem.html;

import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.register_list.HtmlMethodRegister;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** 一次客户端运行的登记结果。只在装配线程写入，发布后按键独立懒加载。 */
final class HtmlTable<M, A extends Annotation> implements HtmlRegistry.Table<M, A> {
    private record Entry<M, A>(A declaration, Supplier<? extends M> method) {}

    private final HtmlMethodRegister<M, A> source;
    private volatile Map<String, Entry<M, A>> entries = new LinkedHashMap<>();
    private Set<String> publishedKeys;

    HtmlTable(HtmlMethodRegister<M, A> source) {
        this.source = source;
    }

    void install() {
        source.install(this);
    }

    @Override public void register(Class<? extends M> type) {
        Objects.requireNonNull(type);
        if (publishedKeys != null) throw new IllegalStateException("HTML 注册表已发布");
        A declaration = source.declaration(type);
        String key = source.key(declaration);
        if (entries.containsKey(key)) throw new IllegalArgumentException("重复的 HTML 注册键 " + key);
        entries.put(key, new Entry<>(declaration, RegistrationFactory.lazy(type)));
    }

    /** 键快照与实例缓存分开，调用方保留 keys() 不会延长本端扩展实例的寿命。 */
    void publish() {
        publishedKeys = Collections.unmodifiableSet(new LinkedHashSet<>(entries.keySet()));
    }

    /** 按注解指定的阶段、顺序和键排序，不能触发排布或渲染方法的构造。 */
    void publish(Comparator<A> order) {
        var keys = new ArrayList<>(entries.keySet());
        keys.sort(Comparator.<String, A>comparing(key -> entries.get(key).declaration(), order)
                .thenComparing(Comparator.naturalOrder()));
        publishedKeys = Collections.unmodifiableSet(new LinkedHashSet<>(keys));
    }

    void close() {
        entries = null;
    }

    private Map<String, Entry<M, A>> current() {
        var table = entries;
        if (table == null) throw new IllegalStateException("HTML 注册表已关闭");
        return table;
    }

    @Override public Set<String> keys() {
        var table = current();
        return publishedKeys != null ? publishedKeys : Collections.unmodifiableSet(table.keySet());
    }

    @Override public Optional<A> declaration(String key) {
        var entry = current().get(source.normalize(key));
        return entry == null ? Optional.empty() : Optional.of(entry.declaration());
    }

    @Override public Optional<M> get(String key) {
        var entry = current().get(source.normalize(key));
        if (entry == null) return Optional.empty();
        M method;
        try {
            method = entry.method().get();
        } catch (RuntimeException | LinkageError failure) {
            throw new IllegalStateException("HTML 扩展构造失败 " +
                    entry.declaration().annotationType().getSimpleName() + " / " + key, failure);
        }
        current(); // 构造期间可能已关闭客户端，不能再交付旧实例。
        return Optional.of(method);
    }
}
