package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 各后缀的文件节点接口继承此接口。解析器只需声明本文件的直接导入路径，
 * 文件网负责解析路径、复用节点并建立双向关系。
 *
 * <p>列表均为只读列表，没有对应项时返回空列表。父子关系只包含当前
 * {@link FileWebHandle} 可见的节点，同一目标只出现一次。引用可以成环。
 */
public interface FileWebImport {
    /** 本节点在当前文件网内的逻辑路径，可直接传给 {@link FileWebHandle#get(String)}。 */
    String path();

    /** 本文件解析结果的独立副本。后缀专属的本地对象只能暴露只读视图。 */
    DataObject data();

    /**
     * 按声明顺序返回直接导入的相对路径。每条路径从声明它的文件所在目录解析，
     * 保持原来源和包根。别名等格式专属信息由对应的文件类型保留。
     * 文件网在连接节点前即可读取此列表。
     */
    List<String> imports();

    /** 直接导入本文件的父节点，排除从其他未授权入口指向本文件的引用。 */
    List<FileWebImport> parents();

    /** 本文件直接导入的子节点，按目标首次被引用的顺序排列。带别名 */
    List< FileWebImport> children();

    Optional<FileWebImport>  getNickname(String name);
}
