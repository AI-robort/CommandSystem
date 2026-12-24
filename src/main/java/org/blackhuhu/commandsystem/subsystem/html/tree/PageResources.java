package org.blackhuhu.commandsystem.subsystem.html.tree;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** 当前版和候选版可以持有同一个实例，丢弃其中一版只回收其独占的资源。 */
final class PageResources {
    private static final System.Logger LOGGER = System.getLogger(PageResources.class.getName());
    private final Set<AutoCloseable> held = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<AutoCloseable> order = new ArrayList<>();

    void add(Object instance) {
        if (instance instanceof AutoCloseable resource && held.add(resource)) order.add(resource);
    }

    boolean isEmpty() { return order.isEmpty(); }

    void releaseExcept(PageResources keep) {
        if (this == keep) return; // 局部更新沿用上一版全部实例。
        for (var item : order.reversed()) {
            if (keep != null && keep.held.contains(item)) continue;
            try { item.close(); }
            catch (Exception error) { LOGGER.log(System.Logger.Level.WARNING, "释放 HTML 页面资源失败", error); }
        }
        held.clear();
        order.clear();
    }
}
