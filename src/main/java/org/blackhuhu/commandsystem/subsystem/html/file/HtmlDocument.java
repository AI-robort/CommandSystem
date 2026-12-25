package org.blackhuhu.commandsystem.subsystem.html.file;

import org.blackhuhu.commandsystem.api.database.file.FileWebDocumentParser;
import org.blackhuhu.commandsystem.api.database.file.FileWebParser.Import;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileRoot;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 同一文件版本可跨入口复用的静态声明。仅保存原始引用，不持有已签发的文件节点。 */
@ApiStatus.Internal
public record HtmlDocument(List<Import> imports, Map<String, String> aliases, List<Tag> roots,
                           List<Block> styles, List<Block> scripts, String functions,
                           EmbeddingFactory onLoad) implements FileWebDocumentParser.Document {
    public HtmlDocument {
        imports = List.copyOf(imports);
        aliases = Map.copyOf(aliases);
        roots = List.copyOf(roots);
        styles = List.copyOf(styles);
        scripts = List.copyOf(scripts);
    }

    /** 只有展开模板时才绑定实例。单独解析文件或申请 Lua Ref 都不执行加载函数。 */
    public static EmbeddingFactory loader(FileRoot file) {
        return file instanceof HtmlFileView html ? html.loader() : null;
    }

    /** 外部声明只保存路径和别名，内联块只保存源码和该段声明的直接依赖。 */
    public record Block(String path, String alias, String source, List<Import> imports) {
        public Block { imports = List.copyOf(imports); }
    }

    /** 同一份标签可展开多次。引用的子页面不属于 children，避免跨文件复制和递归展开。 */
    public record Tag(String name, String reference, Map<String, String> attributes, Map<String, String> bindings,
                      Map<String, String> values, Map<String, EmbeddingFactory> factories, List<Tag> children) {
        public Tag {
            attributes = snapshot(attributes);
            bindings = snapshot(bindings);
            values = values.equals(attributes) ? attributes : snapshot(values);
            children = List.copyOf(children);
        }

        private static Map<String, String> snapshot(Map<String, String> fields) {
            return fields.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }
    }

    @Override public FileWebImport view(FileWebImport node, Function<String, FileWebImport> resolve) {
        return new HtmlFileView(this, node, resolve);
    }
}
