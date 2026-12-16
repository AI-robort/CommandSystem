package org.blackhuhu.commandsystem.subsystem.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.command.CommandDataFrame;
import org.blackhuhu.commandsystem.api.database.command.CommandFrameStore;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.*;

/** 一个后端一份暂存表。线程局部变量只用于同步调用期间路由已绑定的逻辑帧。 */
public final class BridgeFrames implements CommandFrameStore {
    private static final ThreadLocal<View> ACTIVE = new ThreadLocal<>();
    private final Map<CommandFrame, View> views = new ConcurrentHashMap<>();
    private final ProducerStamp stamp = new ProducerStamp();

    private record Version(long value) implements Stamp {
        public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    @Override public Stamp committedStamp() { return new Version(stamp.value()); }

    @Override public View open(CommandFrame frame) {
        View parent = frame.parentId().isPresent() ? ACTIVE.get() : null;
        if (frame.parentId().isPresent() && (parent == null || !frame.parentId().get().equals(parent.frame.id())
                || views.get(parent.frame) != parent)) throw new IllegalStateException("子帧不属于当前调用");
        var view = new View(frame, parent);
        if (views.putIfAbsent(frame, view) != null) throw new IllegalStateException("重复开帧");
        return view;
    }

    public static View current(DatabaseRegistryImpl database) {
        View view = ACTIVE.get();
        if (view == null) throw new IllegalStateException("缺少当前指令帧");
        view.check();
        if (view.database != database) throw new SecurityException("数据库不属于本次调用");
        return view;
    }

    public static RenderContext gui(CommandFrame frame) {
        View view = ACTIVE.get();
        if (view == null || view.frame != frame || view.gui == null || !view.gui.isOpen())
            throw new SecurityException("缺少原始界面");
        return view.gui;
    }

    static View activeBridge() {
        View view = ACTIVE.get();
        if (view == null || !view.calling) throw new IllegalStateException("数据项仅在桥调用内可用");
        view.check();
        return view;
    }

    static View active() { return ACTIVE.get(); }

    private static final class Row {
        final DataObject original;
        final Stamp version;
        final DataObject base;
        DataObject next;

        Row(BridgeValue cell, Row previous) {
            original = previous == null ? cell.committed() : previous.original;
            version = previous == null ? original.stamp() : previous.version;
            base = previous == null ? DataObjectContents.readOnly(original) : previous.value();
        }
        DataObject value() { return next == null ? base : next; }
    }

    public static final class View implements CommandDataFrame {
        final CommandFrame frame;
        private final View parent;
        private final Map<BridgeValue, Row> rows = new LinkedHashMap<>();
        private final List<Runnable> checks = new ArrayList<>();
        private final List<Runnable> success = new ArrayList<>();
        private final List<Runnable> rollback = new ArrayList<>();
        private final List<DataHandle> opened = new ArrayList<>();

        public List<DataHandle> opened() { return List.copyOf(opened); }
        private DatabaseRegistryImpl database;
        RenderContext gui;
        BooleanSupplier live;
        Object owner;
        boolean calling;
        boolean watching;
        boolean sealed;
        boolean issuing;
        boolean targetDenied;
        boolean rejected;

        public boolean targetDenied() { return targetDenied; }
        public boolean rejected() { return rejected; }
        BoundHandle.Bindings builder;
        private Set<BridgeValue> siblingsRead;
        private Set<BridgeValue> siblingsWritten;

        private View(CommandFrame frame, View parent) {
            this.frame = frame;
            this.parent = parent;
        }

        public void bind(DatabaseRegistryImpl db, RenderContext gui, BooleanSupplier live, Object owner) {
            this.database = db;
            this.gui = gui;
            this.live = live;
            this.owner = owner;
        }

        public <T> T within(Supplier<T> action) {
            View previous = ACTIVE.get();
            ACTIVE.set(this);
            try { return action.get(); }
            finally {
                if (previous == null) ACTIVE.remove();
                else ACTIVE.set(previous);
            }
        }

        public void check() {
            if (issuing || rejected || sealed || ACTIVE.get() != this || frame.state() != CommandFrame.State.OPEN
                    || frame.failure().isPresent()) throw new IllegalStateException("非当前活动帧");
            if (!live.getAsBoolean()) throw new SecurityException("指令来源已失效");
        }

        @Override public DataHandle open(String key, DataObject request) {
            check();
            if (database == null) throw new SecurityException("没有绑定数据库");
            return database.open(key, request);
        }

        public DataHandle issue(DataObject request, BiFunction<CommandFrame, DataObject, DataHandle> factory,
                                BooleanSupplier valid) {
            check();
            if (issuing || calling) throw new IllegalStateException("桥和签发方法不能递归签发");
            DataHandle handle;
            try {
                handle = BoundHandle.create(this, DataObjectContents.readOnly(request), factory, valid);
            } catch (SecurityException denied) {
                targetDenied = true;
                throw denied;
            }
            opened.add(handle);
            rollback.add(handle::close);
            return handle;
        }

        public boolean issuingHere() { return issuing && ACTIVE.get() == this; }

        @Override public DataHandle.Builder handle() {
            if (ACTIVE.get() != this || builder == null || !issuing)
                throw new IllegalStateException("只能由当前签发方法建立句柄");
            return builder;
        }

        private final List<Consumer<View>> permissions = new ArrayList<>();

        void verify(Consumer<View> action) {
            permissions.add(action);
            checks.add(() -> action.accept(this));
        }

        /** 只移交成功分支的授权校验，不保留活动帧。 */
        public void onPublished(Consumer<List<Consumer<View>>> receiver) {
            if (permissions.isEmpty()) return;
            var snapshot = List.copyOf(permissions);
            success.add(() -> receiver.accept(snapshot));
        }

        void onFinish(Runnable activate, Runnable cancel) {
            success.add(activate);
            rollback.add(cancel);
        }

        private Row find(BridgeValue cell) {
            Row local = rows.get(cell);
            return local == null && parent != null ? parent.find(cell) : local;
        }

        DataObject read(BridgeValue value) {
            return rows.computeIfAbsent(value, cell -> new Row(cell, parent == null ? null : parent.find(cell))).value();
        }

        void stage(BridgeValue cell, DataObject value) {
            if (frame.readOnly() || watching) {
                rejected = true;
                throw new SecurityException("监听不能产生修改");
            }
            read(cell);
            rows.get(cell).next = value;
        }

        public void startBranches() {
            siblingsRead = new HashSet<>();
            siblingsWritten = new HashSet<>();
        }

        public void endBranches() {
            siblingsRead = null;
            siblingsWritten = null;
        }

        private void absorb(View child) {
            for (var item : child.rows.entrySet()) {
                var key = item.getKey();
                var row = item.getValue();
                if (siblingsRead != null) {
                    if (siblingsWritten.contains(key) || row.next != null && siblingsRead.contains(key))
                        throw new ConcurrentModificationException("并行子帧访问冲突");
                    siblingsRead.add(key);
                    if (row.next != null) siblingsWritten.add(key);
                }
                var previous = rows.putIfAbsent(key, row);
                if (previous != null && row.next != null) previous.next = row.next;
            }
            checks.addAll(child.checks);
            success.addAll(child.success);
            rollback.addAll(child.rollback);
            opened.addAll(child.opened);
        }

        public boolean hasWork() {
            return !rows.isEmpty() || !checks.isEmpty() || !rollback.isEmpty();
        }

        private void validate() {
            if (!live.getAsBoolean()) throw new SecurityException("原绑定已失效");
            checks.forEach(Runnable::run);
            rows.forEach((cell, row) -> {
                if (cell.committed() != row.original || !row.version.same(row.original.stamp()))
                    throw new ConcurrentModificationException("数据项版本冲突");
            });
        }

        private void cancel() {
            sealed = true;
            rollback.reversed().forEach(Runnable::run);
        }
    }

    private View owned(CommandFrame frame) {
        View view = views.get(frame);
        if (view == null || frame.failure().isPresent()) throw new IllegalStateException("帧已失效");
        return view;
    }

    @Override public void merge(CommandFrame parent, CommandFrame child) {
        var to = owned(parent);
        var from = owned(child);
        if (from.parent != to) throw new IllegalStateException("不是直接子调用");
        to.absorb(from);
        from.sealed = true;
        views.remove(child);
    }

    @Override public Stamp commit(CommandFrame frame) throws Exception {
        View view = owned(frame);
        if (view.parent != null) throw new IllegalStateException("子帧不能提交");
        view.sealed = true;
        try {
            view.validate();
        } catch (SecurityException | ConcurrentModificationException refused) {
            throw refused;
        } catch (RuntimeException invalid) {
            throw new SecurityException("目标已无法重新授权", invalid);
        }
        var attempted = new ArrayList<BridgeValue>();
        try {
            view.rows.forEach((cell, row) -> {
                if (row.next != null) {
                    attempted.add(cell);
                    cell.apply(row.next);
                }
            });
        } catch (RuntimeException | Error fault) {
            for (var cell : attempted.reversed()) {
                try { cell.apply(view.rows.get(cell).original); }
                catch (RuntimeException | Error failed) { fault.addSuppressed(failed); }
            }
            throw new Exception("数据发布失败", fault);
        }
        if (!attempted.isEmpty()) stamp.now();
        views.remove(frame);
        var result = committedStamp();
        for (var action : view.success) notifySafely(action);
        for (var cell : attempted) notifySafely(cell::notifyChange);
        return result;
    }

    private static void notifySafely(Runnable action) {
        try { action.run(); }
        catch (RuntimeException ex) {
            System.getLogger(BridgeFrames.class.getName()).log(System.Logger.Level.WARNING, "提交后通知失败", ex);
        }
    }

    @Override public void discard(CommandFrame frame) {
        var view = views.remove(frame);
        if (view != null) view.cancel();
    }
}
