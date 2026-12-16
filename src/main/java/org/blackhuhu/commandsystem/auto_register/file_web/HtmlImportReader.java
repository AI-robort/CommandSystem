package org.blackhuhu.commandsystem.auto_register.file_web;

import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.file.SimpleHtmlParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.blackhuhu.commandsystem.api.sub_system.html.file.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail.Source;
import java.util.*;

/** 只检查 HTML 声明和内嵌脚本的导入，不访问客户端注册表或实例化渲染层。 */
public final class HtmlImportReader implements WebNodeFactory.ImportReader {
    @Override public List<String> imports(String path, byte[] bytes) throws IOException {
        String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var file = new SimpleHtmlParser().parse(null, path, source);
        // 解析内联 Lua，确保语法与客户端的两种入口一致。
        return references(file, lua(file));
    }

    static List<String> references(ParsedFile data, Source lua) {
        Set<String> paths = new LinkedHashSet<>();
        for (HtmlImport entry : data.importDeclarations()) paths.add(entry.path());
        templateImports(data.template(), data.path(), paths);
        paths.addAll(lua.imports().keySet());
        return List.copyOf(paths);
    }

    private static void templateImports(ElementData node, String file, Set<String> paths) {
        if (node.tag().equals("import")) {
            String path = node.attrs().get("path");
            if (path == null || !path.toLowerCase(Locale.ROOT).endsWith(".html")) {
                throw new IllegalArgumentException(file + ": 模板内 import 必须指定 HTML 文件 path");
            }
            paths.add(path);
        }
        for (ContentNode child : node.children()) {
            if (child instanceof ElementData element) templateImports(element, file, paths);
        }
    }

    private static final LuaFileNodeFactory LUA = new LuaFileNodeFactory();

    static Source lua(ParsedFile file) throws IOException {
        Source inline = LUA.parse(file.path(), file.luaSource().getBytes(StandardCharsets.UTF_8));
        Map<String, String> imports = new LinkedHashMap<>();
        Map<String, String> aliases = new HashMap<>();
        for (HtmlImport entry : file.importDeclarations()) {
            if (entry.kind() == HtmlImport.Kind.LUA) imports.put(entry.path(), entry.alias());
            if (!entry.alias().isEmpty()) aliases.put(entry.alias(), entry.path());
        }
        for (var entry : inline.imports().entrySet()) {
            String oldPath = aliases.putIfAbsent(entry.getValue(), entry.getKey());
            String oldAlias = imports.putIfAbsent(entry.getKey(), entry.getValue());
            if ((oldPath != null && !oldPath.equals(entry.getKey()))
                    || (oldAlias != null && !oldAlias.equals(entry.getValue()))) {
                throw new IOException(file.path() + ": Lua import 与顶层声明冲突: " + entry);
            }
        }
        return new Script(inline.source(), Collections.unmodifiableMap(imports));
    }

    private record Script(String source, Map<String, String> imports) implements Source {}

}
