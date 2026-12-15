package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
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
    private static final String PAGE = HtmlRegistry.KEY + ":page";

    @Command(template = "html data {fields}", side = Side.CLIENT)
    public DataObject submit(RenderContext context, DataObject args) {
        try (var page = DatabaseNetwork.client().open(PAGE, args.without("fields"))) {
            return page.call("submit", args.getObject("fields"));
        }
    }
    @Command(template = "html data", side = Side.CLIENT)
    public DataObject read(RenderContext context, DataObject args, DirtyMarkTransfer dirty) {
        var page = DatabaseNetwork.client().open(PAGE, args);
        // 监听时句柄由后端订阅持有，刷新或退订时统一释放。
        if (dirty != null) return page.call("data", args, dirty);
        try (page) { return page.call("data", args); }
    }

    @Override public void init(DataObject initial) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
