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
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import java.util.function.Supplier;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/** 文件网保留完整的页面依赖图，Lua 代码库只读取其中的脚本与 Lua 别名。 */
@Version("1.0.0")
@RegisterWebNodeFactory(suffix = "html", side = Side.CLIENT, importReader = HtmlImportReader.class)
public final class HtmlFileNodeFactory implements WebNodeFactory.WithImports<ParsedFile> {
    private final Supplier<? extends HtmlRegister> registry;

    public HtmlFileNodeFactory() {
        this(() -> DatabaseNetwork.ClientEvents.gui().get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow());
    }

    public HtmlFileNodeFactory(Supplier<? extends HtmlRegister> registry) { this.registry = registry; }

    private static final SimpleHtmlParser PARSER = new SimpleHtmlParser();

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
        if (!(data instanceof Snapshot snapshot)) throw new IllegalArgumentException("缺少已解析的 Lua");
        return HtmlImportReader.references(data, snapshot.script());
    }

    private static void checkStatic(ElementData element) throws IOException {
        if (element.tag().equals("lua") || element.attrs().keySet().stream().anyMatch(key -> key.startsWith("on")))
            throw new IOException("预览禁止事件或脚本");
        for (var child : element.children()) if (child instanceof ElementData e) checkStatic(e);
    }

    /** 在文件发布前解析内联样式，语法错误时保留旧文件和旧样式。 */
    public static CssRuleList css(ParsedFile file) {
        if (file instanceof Snapshot snapshot) return snapshot.styles();
        return CssFileNodeFactory.styles(file.path(), file.styleSource());
    }

    /** 合并页面级 Lua 导入和脚本内的导入，保留去掉 import 后的原文行号，尚未注入事件。 */
    public static Source lua(ParsedFile file) throws IOException {
        if (file instanceof Snapshot snapshot) return snapshot.script();
        return HtmlImportReader.lua(file);
    }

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
