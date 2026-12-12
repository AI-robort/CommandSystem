package org.blackhuhu.commandsystem.api.database.control_pack;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.io.IOException;
import java.util.List;

/**
 * 通过 {@link RegisterControlPackMethod} 登记一个内容键的业务快照烘焙方法。
 * 每个方法独立解释自己的包内入口，例如科技树可以从 tech_tree.json 开始收集引用。
 * 仅在请求该键或其他烘焙依赖它时才需要该内容，缺少可选模块的包仍能使用无关的内容。
 * 结果可在多个账号之间复用，禁止依赖玩家状态、世界时间、运行中的 Lua 或页面实例。
 * HTML、CSS 和 Lua 已有各自的文件工厂，沿用其类型和依赖图，不把它们编码进业务快照。
 * 需由服务端主动分发的建筑外观等静态资源由
 * {@link org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker} 生成。
 */
@FunctionalInterface
public interface ControlPackBaker {
    /**
     * 在工作线程解析并校验全部输入，返回一次完整的候选结果。允许不同任务并发调用。
     * 宿主记录实际读取的依赖，在发布前复核包来源、方法版本、文件内容、目录成员和依赖快照。
     * 输入已变化时丢弃过期候选。只有成功发布才通知订阅者，方法本身不修改缓存和监听。
     *
     * @param input 只在本次调用期间有效的包内读取入口，不得保留或交给异步任务
     * @param objects 本端已有的快照编解码器
     * @return 校验完成的非空、不可变数据
     * @throws IOException 必要输入缺失、读取失败或格式不合法
     */
    DataObject bake(Input input, DataObjectCodec objects) throws IOException;

    /**
     * 路径以本包 pack.json 所在目录为根，统一用正斜线。目录、ZIP 和内置资源遵守相同边界。
     * 拒绝绝对路径、跨包引用和越界链接。即使 ZIP 带外层目录，也不能访问包根以外的条目。
     * 文件读取沿用文件网的大小限制。所有访问均参与依赖跟踪，包括空目录和缺失的可选输入。
     */
    interface Input {
        /** 按包内相对路径排序，返回指定目录下全部文件的只读路径列表。目录不存在时返回空列表。 */
        List<String> files(String directory) throws IOException;

        /** 读取 UTF-8 文本。文件缺失时抛出 {@link java.io.FileNotFoundException}。 */
        String readText(String relativePath) throws IOException;

        /** 返回独立的字节副本。文件缺失时抛出 {@link java.io.FileNotFoundException}。 */
        byte[] readBytes(String relativePath) throws IOException;

        /**
         * 引用本端同一包的其他业务快照。例如只有使用资源配方的科技才需读取
         * {@code data("resources")}。依赖按实际访问记录，变更时使依赖它的结果也失效。
         * 依赖与调用方使用同一批输入，重烘焙失败时不能混用上次发布的旧依赖。
         * 宿主须在等待前识别直接和间接循环，不能阻塞工作线程等待自身队列中的任务。
         *
         * @param key {@link RegisterControlPackMethod#key()} 登记的内容键，不接受包键或路径
         * @return 已校验的不可变快照，不触发账号查询、跨端访问或监听登记
         * @throws IOException 未登记、循环依赖或所需快照烘焙失败
         */
        DataObject data(String key) throws IOException;
    }
}
