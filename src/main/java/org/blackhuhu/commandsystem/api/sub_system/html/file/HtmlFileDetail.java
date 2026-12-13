package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * HtmlFileDetail —— 能提供 HTML 模板的文件节点能力接口。
 *
 * <p>读取方按模板键取作用域模板，不关心模板存在主模板、id 表还是 tag 位置表里。
 */
public interface HtmlFileDetail {

    /**
     * 按文件内模板键取本文件的模板。
     *
     * <p>文件内键：空串 = 主模板；{@code @id} = 显式模板；{@code tag:序号} = 位置模板。
     * 跨文件引用由文件网按 {@code ::} 分离文件路径和模板键，
     * 再在目标节点上调用本方法。
     *
     * @param key 文件内模板键
     * @return 对应模板；尚未编译或键不存在时返回 null
     */
    CompiledTree template(String key);

    /**
     * 本文件 HTML 模板树（结构）的版本戳，不为 null。
     *
     * <p>文件每次更新都重新解析，落到节点里则按分类检查值是否变化：只有模板表、模板键
     * 或结构实际变化并成功发布后才推进；同值重编、解析失败都保留旧戳。单个模板的内容
     * 版本另见 {@link CompiledTree#stamp()}。读取不编译、不推进戳；返回只读视图，
     * 只用来判"同一版吗"，不比较刻度大小。
     *
     * @return 模板树版本
     */
    Stamp treeStamp();
}
