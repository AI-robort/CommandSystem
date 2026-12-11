package org.blackhuhu.commandsystem.api.data_base_server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 服务端数据库负责保存和读取后端提交的数据。选择控制包、创建账户、生成初始数据表
 * 和切换绑定均由 Backend 负责。数据库不推断控制包与账户的对应关系。
 *
 * <p>注册项由本轮服务端共享，账户访问范围由宿主根据已验证的调用来源绑定。
 * 共享模块不得保存全局的当前玩家。跨线程调用保留原绑定，交付结果和提交写入时复核其有效性。
 * 业务参数不能指定或覆盖目标账户。通过 get 取得子模块也须遵循相同的隔离规则。
 */
public interface ServerDatabaseRegistry extends Module {
    /**
     * 读取本次调用绑定的账户数据快照。有效账户尚未写入数据表时返回空。
     * @throws SecurityException 没有有效账户绑定或无权读取
     */
    Optional<DataObject> accountTable();

    /**
     * 仅供获准的服务端后端方法存入或更新其目标账户的数据表。
     * 新建账户时由后端绑定新表的目标，不能沿用玩家切换前的账户。
     * 写入整份快照，失败保留原表。该入口不注册为数据获取方法，也不生成客户端桩。
     *
     * @param table 后端准备好的账户数据快照
     * @throws SecurityException 调用方无写权限或目标绑定已失效
     */
    void putAccountTable(DataObject table);

    /**
     * 按数据获取键定位入口，鉴权后通过所属模块的 {@link ModuleHandle#invoke} 调用。
     * 账户相关方法仅能访问当前账户，未绑定时拒绝调用。
     * 客户端请求只可命中 COMMON 入口。跨端返回前按账户过滤字段，修改另走 Backend 指令。
     *
     * @param key 公开的数据获取键
     * @param args 业务参数，宿主按需另行注入当前账户的数据快照
     * @return 授权范围内的数据快照。未知键、越权、绑定失效或执行失败时异常完成
     */
    CompletionStage<DataObject> read(String key, DataObject args);
}
