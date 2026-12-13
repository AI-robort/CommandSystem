package org.blackhuhu.commandsystem.api.sub_system.html.diff;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadForest;

import java.util.Optional;

/**
 * 本批更新的重载目标及实际读取的文件输入；重载森林保存工作元数据，文件仍由来源管理。
 * 通知接收阶段不复制来源数据，更新阶段通过对应 token.get() 取得当前成功产物并固定本批采用版本。
 * 不把执行中后来到达的通知混入本批目标，也不把完成时刻当作已消费的数据版本。
 */
public interface LoadRequest {

    /**
     * 本批的唯一候选入口。兼容更新使用 {@link RenderTreeBuffer.Pending#forkRoot()}，
     * 首次加载或入口不兼容时使用 {@link CompiledTree#newRoot}。两者都采用本批构建编号。
     */
    RenderRoot.Draft root();

    /** 本批从所属 GuiVM 的 HTML 层存储取得的业务快照，不在工作线程查询活动界面。 */
    DataObject data();

    /**
     * 首次加载以候选根为结构目标，增量更新按基准版本定位目标。
     * 仅视口等排布约束变化时允许为空，此时复用已发布数据，直接进入必要的整页排布。
     */
    Optional<ReloadForest.Batch> reloadBatch();

    /** 入口文件本批采用的编译产物，不为 null；编译失败不发布半成品。 */
    CompiledFile file();

    /**
     * 查询本批采用的指定文件产物，包括 import 目标，不为 null。
     * path 使用文件层的规范路径；不可用时抛出异常，由更新入口处理失败。
     * 查询不做文件 IO、重新编译或吸收本批中途到达的新版本，不改变文件模板归属。
     */
    CompiledFile file(String path);
}
