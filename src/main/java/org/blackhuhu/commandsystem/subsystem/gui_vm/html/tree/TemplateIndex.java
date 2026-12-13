package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.file.TemplateTable;

import java.util.*;

/** 位置键与别名按文档顺序保存。发布后不允许再写入。 */
final class TemplateIndex<K,V> implements TemplateTable<K,V> {
    private Map<K,V> items = new LinkedHashMap<>();
    void freeze() { items = Collections.unmodifiableMap(items); }
    public V put(K key, V value) { return items.put(key, value); }
    public void sort(Comparator<? super K> comparator) {
        var keys = new ArrayList<>(items.keySet());
        keys.sort(comparator);
        for (K key : keys) items.put(key, items.remove(key));
    }
    public List<K> keys() { return List.copyOf(items.keySet()); }
    public Map<K,V> entries() { return Collections.unmodifiableMap(items); }
    public V get(K key) { return items.get(key); }
    public boolean contains(K key) { return items.containsKey(key); }
    public int size() { return items.size(); }
}
