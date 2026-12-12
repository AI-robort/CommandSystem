package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;

import java.io.IOException;
import java.io.UncheckedIOException;

@Version("1.0.0")
@RegisterRenderLayer(key = HtmlRegistry.KEY, order = 300)
public final class HtmlLayerFactory implements RenderLayer.Factory {
    @Override public RenderLayer create(RenderContext context, DataObject data) {
        var database = DatabaseNetwork.client();
        var module = (HtmlModule) HtmlModule.registry();
        String path = data.getString("html.path");
        var initial = data.get("html.data").isPresent() ? data.getObject("html.data") : data.without("html");
        try {
            return module.open(context, database.get(FileWeb.KEY, FileWeb.class).orElseThrow(), path, initial,
                    () -> database.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow());
        } catch (IOException failure) {
            throw new UncheckedIOException("无法打开 HTML 页面 " + path, failure);
        }
    }
}
