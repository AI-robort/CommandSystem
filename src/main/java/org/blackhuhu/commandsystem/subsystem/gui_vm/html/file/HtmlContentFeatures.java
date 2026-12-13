package org.blackhuhu.commandsystem.subsystem.gui_vm.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.file.ContentFeature;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ContentNode;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ElementData;
import org.blackhuhu.commandsystem.api.sub_system.html.file.FileFeatures;
import org.blackhuhu.commandsystem.api.sub_system.html.file.HtmlImport;
import org.blackhuhu.commandsystem.api.sub_system.html.file.TextData;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 长度前缀区分文本、属性和树边界，节点与导入有序，属性和参数按名称排序。 */
final class HtmlContentFeatures {
    private HtmlContentFeatures() {}

    static FileFeatures of(List<HtmlImport> imports, String css, String lua, ElementData template, Set<String> keys) {
        StringBuilder declarations = new StringBuilder();
        for (var entry : imports) {
            token(declarations, entry.kind().name());
            token(declarations, entry.path());
            token(declarations, entry.alias());
        }
        StringBuilder tree = new StringBuilder();
        append(tree, template);
        return new FileFeatures(feature(declarations.toString()), feature(css), feature(lua),
                feature(tree.toString()), feature(keys.stream().sorted().collect(Collectors.joining("\n"))));
    }

    private static ContentFeature feature(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return new ContentFeature(source.length(), HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    private static void append(StringBuilder out, ContentNode node) {
        if (node instanceof TextData text) {
            token(out.append('T'), text.text());
        } else if (node instanceof ElementData element) {
            token(out.append('E'), element.tag());
            token(out, element.scopeId());
            out.append(element.scopeBoundary());
            element.watchExpressions().forEach((key, expression) -> {
                token(out, key);
                token(out, expression);
            });
            out.append('{').append(element.attrs().size()).append(':');
            element.attrs().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                token(out, entry.getKey());
                token(out, entry.getValue());
            });
            out.append("}[").append(element.children().size()).append(':');
            for (ContentNode child : element.children()) append(out, child);
            out.append(']');
        }
    }

    private static void token(StringBuilder out, String value) {
        out.append(value.length()).append(':').append(value);
    }
}
