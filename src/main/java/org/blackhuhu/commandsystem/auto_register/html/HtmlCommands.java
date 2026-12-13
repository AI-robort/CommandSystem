package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;

/** 只有调用源能选择界面，指令文本不接受 guiVmId。 */
@Version("1.0.0")
@BackendMethod(key = HtmlRegistry.KEY, side = Side.CLIENT)
public final class HtmlCommands implements Module {
    private RenderLayerStore store() {
        return DatabaseNetwork.client().get(HtmlRegistry.KEY, RenderLayerStore.class).orElseThrow();
    }

    @Command(template = "html data {fields}", side = Side.CLIENT)
    public DataObject submit(RenderContext context, DataObject args) {
        var data = args.getObject("fields");
        if (!store().submit(context, data)) throw new IllegalStateException("界面未装入 HTML 层");
        return data;
    }
    @Command(template = "html data", side = Side.CLIENT)
    public DataObject read(RenderContext context, DataObject args, DirtyMarkTransfer dirty) {
        return store().read(context, dirty).orElseThrow(() -> new IllegalStateException("界面未装入 HTML 层"));
    }

    @Override public void init(DataObject initial) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
