package org.blackhuhu.commandsystem.subsystem.database.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.lang.reflect.Array;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

/** 数据、文件戳和引用关系由所属文件网一次发布。每个根持有各自的原标记。 */
class FileNode<T> implements WebNode<T> {
    final FileWebRuntime owner;
    final FileSource.Identity identity;
    final WebNodeFactory<T> factory;
    final String path;
    final Set<Branch<?>> parents = new LinkedHashSet<>();
    final Set<DirtyMarkTransfer> listeners = Collections.newSetFromMap(new WeakHashMap<>());
    Map<String, WebNode<?>> children = Map.of();
    WebNode.Snapshot<T> snapshot;
    Throwable error;

    private FileNode(FileWebRuntime owner, FileSource.Identity identity, String path, WebNodeFactory<T> factory) {
        this.owner = owner;
        this.identity = identity;
        this.path = path;
        this.factory = factory;
    }

    static <T> FileNode<T> create(FileWebRuntime owner, FileSource.Identity identity, String path, WebNodeFactory<T> factory) {
        return factory instanceof WebNodeFactory.WithImports<T> imports
                ? new Branch<>(owner, identity, path, imports) : new FileNode<>(owner, identity, path, factory);
    }

    @Override public String path() { return path; }

    @Override
    public Set<ImportWebNode<?>> parents() {
        synchronized (owner) {
            return Set.copyOf(parents);
        }
    }

    @Override
    public boolean needsRebuild(Stamp fileStamp) {
        Objects.requireNonNull(fileStamp);
        synchronized (owner) {
            return snapshot == null || !snapshot.stamp().same(fileStamp);
        }
    }

    @Override
    public WebNode.Snapshot<T> read(DirtyMarkTransfer dirty) {
        Objects.requireNonNull(dirty);
        synchronized (owner) {
            if (snapshot == null) throw new IllegalStateException("节点已回收 " + path);
            owner.checkSubscription(this, dirty);
            return snapshot;
        }
    }

    @Override
    public Optional<Throwable> updateError() {
        synchronized (owner) {
            return Optional.ofNullable(error);
        }
    }

    /** 创建候选快照时完成类型检查及复制，提交阶段只修改引用。 */
    Runnable prepare(Object data, Stamp stamp, Map<String, WebNode<?>> links) {
        var next = new LeafSnapshot<>(factory.type().cast(data), stamp);
        return () -> snapshot = next;
    }

    @SuppressWarnings("unchecked")
    private static <T> T copyArray(T data) {
        if (!data.getClass().isArray()) return data;
        int length = Array.getLength(data);
        var copy = Array.newInstance(data.getClass().componentType(), length);
        System.arraycopy(data, 0, copy, 0, length);
        if (copy instanceof Object[] values) {
            for (int i = 0; i < values.length; i++) {
                if (values[i] != null && values[i].getClass().isArray()) values[i] = copyArray(values[i]);
            }
        }
        return (T) copy;
    }

    private record LeafSnapshot<T>(T data, Stamp stamp) implements WebNode.Snapshot<T> {
        LeafSnapshot { data = copyArray(data); }
        @Override public T data() { return copyArray(data); }
    }

    private record BranchSnapshot<T>(T data, Stamp stamp, Map<String, WebNode<?>> children)
            implements ImportWebNode.Snapshot<T> {
        BranchSnapshot { data = copyArray(data); }
        @Override public T data() { return copyArray(data); }
    }

    static final class Branch<T> extends FileNode<T> implements ImportWebNode<T> {
        private Branch(FileWebRuntime owner, FileSource.Identity identity, String path, WebNodeFactory<T> factory) {
            super(owner, identity, path, factory);
        }

        @Override
        Runnable prepare(Object data, Stamp stamp, Map<String, WebNode<?>> links) {
            var next = new BranchSnapshot<>(factory.type().cast(data), stamp, links);
            return () -> {
                unlink();
                children = links;
                for (var child : links.values()) ((FileNode<?>) child).parents.add(this);
                snapshot = next;
            };
        }

        void unlink() {
            for (var child : children.values()) ((FileNode<?>) child).parents.remove(this);
            children = Map.of();
        }

        @Override
        public ImportWebNode.Snapshot<T> read(DirtyMarkTransfer dirty) {
            return (ImportWebNode.Snapshot<T>) super.read(dirty);
        }
    }
}
