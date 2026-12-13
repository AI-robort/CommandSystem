package org.blackhuhu.commandsystem.api.sub_system.html.file;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 有序模板键及其映射。构建期间允许写入和重排，发布后不再修改。
 * 位置键和别名可以指向同一个模板，排序只改变键的遍历顺序。
 *
 * @param <K> 模板键类型
 * @param <V> 模板类型
 */
public interface TemplateTable<K, V> {
    /** 首次插入时追加键并返回 null。替换值时保持原位置并返回原值。键和值均不得为 null。 */
    V put(K key, V value);

    /** 按指定比较器重排键。 */
    void sort(Comparator<? super K> comparator);

    /** 以当前顺序返回只读键快照。 */
    List<K> keys();

    /** 返回键到值的只读映射快照。 */
    Map<K, V> entries();

    /** 查询不存在的键时返回 null。 */
    V get(K key);

    boolean contains(K key);

    int size();
}
