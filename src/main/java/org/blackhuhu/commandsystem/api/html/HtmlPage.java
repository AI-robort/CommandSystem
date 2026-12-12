package org.blackhuhu.commandsystem.api.html;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.html.tree.RenderRoot;
import java.util.Optional;

/**
 * 一个 GuiVM 的 HTML 层。由渲染入口按页面自己的节奏消费变更。
 * 提交数据或收到通知均不修改正在绘制的树。调用者不应在渲染回调内等待更新完成。
 */
public interface HtmlPage extends RenderLayer {
    /** 提交下一批的业务字段快照，多个生产者提交时采用最近一次完整快照。 */
    void submit(DataObject data);

    /** 监听数据或结构来源时分别传递对应标记，页面只在更新开始时置净。 */
    DirtyMarkTransfer dataDirty();
    DirtyMarkTransfer structureDirty();

    /** 首次成功更新前和关闭后为空。跨线程读取树的多个字段时须全程持有根读锁。 */
    Optional<RenderRoot> root();
    Optional<Throwable> lastError();
}
