package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 本端文件网。通过 {@code database.get(FileWeb.KEY, FileWebReader.class)} 取得。
 * 客户端和服务端各自维护文件图。同一运行时只有来源、实际包根、规范路径和有效文件身份
 * 相同的节点才可复用。调用方的访问权限和订阅按绑定隔离。
 *
 * <p>入口使用完整文件键，例如 {@code controlPack:pages/main.html}。相对引用继承声明文件的
 * 来源、包根和所在目录。普通入口的前缀来自文件来源的注册键，例如 {@code CustomGuiSetting:main.html}、
 * {@code shared:card.html}、{@code controlPack:包内路径}、{@code resource:模组ID:路径}
 * 和 {@code builtin:模组ID:路径}。缺失或未知的前缀不会从项目目录补全。
 * 资源引用保留各自的命名空间。普通资源服从资源包优先级，builtin 只读模组原件。
 * resource 和 builtin 使用已注册的后缀工厂，未注册后缀的资源提供 byte[] 叶节点。
 *
 * <p>{@code controlPack:} 的包内路径不含端或包键。客户端通过数据库读取服务端当前包
 * client_build 和 common_build 的公开文件。服务端业务只读 server_build 和 common_build。
 * 同一包内路径均以包根为界，相对 import 始终从声明文件的目录解析。公共依赖不得引入
 * 任一端的专属入口。未明确共享的文件同时出现在两端的依赖图时，拒绝发布该版本。
 * 文件夹名没有授权含义。不能经共享来源、缓存或直接文件键绕过本次文件图的可见范围。
 * 禁止使用 resource: 或 builtin: 直接访问 control_pack/packs/ 或旧的私有包目录。
 *
 * <p>后端通过 {@link org.blackhuhu.commandsystem.api.database.command_system.build_config.Build#read(String, String)}
 * 选择入口，需解析导入时才主动持有文件网根。普通文件直接读取不创建文件图。
 * 只有进入文件网的 JSON 使用 {@link JsonFile#imports()}。渲染层通过缓存取得成品，
 * 不能把依赖当作独立根再次授权。
 *
 * <p>只有 {@link ControlPackPreview#files()} 的受限视图支持
 * {@code controlPackPreview:<完整包键>/<预览相对路径>}。第一个斜杠前的完整包键须与
 * 本次预览一致，包键内的冒号不切换来源。普通入口、import 和预热均不能隐式打开详情。
 * 预览中的依赖只能使用同一 preview/ 内的相对路径，逐级拒绝跨根、跨包、越界及脚本引用。
 * HTML、CSS 和图片使用独立的预览权限，不能执行内嵌 Lua 或事件代码。
 * 获准的图片没有专用工厂时可读取为 byte[] 叶节点，其他未知文件类型直接拒绝。
 * 预览失效只解除本次持有的节点和监听，绝不切换正式包或替换其文件图。
 *
 * <p>引用权限只在文件网处理 import 时判断。宿主通过普通视图直接打开入口时没有引用方，
 * 无需检查其他文件能否导入该入口。读取入口后，从它声明的第一条 import 起逐条检查。
 * 每条引用先解析为规范目标键，再按入口、引用方和目标检查，获准后才能读取目标或复用节点。
 * 间接引用、缓存命中和热更新遵循同一规则。直接读取过某个文件不会授予其他文件引用它的权限。
 *
 * <p>正式控制包可导入的本地磁盘来源仅限 {@code shared:}、{@code common:} 和 {@code components:}。
 * 模组资源只允许 {@code control_pack/shared/} 目录，兼容原有的 {@code controlpacks/shared/}。
 * 这些独立来源仍按本端权限取得，不经控制包传输接口代读。远端页面和脚本只能使用
 * 客户端已授权的共享依赖和指令，导入本地组件不能扩大原有权限。
 * 正式包的实际根只能由账号选包决定。控制包及其公共依赖不得直接或间接引用
 * {@code CustomGuiSetting:}、本地缓存、展示副本或其他未开放的本地文件。
 * 任何一步都不允许越出所属目录或退回其他来源。所有文件内容及文件戳都只能通过
 * {@link DatabaseRegistry#readFile} 获取。文件网不直接读盘、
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
     * 例如宿主可以直接打开 {@code CustomGuiSetting:main.html}，控制包仍不能 import 该文件。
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
