package org.blackhuhu.commandsystem.auto_register.file_web;

import org.blackhuhu.commandsystem.subsystem.gui_vm.html.file.SimpleHtmlParser;

import org.blackhuhu.commandsystem.api.sub_system.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail.Source;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ContentNode;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ElementData;
import org.blackhuhu.commandsystem.api.sub_system.html.file.FileFeatures;
import org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlImport;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ParsedFile;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import java.util.function.Supplier;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 文件网保留完整的页面依赖图，Lua 代码库只读取其中的脚本与 Lua 别名。 */
@Version("1.0.0")
@RegisterWebNodeFactory(suffix = "html", side = Side.CLIENT)
public final class HtmlFileNodeFactory implements WebNodeFactory.WithImports<ParsedFile> {
    private final Supplier<? extends HtmlRegister> registry;

    public HtmlFileNodeFactory() {
        this(() -> DatabaseNetwork.ClientEvents.gui().get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow());
    }

    public HtmlFileNodeFactory(Supplier<? extends HtmlRegister> registry) { this.registry = registry; }

    private static final SimpleHtmlParser PARSER = new SimpleHtmlParser();
    private static final LuaFileNodeFactory LUA = new LuaFileNodeFactory();

    @Override
    public Class<ParsedFile> type() {
        return ParsedFile.class;
    }

    @Override
    public ParsedFile parse(String path, byte[] bytes) throws IOException {
        try {
            String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            ParsedFile file = PARSER.parse(registry.get(), path, source);
            if (path.startsWith("controlPackPreview:")) {
                if (!file.luaSource().isBlank() || file.importDeclarations().stream().anyMatch(i -> i.kind() == HtmlImport.Kind.LUA))
                    throw new IOException("预览禁止脚本");
                checkStatic(file.template());
            }
            CssRuleList styles = css(file);
            Source script = lua(file);
            return new Snapshot(file, styles, script);
        } catch (CharacterCodingException failure) {
            throw new IOException(path + " 不是有效的 UTF-8 HTML 文件", failure);
        } catch (IllegalArgumentException failure) {
            throw new IOException(path + ": " + failure.getMessage(), failure);
        }
    }

    @Override
    public List<String> imports(ParsedFile data) {
        Set<String> paths = new LinkedHashSet<>();
        for (HtmlImport entry : data.importDeclarations()) paths.add(entry.path());
        templateImports(data.template(), data.path(), paths);
        if (data instanceof Snapshot snapshot) paths.addAll(snapshot.script().imports().keySet());
        return List.copyOf(paths);
    }

    private static void checkStatic(ElementData element) throws IOException {
        if (element.tag().equals("lua") || element.attrs().keySet().stream().anyMatch(key -> key.startsWith("on")))
            throw new IOException("预览禁止事件或脚本");
        for (var child : element.children()) if (child instanceof ElementData e) checkStatic(e);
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

    /** 在文件发布前解析内联样式，语法错误时保留旧文件和旧样式。 */
    public static CssRuleList css(ParsedFile file) {
        if (file instanceof Snapshot snapshot) return snapshot.styles();
        return CssFileNodeFactory.styles(file.path(), file.styleSource());
    }

    /** 合并页面级 Lua 导入和脚本内的导入，保留去掉 import 后的原文行号，尚未注入事件。 */
    public static Source lua(ParsedFile file) throws IOException {
        if (file instanceof Snapshot snapshot) return snapshot.script();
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

    private record Snapshot(ParsedFile file, CssRuleList styles, Source script)
            implements ParsedFile {
        @Override public String path() { return file.path(); }
        @Override public FileFeatures features() { return file.features(); }
        @Override public List<HtmlImport> importDeclarations() { return file.importDeclarations(); }
        @Override public Set<String> parameterKeys() { return file.parameterKeys(); }
        @Override public String styleSource() { return file.styleSource(); }
        @Override public String luaSource() { return file.luaSource(); }
        @Override public ElementData template() { return file.template(); }
        @Override public ElementData imports() { return file.imports(); }
    }
}
