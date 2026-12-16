package org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileRoot;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * 数据库为正式选包或一次详情预览建立的只读跨端入口。服务端固定已验证的连接、授权范围、
 * 目标包及根的身份。正式入口由 {@link ControlPack} 使用，预览入口仅由对应的
 * {@link ControlPackPreview} 使用。单机也走相同的授权流程。
 * 文件网仍经 {@link DatabaseRegistry#readFile} 和 {@link FileSource#bakeFile} 读取和烘焙。
 * 正式包使用 {@link FileRoot#files()} 枚举，详情只通过 {@link ControlPackPreview#files()} 访问。
 *
 * <p>所有路径均相对于本入口的固定根。调用方不能在文件请求中指定账号、包键、文件来源、
 * 物理根或逻辑端。服务端逐次校验路径和权限，交付前复核绑定及版本。只接受规范相对键，
 * 拒绝绝对路径、点段、空段、反斜杠、来源前缀、归档跳转和链接。正式包共用同一物理根，
 * {@code build.json} 原件和 {@code preview/} 不属于正式文件图。文件夹名称不授予分发权。
 * 正式包的枚举、版本、读取、监听及缓存复用均以服务端本次发布的 {@link Selected.BuildView#files()} 为界。
 * 两类入口即使包键和相对路径相同，文件身份、版本、缓存和订阅也必须隔离。
 *
 * <p>请求异步完成，不阻塞游戏线程。非法路径、越权、文件缺失、超时或过期均异常完成，
 * 不暴露服务端物理路径或私有文件的存在性。切号、断连、撤权或对应包根被替换使相关入口失效。
 * 换包使原正式入口失效，切回同名包也要重新建立。打开、切换或关闭详情只影响对应预览。
 * 迟到结果不能交付、恢复监听或写入新绑定的缓存。
 */
public interface ControlPackTransfer extends AutoCloseable {
    /**
     * 仅正式选包的客户端传输入口提供此能力。预览、选包列表和未绑定的请求不可取得。
     * 不开放包根文件的原文读取，禁止按路径、账号或调用者自报的端请求配置。
     */
    interface Selected extends ControlPackTransfer {
        /**
         * 同一次发布的公共入口、客户端入口和可下发的文件版本。三个集合均只读，
         * 空分区使用空对象。服务端以自己的配置、胜出声明和经核验的 import 建立清单。
         * 客户端不能补报路径或导入关系。服务端私有分区、预览和未获准文件不能进入本视图。
         *
         * @param revision 客户端公开内容版本，不使用总配置或私有分区的摘要。
         *                 仅服务端私有内容变化且授权未变时保持原值
         * @param commonBuild 本包已获准的 common_build 模块入口表
         * @param clientBuild 本包已获准的 client_build 模块入口表
         * @param files 包根相对路径到公开版本的映射，覆盖上述入口及可达的包内依赖。
         *              路径规范化、去重，按路径排序，不含外部共享来源或文件正文
         */
        record BuildView(UUID revision, DataObject commonBuild, DataObject clientBuild, Map<String, Version> files) {}

        /**
         * 复核绑定后异步取得本次公开视图。一次逻辑请求同步入口和文件版本，不携带正文。
         * 订阅覆盖入口、可达文件及版本变化。授权失效时置脏并停止交付。发布及确认时复核版本，
         * 迟到结果不能覆盖新映射。失败不保留本次独占的新订阅。
         *
         * @param dirty 本地弱监听标记，传 null 只读一次
         * @return 当前授权范围内的只读版本。未选包、撤权或失效时异常完成
         */
        CompletionStage<BuildView> build(DirtyMarkTransfer dirty);

        /** 只解除此标记对构建视图的订阅。最后一个标记离开或传输入口关闭时撤销远端监听。 */
        void unwatchBuild(DirtyMarkTransfer dirty);
    }

    /** 服务端在授权时确定范围，入口存活期间不可切换。 */
    enum Scope {
        /** 当前账号已选包的客户端及公共文件图，按账号、选包代次和发布版本复核。 */
        SELECTED,
        /** 仅限详情请求获准的目标包 preview/，不读取或替换账号选包。 */
        PREVIEW
    }

    /** 返回本入口的固定范围，文件请求不能自行传入或覆盖。 */
    Scope scope();

    /**
     * 一份已获准读取的公开文件版本。客户端据此维护本地文件身份和版本戳。
     *
     * @param fileId 本次绑定内的文件身份，原地修改保持不变，删除后重建须更换
     * @param revision 对应此文件本次版本的唯一标识，失效后不可复用，不能作为访问凭据
     * @param size 原文字节数，须符合数据库的传输限额
     * @param sha256 原文字节的 SHA-256 小写十六进制指纹，用于校验和复用本地缓存
     */
    record Version(UUID fileId, UUID revision, long size, String sha256) {}

    /**
     * 按需取得当前授权根内的文件名，不传正文或建立逐文件监听。正式包的结果与
     * {@link Selected.BuildView#files()} 同版键集一致。单文件读取无需先请求完整目录。
     * 预览只允许列出静态展示文件，不能参与选包列表扫描或正式包的自动预热。
     *
     * @return 省略根目录名、按规范相对路径排序且去重的只读快照
     */
    CompletionStage<List<String>> files();

    /**
     * 取得文件版本，同时按需登记监听。获取版本与订阅之间不得漏报变更。
     * 允许同一文件的多个本地标记共享远端订阅。原标记及其回调留在客户端，
     * 服务端持有自己的标记，通过数据库的订阅编号通知变更。缓存命中也要覆盖本次监听。
     * 版本查询失败不增加订阅。若随后正文读取、校验或烘焙失败或取消，客户端来源须撤销
     * 本次独占的新监听，不影响该标记已生效的关联或其他共享请求。
     *
     * @param path 当前根内的路径，例如正式包的 {@code ui/panel.json} 或预览的 {@code icon.png}
     * @param dirty 客户端弱引用的原标记，传 null 只核对版本
     * @return 已授权版本，不传输文件正文
     */
    CompletionStage<Version> describe(String path, DirtyMarkTransfer dirty);

    /**
     * 本地确需正文时才请求。服务端只交付仍与指定路径、绑定和版本相符的原文，
     * 客户端核对完整长度和指纹后才能发布。任何一项不符均丢弃本次结果。
     * 不发送烘焙器、成品、脚本实例或可执行的 Java 对象。
     *
     * @param path 与 {@link #describe} 相同的展示路径
     * @param revision 上次取得的 {@link Version#revision()}，不能用其他版本替代
     * @return 原始字节的独立副本
     */
    CompletionStage<byte[]> read(String path, UUID revision);

    /**
     * 只取消该路径与该标记的关联。最后一个本地监听解除或被回收时释放远端订阅。
     * 重复解除无副作用，迟到响应不得重新建立关联。
     */
    void unwatch(String path, DirtyMarkTransfer dirty);

    /** 释放本代全部订阅并终止在途请求。重复关闭无副作用，关闭后拒绝新请求。 */
    @Override
    void close();
}
