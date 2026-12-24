package org.blackhuhu.commandsystem.api.subsystem.html.scope;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 一次作用域更新的读取入口。相同模板在不同页面、导入位置或循环项中各有自己的上下文。
 * 只有当前展开任务可以使用该入口，异步任务结束后不能继续持有。
 */
public interface HtmlScope {
    /** {@return 声明本次展开内容的文件节点} */
    FileNode getNode();

    /** {@return 外层作用域，顶层返回空} */
    Optional<HtmlScope> getParent();

    /**
     * 按键读取可见值，近处的局部变量和显式参数遮蔽外层同名值。
     * 框架记录读取依赖，脚本字段沿用所属 {@link luaRef} 的脏通知。
     * 依赖变化只安排重新求值，不能同步改动正在绘制的页面。
     *
     * @param key 要读取的变量名
     * @return 该变量的异步结果，未定义时为空
     */
    CompletionStage<Optional<ValueContainer>> get(String key);
}
