package org.blackhuhu.commandsystem.api.database.file;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;

/** 需要专属文件视图的解析器。文件版本只缓存静态声明，每次签发单独装配授权视图。 */
@ApiStatus.Internal
public interface FileWebDocumentParser extends FileWebParser {
    /** 声明解析结果实现 LuaFile，供签发时检查本端选中的解析器，无需提前加载实例。 */
    interface ScriptProvider extends FileWebDocumentParser {}

    Document parseDocument(DataObject file) throws IOException;

    @Override default List<Import> parse(DataObject file) throws IOException {
        return parseDocument(file).imports();
    }

    interface Document {
        List<Import> imports();

        /**
         * 只包装当前授权节点。所有节点包装完毕后才可查询引用，避免环和前向引用造成半成品。
         * resolve 只接受本文件声明过的直接导入原文，不提供额外读盘能力。
         */
        FileWebImport view(FileWebImport node, Function<String, FileWebImport> resolve);
    }
}
