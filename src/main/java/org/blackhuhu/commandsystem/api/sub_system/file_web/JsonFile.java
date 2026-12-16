package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.DataObject;

import java.util.Map;

/**
 * 后端主动交给文件网的 JSON 只读快照。直接读取的 JSON 不使用本协议。由同端唯一的 json 后缀
 * {@link WebNodeFactory.WithImports} 解析。GUI、科技树等模块共用节点，各自解释正文。
 * 根目录的 build.json 由文件系统读取，不作为此类业务节点或可导入的配置来源。
 *
 * <p>文件为 JSON 对象。顶层 import 可省略，提供时必须为对象，按原始字段名解析。
 * 空白别名、空白路径、错误类型和重复字段均使本次解析失败。不得扫描其他字段寻找路径。
 * 同一引用允许有多个别名，文件网只展开一次。
 */
public interface JsonFile {
    /** 去掉顶层 import 的只读对象，保留业务字段名、嵌套结构和顺序。 */
    DataObject data();

    /**
     * 别名到原始引用的有序只读映射。按声明顺序将值交给文件网。
     * 以该值查 {@link ImportWebNode.Snapshot#children()}，得到经过权限检查的直接子节点。
     * 别名只在当前文件内生效，区分大小写，不能作为文件路径或全局入口键解析。
     */
    Map<String, String> imports();
}
