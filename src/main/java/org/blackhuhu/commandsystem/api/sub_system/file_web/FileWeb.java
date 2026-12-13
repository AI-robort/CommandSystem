package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 本端文件网。通过 {@code database.get(FileWeb.KEY, FileWebReader.class)} 取得。
 * 客户端和服务端各自维护文件图。同一运行时只有来源、实际包根、规范路径和有效文件身份
 * 相同的节点才可复用。调用方的访问权限和订阅按绑定隔离。
 *
 * <p>入口使用完整文件键，例如 {@code controlPack:pages/main.html}。相对引用继承声明文件的
 * 来源、包根和所在目录。显式引用从对应根解析，支持 {@code command_system:路径}、
 * {@code controlPack:包内路径}、{@code resource:模组ID:路径} 和 {@code builtin:模组ID:路径}。
 * 资源引用保留各自的命名空间。普通资源服从资源包优先级，builtin 只读模组原件。
 * resource 和 builtin 使用已注册的后缀工厂，未注册后缀的资源提供 byte[] 叶节点。
 *
 * <p>控制包跨根只可导入配置中的 shared、common、components 目录及模组资源中的
 * controlpacks/shared 目录，后续间接引用也遵守这一边界。包的实际根只能由账号选包决定。
 * 任何一步都不允许越出所属目录或退回其他来源。所有文件内容及文件戳都只能通过
 * {@link DatabaseRegistry#readFile} 调用 {@link DataGetter.File} 获取。文件网不直接读盘、
 * 监听目录或在收到变更后自行重建。
 *
 * <p>每个独立刷新的根由调用方分配并强持有一个 {@link DirtyMarkTransfer}。
 * 同一根的不同调用方也可以各用自己的标记。以对象身份区分标记，禁止用同一个标记
 * 同时持有不同根。所有需要标记的操作均在读取或修改状态前拒绝 null。
 * 控制包切换时原包的入口和所有持有次数失效。调用方可以用同一标记重新持有新包的入口。
 * 迟到的读取或归还不能触及新包。
 */
public interface FileWeb extends Module {
    /** 数据库存储键。 */
    String KEY = "file_web";

    /** 只查当前绑定已发布的节点，不读取文件、不建立订阅，也不授予读取快照的权限。 */
    Optional<WebNode<?>> getNode(String path);

    /**
     * 首次持有根，按 {@link FileWebReader#read} 的规则读取并订阅完整依赖图。
     * 即使节点已经被别的根持有，也必须将本次标记传给每个可达文件。
     * 成功后增加一次该根与标记的持有计数。失败或取消时不增加持有，不遗留本轮新增的监听。
     *
     * @param path 完整入口键
     * @param dirty 此根独立持有的非空标记
     * @return 成功发布的根节点。读取、授权或构建失败时异常完成
     */
    CompletionStage<WebNode<?>> retainRoot(String path, DirtyMarkTransfer dirty);

    /**
     * 按后缀工厂的快照类型持有根，与无类型入口共享图和计数。类型不符时在读文件前拒绝。
     *
     * @param path 完整入口键
     * @param type 期望的快照数据类型
     * @param dirty 此根独立持有的非空标记
     * @param <T> 工厂的解析结果类型
     * @return 成功发布的类型化根节点
     */
    <T> CompletionStage<WebNode<T>> retainRoot(String path, Class<T> type, DirtyMarkTransfer dirty);

    /**
     * 按绑定、根节点身份和原标记归还一次持有。最后一次归还同时解除此标记的全部关联，
     * 不清除脏状态，也不影响其他根。过期配对无副作用，迟到的结果不能恢复监听。
     * 仅作为依赖仍被引用的节点可以继续存活。
     *
     * @param root 成功持有的根节点
     * @param dirty 对应的原标记
     */
    void releaseRoot(WebNode<?> root, DirtyMarkTransfer dirty);

    /** 回收从所有存活根都不可达的节点，包括无根的循环引用，返回回收数。 */
    int collect();
}
