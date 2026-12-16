package org.blackhuhu.commandsystem.subsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.backend.command.CommandWatch;
import org.blackhuhu.commandsystem.util.infrastructure.MarkPool;

import java.util.Set;
import java.util.concurrent.CompletionStage;

/** 回调只持有本次身份和层键快照，不引用界面、层实例或当前屏幕。 */
public class RenderContextImpl implements RenderContext, CommandWatch {
    private final int id;
    private final BackendRegistryImpl backend;
    private volatile Set<String> installed;

    RenderContextImpl(BackendRegistryImpl backend) {
        this.backend = backend;
        id = MarkPool.next(this);
    }

    RenderContextImpl(RenderContextImpl parent) {
        backend = parent.backend;
        id = parent.id;
    }

    /** 只允许已发布的同一界面上下文取得目标层。候选层使用隔离视图。 */
    public static RenderContext owner(RenderContext source, String key) {
        if (source instanceof ConfiguredVM.LayerContext scoped) return scoped.lookup(key);
        return source;
    }

    synchronized void open(Set<String> keys) {
        installed = Set.copyOf(keys);
    }

    void invalidate() {
        installed = null;
        backend.closeFromGui(this);
    }

    @Override public int guiVmId() { return id; }
    @Override public boolean isOpen() { return installed != null; }

    @Override
    public boolean hasLayer(String key) {
        if (key.isBlank()) throw new IllegalArgumentException("渲染层键不能为空");
        Set<String> layers = installed;
        return layers != null && layers.contains(key);
    }

    @Override
    public CompletionStage<DataObject> execute(String input) {
        return execute(input, null);
    }

    @Override
    public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
        if (RenderSystem.isOnRenderThread()) return backend.executeFromGui(this, input, dirty);
        // 与 open 互斥，确保后端生成拒绝回执时不会突然放行构造期间的异步请求。
        synchronized (this) {
            if (!isOpen()) return backend.executeFromGui(this, input, dirty);
        }
        // 排队期间界面也可能关闭，后端在实际分发时复核同一份上下文。
        return Minecraft.getInstance().submit(() -> backend.executeFromGui(this, input, dirty))
                .thenCompose(result -> result);
    }

    @Override public boolean registered(DirtyMarkTransfer dirty) { return backend.registered(dirty); }
    @Override public boolean invalidated(DirtyMarkTransfer dirty) { return backend.invalidated(dirty); }
    @Override public boolean watching(DirtyMarkTransfer dirty) { return backend.watching(dirty); }
    @Override public void unwatch(DirtyMarkTransfer dirty) { backend.unwatch(dirty); }
    @Override public void onClose(DirtyMarkTransfer dirty, Runnable callback) { backend.onClose(dirty, callback); }
}
