package org.blackhuhu.commandsystem.api.sub_system.control_pack.preview;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;

/**
 * 一次详情请求取得的只读预览。通过 {@link ControlPackCatalog#openPreview(String)} 取得。
 * 仅绑定原连接、调用者及获准查看的目标包根，不依赖 {@link ControlPack#currentKey()}。
 * 未选包可预览，预览当前包也必须使用独立的 preview/ 权限、文件身份和监听。
 *
 * <p>后端在客户端为请求详情的页面持有本对象。指令回执提供包键、清单快照与逻辑预览根，
 * 不传递此对象、界面身份、物理路径或预览文件正文。切换详情或关闭页面时释放原预览。
 * 仅最新且仍属于原页面的请求可发布，迟到的预览须直接释放，不得替换或关闭新预览。
 *
 * <p>预览仅允许静态 HTML、CSS 和图片。所有依赖均限于同一包的 preview/。
 * 禁止 Lua 文件、内嵌脚本、组件事件代码和指令执行。首次加载和热更新都在编译或执行
 * 脚本前拒绝不安全内容，不为预览创建 LuaRef。选包页自身的操作仍由原页面负责。
 */
public interface ControlPackPreview extends AutoCloseable {
    /** 文件键形如 {@code controlPackPreview:resource:example:demo/description.html}。 */
    String KEY = "controlPackPreview";

    /** 包根下独立授权的预览目录，不能作为任何正式分区的入口或依赖。 */
    String ROOT = "preview";

    /** 本次获准查看的完整包键，保留来源及命名空间。 */
    String key();

    /**
     * 打开详情时 build.json 中 manifest 的快照，与同版本 {@link ControlPackCatalog.Entry#manifest()} 一致。
     * 不增加预览字段，不解析字段用途，也不因读取字段而加载文件。
     */
    DataObject manifest();

    /**
     * 将页面选定的规范相对路径转换为本次预览的完整文件键。没有默认入口或固定的清单字段。
     * 此操作不读取文件或检查存在性。实际持有入口时由 {@link #files()} 再次校验权限及文件类型。
     *
     * @param relativePath 相对于 preview/ 的路径，不能指定来源、包键或越出该根
     * @return 仅在本次授权视图可用的完整预览键
     * @throws IllegalArgumentException 路径非法
     * @throws IllegalStateException 预览已失效
     */
    String fileKey(String relativePath);

    /**
     * 仅接受本次预览键的文件网视图。取得视图不读取正文。实际展示时按需持有入口，
     * 经数据库异步读取、监听可达依赖，在客户端缓存和烘焙。完整文件键本身不授予读取权限。
     * 关闭、断连、切号、撤权或目标包根被替换后，旧视图及其在途读取均失效。
     */
    FileWebReader files();

    /**
     * 取消本次未完成的请求，释放本次持有的根和订阅。重复关闭无副作用。
     * 不能切换账号选包、置脏正式文件根、清除其他预览或释放运行中的 LuaRef。
     */
    @Override
    void close();
}
