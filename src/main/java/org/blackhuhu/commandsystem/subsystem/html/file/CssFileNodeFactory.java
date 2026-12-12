package org.blackhuhu.commandsystem.subsystem.html.file;

import org.blackhuhu.commandsystem.api.database.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssParser;
import org.blackhuhu.commandsystem.subsystem.html.css.SimpleCssRuleList;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/** 独立样式表是叶子节点。内联样式表也使用同一个无状态解析器。 */
@Version("1.0.0")
@RegisterWebNodeFactory(suffix = "css", side = Side.CLIENT)
public final class CssFileNodeFactory implements WebNodeFactory<CssRuleList> {
    private static final SimpleCssParser PARSER = new SimpleCssParser();

    @Override
    public Class<CssRuleList> type() {
        return CssRuleList.class;
    }

    @Override
    public CssRuleList parse(String path, byte[] bytes) throws IOException {
        try {
            String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return styles(path, source);
        } catch (CharacterCodingException failure) {
            throw new IOException(path + " 不是有效的 UTF-8 CSS 文件", failure);
        } catch (IllegalArgumentException failure) {
            throw new IOException(path + ": " + failure.getMessage(), failure);
        }
    }

    static CssRuleList styles(String path, String source) {
        return new SimpleCssRuleList(path, PARSER.parse(source));
    }
}
