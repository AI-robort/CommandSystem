package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.lua_code_library.*;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaImage;
import org.blackhuhu.commandsystem.util.infrastructure.MarkPool;

import java.util.*;
import java.util.function.BiFunction;

/** 调用持有选定的执行图，空闲 Ref 只记模板、代码戳和按导入路径分开的私有值。 */
public final class LuaRefImpl implements LuaRef {
    final LuaCodeLibraryImpl library;
    final LuaCodePageImpl page;
    final Runnable changed;
    private final RenderContext renderContext;
    private final UUID key;
    private final int id = MarkPool.next(this);
    private final String address = "lua:" + id + ":" + UUID.randomUUID();
    private volatile LuaNode root;
    private final ThreadLocal<LuaNode> frameRoot = new ThreadLocal<>();
    private volatile Throwable problem;
    private volatile boolean closing, closed;
    private Invocation replaying;
    int active;

    LuaRefImpl(LuaCodeLibraryImpl library, LuaCodePageImpl page, Snapshot saved, RenderContext context) {
        this.library = library;
        this.page = page;
        this.renderContext = context;
        changed = context == null ? library.changed : () -> {};
        key = saved == null ? UUID.randomUUID() : saved.refKey();
        closing = LuaSnapshots.Ref.isClosing(saved);
        root = new LuaNode(this, page.current, List.of(), null, saved == null ? null : saved.root(), new int[1]);
    }

    public LuaCodeLibraryImpl library() { return library; }
    /** 非空时永久绑定这一份界面身份，即使失效也不允许回退到普通指令入口。 */
    public RenderContext renderContext() { return renderContext; }
    @Override public UUID refKey() { return key; }
    @Override public int id() { return id; }
    @Override public String address() { return address; }
    @Override public LuaInstance rootInstance() { return page.template; }
    @Override public ValueNode rootValue() {
        LuaNode captured = frameRoot.get();
        LuaNode selected = captured == null ? root : captured;
        if (selected == null) throw new IllegalStateException("Ref 已清理");
        return selected;
    }
    @Override public boolean isClosing() { return closing; }
    @Override public boolean isClosed() { return closed; }

    @Override public Snapshot snapshot() {
        return library.boundary(() -> {
            if (closed) throw new IllegalStateException("Ref 已清理");
            return new LuaSnapshots.Ref(key, root.snapshot(), closing);
        });
    }

    @Override public Frame call(String function, DataValue... args) { return call(rootValue(), function, args); }

    @Override public Frame call(ValueNode target, String function, DataValue... args) {
        if (!(target instanceof LuaNode node) || node.owner != this) throw new IllegalArgumentException("目标不属于本 Ref");
        var request = new LuaSnapshots.Call(UUID.randomUUID(), key, page.path, node.path, function, List.of(args));
        Frame fast = library.read(() -> {
            library.checkOpen();
            ensureOpen();
            if (page.needsUpdate() || !root.codeStamp().same(page.current.version().stamp())) return null;
            problem = page.error;
            if (root.find(node.path) != node) throw new IllegalArgumentException("调用目标已失效");
            synchronized (this) { return library.kernel().executor().submit(node, request); }
        });
        if (fast != null) return fast;
        return library.boundary(() -> {
            ensureOpen();
            if (root.find(node.path) != node) throw new IllegalArgumentException("调用目标已失效");
            checkUpdate();
            LuaNode current = root.find(node.path);
            if (current == null || node.fields != current.fields) throw new IllegalArgumentException("调用目标已被替换");
            return library.kernel().executor().submit(current, request);
        });
    }

    boolean validReplayTarget(Invocation call) {
        LuaNode node = root.find(call.aliases());
        return node != null && node.restored;
    }

    void replay(Invocation call) {
        if (!validReplayTarget(call)) throw new IllegalArgumentException("重跑目标的导入路径已变化");
        // 重跑在库写锁内完成。关闭中的 Ref 仅允许重新接收原先已接受的请求。
        replaying = call;
        try { library.kernel().executor().submit(root.find(call.aliases()), call); }
        finally { replaying = null; }
    }

    private void ensureOpen() {
        if (closing) throw new IllegalStateException("Ref 已关闭");
    }

    /** 在同一个发布边界内校验版本、捕获资源并登记原始请求。 */
    public <T> T capture(ValueNode target, Invocation call, BiFunction<LuaImage, LuaNode, T> factory) {
        return library.read(() -> {
            library.checkOpen();
            if (call != replaying) ensureOpen();
            if (!key.equals(call.refKey()) || !page.path.equals(call.rootPath()) || root.find(call.aliases()) != target) {
                throw new IllegalArgumentException("调用与目标节点不匹配");
            }
            LuaImage image = page.current;
            if (!root.codeStamp().same(image.version().stamp())) throw new IllegalStateException("Ref 尚未迁移");
            for (String alias : call.aliases()) image = image.imports().get(alias);
            if (!image.version().functions().contains(call.function())) throw new IllegalArgumentException("函数不存在 " + call.function());
            T binding = factory.apply(page.current, root);
            synchronized (this) {
                library.register(this, call);
                active++;
            }
            return binding;
        });
    }

    public void enter(LuaNode captured) {
        library.gate.readLock().lock();
        frameRoot.set(captured);
    }

    boolean owns(LuaNode node) {
        LuaNode tree = frameRoot.get();
        if (tree == null && library.gate.isWriteLockedByCurrentThread()) tree = root;
        return tree != null && tree.find(node.path) == node;
    }

    public void leave() {
        frameRoot.remove();
        library.gate.readLock().unlock();
    }

    public void finish(Invocation call) {
        boolean done = library.read(() -> {
            if (!closing) {
                synchronized (this) { library.completed(this, call); }
                return true;
            }
            return false;
        });
        if (!done) {
            library.lock();
            try { library.completed(this, call); } finally { library.gate.writeLock().unlock(); }
        }
    }

    @Override public LuaCodeLibrary.UpdateResult checkUpdate() {
        return library.boundary(() -> {
            ensureOpen();
            var status = page.checkUpdate();
            problem = page.error;
            if (root.codeStamp().same(page.current.version().stamp())) return status;
            try {
                var next = new LuaNode(this, page.current, List.of(), root, null, new int[1]);
                if ((active > 0 || library.waitingFor(key)) && !library.compatible(key, root, next)) {
                    throw new IllegalStateException("尚有调用使用已删除或改指的导入分支，待调用结束后再迁移");
                }
                root.migrate(next);
                root = next;
                changed.run();
                return LuaCodeLibrary.UpdateResult.UPDATED;
            } catch (RuntimeException failure) {
                problem = failure;
                return LuaCodeLibrary.UpdateResult.FAILED;
            }
        });
    }

    @Override public Optional<Throwable> updateError() { return Optional.ofNullable(problem); }

    void retire() {
        if (closing) return;
        closing = true;
        library.retiring(this);
    }

    void dispose() {
        root.migrate(null);
        root = null;
        closed = true;
    }

    @Override public void close() {
        library.lock();
        try { retire(); } finally { library.gate.writeLock().unlock(); }
    }
}
