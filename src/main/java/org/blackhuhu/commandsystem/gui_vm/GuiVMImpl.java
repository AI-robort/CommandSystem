package org.blackhuhu.commandsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.MailFrame;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 固定本次创建的层顺序。工厂收到的界面在全部层就绪之前不能分发帧。 */
final class GuiVMImpl implements GuiVM, AutoCloseable {
    private final UUID key = UUID.randomUUID();
    private final GuiRegistryImpl owner;
    final GuiInput input;
    private volatile boolean closed;
    private volatile List<Slot> layers;
    private final Map<String, ArrayDeque<Message>> mailbox = new HashMap<>();
    private Slot current;

    GuiVMImpl(GuiRegistryImpl owner, DataObject data) {
        this.owner = owner;
        input = data.get("gestures").map(v -> new GuiInput(this, v.toJava(DataObject.class))).orElse(null);
    }

    @Override public UUID getKey() { return key; }

    private boolean isOpen() { return !closed && owner.isOpen(); }

    private void requireOpen() {
        if (!isOpen()) throw new IllegalStateException("界面已关闭");
    }

    void attach(SequencedMap<String, RenderLayer> created) {
        requireOpen();
        if (layers != null) throw new IllegalStateException("界面已完成创建");
        layers = created.entrySet().stream().map(entry -> new Slot(entry.getKey(), entry.getValue())).toList();
    }

    /** 只查已完整装配的界面，未完成、已关闭及其他客户端生命周期的界面不可见。 */
    RenderLayer findLayer(GuiRegistryImpl registry, String key) {
        var attached = layers;
        if (owner != registry || attached == null || !isOpen()) return null;
        for (var slot : attached) if (slot.key.equals(key)) return slot.layer;
        return null;
    }

    private List<Slot> layers() {
        if (layers == null) throw new IllegalStateException("界面尚未完成创建");
        return layers;
    }

    @Override public void render(RenderFrame frame) {
        RenderSystem.assertOnRenderThread();
        Objects.requireNonNull(frame);
        if (isOpen() && input != null) input.advance(frame.getMouseX(), frame.getMouseY());
        dispatch(frame, 0, 0);
    }

    RenderLayer top() {
        var ordered = layers();
        return ordered.isEmpty() ? null : ordered.getLast().layer;
    }

    boolean valid() {
        if (!isOpen()) return false;
        for (var slot : layers())
            if (slot.layer instanceof BackgroundLayer layer && layer.isClosed()) return false;
        return true;
    }

    void updateHidden(int width, int height) {
        if (input != null) input.cancel();
        dispatch(null, width, height);
    }

    private void dispatch(RenderFrame frame, int width, int height) {
        RenderSystem.assertOnRenderThread();
        // Minecraft.stop() 在 tick 内发出关闭事件后，同一轮仍可能进入最后一次绘制。
        if (!isOpen()) return;
        if (current != null) throw new IllegalStateException("同一界面正在绘制");
        try {
            for (var slot : layers()) {
                current = slot;
                slot.expire();
                slot.deliver();
                slot.layer.receiveMail(slot);
                if (!isOpen()) break;
                if (frame != null) slot.layer.render(frame);
                else if (slot.layer instanceof BackgroundLayer layer) layer.updateHidden(width, height);
                if (!isOpen()) break;
            }
        } finally {
            current = null;
        }
    }

    @Override public void operate(OperationFrame frame) {
        if (!isOpen()) return;
        Objects.requireNonNull(frame);
        var target = top();
        if (target != null) target.operate(frame);
    }

    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        if (closed) return;
        if (input != null) input.close();
        closed = true;
        var attached = layers;
        layers = null;
        mailbox.clear();
        if (attached != null) {
            attached.forEach(Slot::discard);
            release(attached.stream().map(slot -> slot.layer).toList(), null);
        }
    }

    /** 正常关闭与创建回滚均先撤销来源，再逆序释放实现了 AutoCloseable 的层。 */
    static void release(List<RenderLayer> layers, IllegalStateException failure) {
        var problem = failure;
        for (var layer : layers.reversed()) {
            if (layer instanceof AutoCloseable resource) {
                try { resource.close(); }
                catch (Exception cleanup) {
                    if (problem == null) problem = new IllegalStateException("关闭界面渲染层失败", cleanup);
                    else problem.addSuppressed(cleanup);
                }
            }
        }
        if (failure == null && problem != null) throw problem;
    }

    private record Message(Slot sender, DataObject data) {}
    private record Pending(String key, DataObject data) {}

    /** 私有函数可比界面活得久。只弱引用发送层，不能由参数选择目标界面或发件人。 */
    private static LuaFunction senderFor(WeakReference<Slot> source) {
        return args -> {
            try {
                var slot = source.get();
                if (slot == null) throw new IllegalStateException("邮箱来源已失效");
                if (args.size() != 2) throw new IllegalArgumentException("邮件需要消息键和数据表");
                var key = args.get(0).toJava(String.class);
                var data = args.get(1).toJava(DataObject.class);
                if (key == null || key.isBlank() || data == null)
                    throw new IllegalArgumentException("无效的消息键或数据表");
                slot.enqueue(new Pending(key, data.copy()));
                return CompletableFuture.completedStage(List.of());
            } catch (RuntimeException invalid) {
                return CompletableFuture.failedStage(invalid);
            }
        };
    }

    /** 每层持有本界面邮箱的独立视图，发件人由当前绘制位置确定。 */
    private final class Slot implements MailFrame {
        private final String key;
        private final RenderLayer layer;
        private final Set<String> sent = new HashSet<>();
        private final LuaFunction sender = senderFor(new WeakReference<>(this));
        private ArrayDeque<Pending> pending;

        Slot(String key, RenderLayer layer) {
            this.key = key;
            this.layer = layer;
        }

        @Override public LuaFunction getSender() {
            requireCurrent();
            return sender;
        }

        private synchronized void enqueue(Pending message) {
            requireOpen();
            if (pending == null) pending = new ArrayDeque<>();
            pending.addLast(message);
        }

        private synchronized void discard() { pending = null; }

        /** 先清理上轮消息，再一次取走本批。绘制期间新入队的消息留到下一轮。 */
        void deliver() {
            ArrayDeque<Pending> batch;
            synchronized (this) {
                batch = pending;
                pending = null;
            }
            if (batch != null) for (var message : batch) post(message.key(), message.data());
        }

        /** 再次轮到本层时只清除自己上轮的剩余消息，保留其他层的同键消息。 */
        void expire() {
            if (sent.isEmpty()) return;
            for (var key : sent) {
                var queue = mailbox.get(key);
                if (queue == null) continue;
                queue.removeIf(message -> message.sender() == this);
                if (queue.isEmpty()) mailbox.remove(key);
            }
            sent.clear();
        }

        private void requireCurrent() {
            RenderSystem.assertOnRenderThread();
            requireOpen();
            if (current != this) throw new IllegalStateException("邮箱帧不属于当前渲染层");
        }

        @Override public void send(String key, DataObject data) {
            requireCurrent();
            post(Objects.requireNonNull(key), data.copy());
        }

        private void post(String key, DataObject data) {
            mailbox.computeIfAbsent(key, ignored -> new ArrayDeque<>()).addLast(new Message(this, data));
            sent.add(key);
        }

        @Override public Optional<DataObject> peek(String key) { return read(key, false); }
        @Override public Optional<DataObject> take(String key) { return read(key, true); }

        private Optional<DataObject> read(String key, boolean consume) {
            requireCurrent();
            var queue = mailbox.get(Objects.requireNonNull(key));
            if (queue == null || queue.getFirst().sender() == this) return Optional.empty();
            if (!consume) return Optional.of(queue.getFirst().data().copy());
            var message = queue.removeFirst();
            if (queue.isEmpty()) mailbox.remove(key);
            return Optional.of(message.data());
        }
    }
}
