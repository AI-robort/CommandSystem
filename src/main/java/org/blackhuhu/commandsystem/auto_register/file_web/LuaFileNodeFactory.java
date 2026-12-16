package org.blackhuhu.commandsystem.auto_register.file_web;

import org.blackhuhu.commandsystem.api.sub_system.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaLimits;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail.Source;
import org.blackhuhu.commandsystem.api.util.version.Version;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 只解析单个脚本。引用路径解析、依赖复用和热更新由文件网统一处理。 */
@Version("1.0.0")
@RegisterWebNodeFactory(suffix = "lua", importReader = LuaFileNodeFactory.class)
public final class LuaFileNodeFactory implements WebNodeFactory.WithImports<Source>, WebNodeFactory.ImportReader {
    @Override
    public Class<Source> type() {
        return Source.class;
    }

    @Override
    public Source parse(String path, byte[] bytes) throws IOException {
        if (bytes.length > LuaLimits.DEFAULT_EXECUTION.sourceLimitBytes()) {
            throw new IOException("Lua 源码超限 " + path);
        }
        try {
            String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return LuaImportParser.parse(source, path);
        } catch (CharacterCodingException failure) {
            throw new IOException(path + " 不是有效的 UTF-8 Lua 文件", failure);
        }
    }

    @Override public List<String> imports(String path, byte[] bytes) throws IOException {
        return imports(parse(path, bytes));
    }

    @Override
    public List<String> imports(Source data) {
        return List.copyOf(data.imports().keySet());
    }
}
