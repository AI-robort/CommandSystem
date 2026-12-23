package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.database.table.DataNode;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 逻辑服务端只从系统表读取这一份启动清单。运行帧管理方按账号登记和撤销所需的存储，
 * 清单在变更时立即向系统表节点提交，供下次启动使用，不触发即时加载。
 */
public interface StartupPlan extends DataStorage {
    String KEY = "commandsystem:startup";

    /** 一个账号下的完整存储路径。每层占一个元素，键本身允许包含斜杠。 */
    record Target(UUID account, List<String> path) {
        public Target {
            Objects.requireNonNull(account, "缺少账号 UUID");
            path = List.copyOf(path);
            if (path.isEmpty() || path.stream().anyMatch(String::isBlank))
                throw new IllegalArgumentException("恢复路径至少要有一个非空键");
        }
    }

    /** 重复登记同一账号、同一路径只恢复一次。 */
    boolean require(DataNode system, UUID account, String... path);

    /** 该账号已无任务需要此路径时撤销登记。 */
    boolean remove(DataNode system, UUID account, String... path);

    /** 入口初始化完成后，数据库一次性取得本轮要恢复的目标。 */
    List<Target> targets(DataNode system);
}
