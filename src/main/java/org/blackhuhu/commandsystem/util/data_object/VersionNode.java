package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** 弱反向边只用于提交。读取和转换不扫描子树，业务代码不在提交锁内运行。 */
abstract class VersionNode {
    record Tick(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    // 保护短暂的多节点发布和成环检查。转换器在锁外执行，互不相关的帧可并行读取。
    private static final Object PUBLISH = new Object();
    private static volatile boolean publishing;
    private final ProducerStamp producer = new ProducerStamp();
    private volatile Tick tick = advance();
    private final ArrayList<WeakReference<VersionNode>> parents = new ArrayList<>(1);
    boolean readOnly;

    private Tick advance() {
        producer.now();
        return new Tick(producer.value());
    }

    public final Stamp stamp() {
        if (publishing) synchronized (PUBLISH) { return tick; }
        return tick;
    }

    final synchronized void attach(VersionNode parent) {
        for (int i = parents.size() - 1; i >= 0; i--) {
            VersionNode current = parents.get(i).get();
            if (current == parent) return;
            if (current == null) parents.remove(i);
        }
        parents.add(new WeakReference<>(parent));
    }

    final synchronized void detach(VersionNode parent) {
        parents.removeIf(ref -> ref.get() == null || ref.get() == parent);
    }

    private synchronized void enqueueParents(ArrayDeque<VersionNode> queue) {
        for (int i = parents.size() - 1; i >= 0; i--) {
            VersionNode parent = parents.get(i).get();
            if (parent == null) parents.remove(i);
            else queue.addLast(parent);
        }
    }

    /** 先验证整批，收集旧图中所有父级，再发布。身份去重同时覆盖菱形共享和重复路径。 */
    static void publish(Collection<DataValueImpl> fields, DataValueImpl replacement) {
        if (fields.isEmpty()) return;
        ArrayList<Runnable> notifications = new ArrayList<>();
        synchronized (PUBLISH) {
            Set<VersionNode> affected = Collections.newSetFromMap(new IdentityHashMap<>());
            var queue = new ArrayDeque<VersionNode>(fields);
            for (var field : fields) field.validateCommit(replacement);
            while (!queue.isEmpty()) {
                VersionNode node = queue.removeFirst();
                if (!affected.add(node)) continue;
                if (node.readOnly) throw new UnsupportedOperationException("不能修改已发布的只读数据");
                node.enqueueParents(queue);
            }
            if (replacement != null) {
                replacement.children(child -> {
                    if (affected.contains(child)) throw new IllegalArgumentException("字段提交形成循环引用");
                });
            }
            publishing = true;
            try {
                VersionNode replaced = replacement == null ? null : fields.iterator().next();
                for (VersionNode node : affected) {
                    Tick next = node.advance();
                    node.changed(next, node == replaced ? replacement : null);
                    if (node instanceof ObjectSnapshot object) object.collect(notifications);
                    node.tick = next;
                }
            } finally {
                publishing = false;
            }
        }
        for (Runnable notify : notifications) {
            try { notify.run(); }
            catch (RuntimeException error) {
                System.getLogger(VersionNode.class.getName()).log(System.Logger.Level.WARNING, "数据更新通知失败", error);
            }
        }
    }

    abstract void changed(Tick next, DataValueImpl replacement);
}
