package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;

/** 在 Lua 帧边界取一次值快照。排布与绘制都不占用 Lua 库的执行锁。 */
final class HtmlScripts {
    private HtmlScripts() {}

    static DataObject snapshot(HtmlPageImpl page, SimpleRenderRoot root, DataObject input, boolean fileChanged) {
        var doc = root.document;
        if (!doc.scripted()) {
            root.releaseScript();
            return input;
        }
        if (!(page.library.get() instanceof LuaCodeLibraryImpl library)) {
            throw new IllegalStateException("HTML 页面需要已装配的客户端 Lua 库");
        }
        if (!root.ownsScript || !root.script.rootInstance().page().path().equals(doc.file().path())) {
            root.releaseScript();
            try {
                root.script = library.instantiateGui(doc.file().path(), page.context);
                root.ownsScript = true;
                root.parameters = Map.of();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        var ref = root.script;
        if (fileChanged && ref.checkUpdate() == LuaCodeLibrary.UpdateResult.FAILED) {
            throw new IllegalStateException("更新页面脚本失败 " + doc.file().path(), ref.updateError().orElse(null));
        }
        return library.boundary(() -> {
            var node = ref.rootValue();
            var keys = node.instance().version().valueKeys();
            var parameters = new HashMap<String, DataValue>();
            for (String key : doc.file().parameterKeys()) {
                if (!keys.contains(key)) throw new IllegalArgumentException("页面脚本没有声明参数 " + key);
                DataValue value = input.values().get(key);
                if (value != null) {
                    if (!value.equals(root.parameters.get(key))) node.write(key, value);
                    parameters.put(key, value);
                } else if (root.parameters.containsKey(key)) {
                    node.write(key, input.toBuilder().putNull(key).build().values().get(key));
                }
            }
            root.parameters = Map.copyOf(parameters);
            return fields(page, node, input);
        });
    }

    private static DataObject fields(HtmlPageImpl page, LuaRef.ValueNode node, DataObject input) {
        var builder = input.toBuilder();
        for (String key : node.instance().version().valueKeys()) {
            builder.set(key, node.read(key, page.dataDirty()));
        }
        node.children().forEach((alias, child) -> {
            var empty = input.toBuilder();
            input.values().keySet().forEach(empty::remove);
            builder.set(alias, fields(page, child, empty.build()));
        });
        return builder.build();
    }
}
