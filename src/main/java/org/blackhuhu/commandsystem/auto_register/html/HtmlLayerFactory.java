package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.sub_system.file_web.*;
import org.blackhuhu.commandsystem.api.sub_system.html.*;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.HtmlModule;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.HtmlPageImpl;

@Version("1.0.0")
@RegisterRenderLayer(key = HtmlRegistry.KEY, order = 300)
public final class HtmlLayerFactory implements HtmlPage.Factory {
    @Override public HtmlPage create(RenderContext context, DataObject data) {
        var database = DatabaseNetwork.client();
        var gui = DatabaseNetwork.ClientEvents.gui();
        var module = (HtmlModule) gui.get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow();
        var store = database.get(HtmlRegistry.KEY, RenderLayerStore.class).orElseThrow();
        FileWebReader web = null;
        String path;
        DataObject initial;
        if (context instanceof RenderContext.Configured configured) {
            var compiled = configured.imported(data.getString("page"),
                    org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile.class);
            path = compiled.path();
            initial = configured.initial();
        } else {
            web = database.get(FileWeb.KEY, FileWebReader.class).orElseThrow();
            path = data.getString("html.path");
            if (path.indexOf(':') <= 0) throw new IllegalArgumentException("html.path 需要完整文件键 " + path);
            initial = data.get("html.data").isPresent() ? data.getObject("html.data") : data.without("html").without(GuiVM.KEYBINDINGS);
        }
        store.attach(context, initial);
        try {
            var page = new HtmlPageImpl(module, context, database, web, path, store);
            module.attach(context, page);
            return page;
        } catch (RuntimeException | Error failure) {
            store.detach(context);
            throw failure;
        }
    }
}
