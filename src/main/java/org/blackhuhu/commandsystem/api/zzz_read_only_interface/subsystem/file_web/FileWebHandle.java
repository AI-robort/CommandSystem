package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.Optional;

/**
 * 一次建网成功后交付的本端只读入口。句柄持有从根文件可达的完整版本，
 * 查询只访问这份文件网，不打开新文件。需要新版本时通过数据库重新取得句柄。
 *
 * <p>路径以入口文件所在目录为基准，使用 {@code /} 分隔。路径无效、越出来源根目录
 * 或目标不在本次授权的文件网内时，按路径查询返回 {@link Optional#empty()}。
 * 授权失效后，访问句柄及其节点抛出 {@link IllegalStateException}。
 */
public interface FileWebHandle {
    /** 数据桥返回的 {@link DataObject} 用此键保存句柄的本地 Java 引用。 */
    String ROOT = "root";

    /** 返回本次入口文件的节点，即使文件没有导入其他文件也有根节点。 */
    FileWebImport root();

    /** 按逻辑路径取得节点，可继续查询它的直接引用和被引用关系。 */
    Optional<FileWebImport> node(String path);

    /** 直接取得目标文件的解析数据，内容与对应节点的 {@link FileWebImport#data()} 一致。 */
    Optional<DataObject> get(String path);
}
