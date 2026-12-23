package org.blackhuhu.commandsystem.api.database.file;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.io.IOException;
import java.util.List;

/** 按后缀懒加载的公共解析方法。每次调用只处理一个文件，不自行加载依赖或持有账号。 */
public interface FileWebParser extends DataStorage {
    String ROOT = "file_web";

    /** 别名属于声明这条引用的父文件，同一个目标可以有多个别名。空串表示匿名引用。 */
    record Import(String path, String nickname) {}

    /**
     * 输入为本次读取的独立数据，可补充别名等解析字段。依次返回文件中声明的直接导入路径。
     * 没有导入时返回空列表。格式错误时抛出 IOException，本轮不发布文件网。
     */
    List<Import> parse(DataObject file) throws IOException;

    @Override default boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }
}
