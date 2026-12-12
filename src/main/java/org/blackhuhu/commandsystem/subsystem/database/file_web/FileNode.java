package org.blackhuhu.commandsystem.subsystem.database.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.io.IOException;
import java.lang.reflect.Array;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

/** 节点身份稳定。所有可变状态与父子关系统一由所属文件网的锁保护。 */
class FileNode<T> implements WebNode<T> {
    final FileWebRuntime owner;
    final WebNodeFactory<T> factory;
    final String canonical;
    final Path watched;
    final Set<Branch<?>> parents = new LinkedHashSet<>();
    final Set<DirtyMarkTransfer> listeners = Collections.newSetFromMap(new WeakHashMap<>());
    Map<String, WebNode<?>> children = Map.of();
    Set<Path> retryFiles = Set.of();
    WebNode.Snapshot<T> snapshot;
    Throwable error;
    int holds;

    private FileNode(FileWebRuntime owner, String path, WebNodeFactory<T> factory) {
        this.owner = owner;
        this.canonical = path;
        this.factory = factory;
        watched = FileSources.watchedFile(path);
    }

    static <T> FileNode<T> create(FileWebRuntime owner, String path, WebNodeFactory<T> factory) {
        return factory instanceof WebNodeFactory.WithImports<T> imports
                ? new Branch<>(owner, path, imports) : new FileNode<>(owner, path, factory);
    }

    @Override public String path() { return FileWebRuntime.FILE_PREFIX + canonical; }

    @Override
    public Set<ImportWebNode<?>> parents() {
        synchronized (owner) {
            return Set.copyOf(parents);
        }
    }

    @Override public WebNode.Snapshot<T> read() { return read(null); }

    @Override
    public WebNode.Snapshot<T> read(DirtyMarkTransfer dirty) {
        synchronized (owner) {
            if (snapshot == null) throw new IllegalStateException("节点已回收 " + path());
            if (dirty != null) listeners.add(dirty);
            return snapshot;
        }
    }

    @Override
    public Optional<Throwable> updateError() {
        synchronized (owner) {
            return Optional.ofNullable(error);
        }
    }

    @Override public void retryReload() throws IOException { owner.reload(this); }

    void publish(T data, Map<String, WebNode<?>> links) {
        snapshot = new LeafSnapshot<>(data, Revision.next());
    }

    /** 二进制等数组既不能由工厂在发布后改写，也不能在读取时泄露给其他账号。 */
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

    /** 只保留本次发布的刻度，调用方无法把生产戳强转后推进。 */
    private record Revision(long value) implements Stamp {
        static Revision next() {
            var stamp = new ProducerStamp();
            stamp.now();
            return new Revision(stamp.value());
        }

        @Override public boolean same(Stamp other) { return other != null && other.value() == value; }
    }

    static final class Branch<T> extends FileNode<T> implements ImportWebNode<T> {
        private Branch(FileWebRuntime owner, String path, WebNodeFactory.WithImports<T> factory) {
            super(owner, path, factory);
        }

        @Override
        void publish(T data, Map<String, WebNode<?>> links) {
            unlink();
            children = links;
            for (var child : links.values()) ((FileNode<?>) child).parents.add(this);
            snapshot = new BranchSnapshot<>(data, Revision.next(), links);
        }

        void unlink() {
            for (var child : children.values()) ((FileNode<?>) child).parents.remove(this);
            children = Map.of();
        }

        @Override public ImportWebNode.Snapshot<T> read() { return read(null); }

        @Override
        public ImportWebNode.Snapshot<T> read(DirtyMarkTransfer dirty) {
            return (ImportWebNode.Snapshot<T>) super.read(dirty);
        }
    }
}
