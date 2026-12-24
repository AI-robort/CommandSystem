package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.subsystem.html.scope.HtmlScope;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.List;
import java.util.concurrent.CompletionStage;

/** {@link RegisterScope} 登记的共享工厂。条件、循环等作用域各自决定宿主内容的展开方式。 */
@FunctionalInterface
public interface ScopeMethod {
    /**
     * 为每个实际宿主创建独立绑定。
     *
     * @param node 声明该作用域的文件节点
     * @param expression 该作用域键对应的原始表达式
     * @return 本次宿主专有的绑定
     */
    Binding create(FileNode node, String expression);

    /** 同一宿主在兼容更新中复用绑定。页面间、两次循环展开间不得共享可变状态。 */
    interface Binding extends AutoCloseable {
        /**
         * 条件不成立返回空列表，成立返回一项，循环可返回多项。
         * 重复键或求值失败时保留上一版，禁止部分发布。关闭后才完成的结果由宿主丢弃。
         *
         * @param scope 本次更新的变量读取入口
         * @return 按显示顺序排列的展开项
         */
        CompletionStage<List<Row>> expand(HtmlScope scope);

        /** 宿主移除或页面关闭时注销本绑定的监听并释放私有资源，可重复调用。 */
        @Override void close();
    }

    /**
     * 重排按键复用实例，交付后页面取得该项的局部变量快照。
     *
     * @param key 在同一宿主下非空且互异的稳定键
     * @param locals 该项新增的局部变量，不跨项共享可修改的局部数据
     */
    record Row(String key, DataObject locals) {}
}
