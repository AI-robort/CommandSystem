package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Reader;
import org.blackhuhu.commandsystem.util.Side;

import java.util.regex.Pattern;

/**
 * 数据库主表在本端装配的 cache 子注册表。一个逻辑运行时只装配一次，每个账号的
 * {@link ResourceCache} 入口共享相同成品。账号入口不提供注册和磁盘写入权限。
 *
 * <p>自动注册桥向 {@link RegisterResourceCaches.From} 和 {@link RegisterResourceCaches.To}
 * 传入限定方向的登记口。由其他注册表管理的烘焙方法，可在本端装配期直接使用
 * {@link #registerStore} 取得专用存储，沿用原方法的选版结果，无需再标注缓存注解。
 * 登记口在装配结束后失效。重名、无效版本或端不匹配时拒绝登记，禁止静默覆盖。
 */
public interface ResourceCacheRegistry {
    /** 发送端的文件任务登记口。 */
    @FunctionalInterface
    interface Sender {
        /**
         * 对配置根 config/command_system 下的文件相对路径做全串匹配。跳过整个 cache 目录，
         * 禁止将临时文件、索引或成品作为下一轮源文件。入口删除时撤回对应发布。
         * 同类型可分别登记本地交付与跨端交付，同一方向的类型不可重复。
         *
         * @param paths 以正斜线分隔的规范入口路径的匹配规则
         * @param task 提交计划并生成缓存正文的任务
         */
        void registerSender(Pattern paths, ResourceCacheType task);
    }

    /** 目标端的成品读取器登记口。 */
    @FunctionalInterface
    interface Receiver {
        /**
         * 同一目标端的每个类型只接收一个来源方向，按完整格式匹配读取器。
         * 未登记的格式不装载，不根据网络提供的类名构造对象。
         * 跨端只接受本连接已获准的成品，客户端上传的实例由接收端按真实连接隔离。
         *
         * @param definition 与源端约定的类型与格式
         * @param type 读取器产物的本地类型，发布前校验
         * @param reader 通过完整性校验后的装载入口
         * @param <T> 已装载的业务对象类型
         */
        <T> void registerReceiver(Definition definition, Class<T> type, Reader<T> reader);
    }

    /**
     * 已有烘焙系统的存储声明。来源模组和实现版本由注册桥提供，均为非空白字符串。
     * 方向明确指定 CLIENT 或 SERVER，同端取相同值。独立的输入规则可共用存储设施。
     */
    record StoreInfo(Definition definition, Side from, Side to, String provider, String implementationVersion) {}

    /**
     * 将私有成品类型登记在本端。源端用它提交烘焙结果，目标端用它保存已校验的接收结果。
     * 该入口不添加扫描规则、读取代理或全员广播。可见性与传输仍由原业务入口负责。
     *
     * @param info 本端胜出的类型、方向和生产者版本
     * @return 限定于此运行时和本声明的磁盘存储入口，登记时不访问磁盘
     * @throws IllegalArgumentException 声明无效、本端不参与该方向或登记冲突
     * @throws IllegalStateException 已冻结或关闭
     */
    ResourceCacheStore registerStore(StoreInfo info);

    /** 完成两端规则的本地校验，冻结本端声明，此后才可启动任务和使用存储。重复冻结无副作用。 */
    void freeze();
}
