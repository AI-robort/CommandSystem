package org.blackhuhu.commandsystem.api.backend.command;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.util.Optional;

/**
 * 指令帧的只读调用信息。宿主在权限检查前固定来源、入口和参数。
 * 只在本次处理期间使用，不能交给异步任务、写入数据库或发往客户端。
 */
public interface CommandContext {
    /** 原始指令文本，仅供本次处理和诊断。权限判断使用匹配结果与已校验的参数。 */
    String input();

    /** 执行端胜出模块的 {@link BackendMethod#key()}。 */
    String moduleKey();

    /** 实际匹配的完整 {@link Command#template()}。 */
    String template();

    /** 宿主核验指令入口使用的原始来源。申请数据句柄使用 {@link CommandFrame#identity()}。 */
    CommandSource source();

    /** 服务端帧所属的服务器。客户端本地帧为空。 */
    Optional<MinecraftServer> server();

    /** 通过原连接在本次执行时确定的在线玩家。虚拟玩家和系统返回空。 */
    Optional<ServerPlayer> player();

    /** 按指令模板绑定的只读业务参数。句柄申请和桥调用各自接收独立的业务数据。 */
    DataObject arguments();

    /** 声明了 {@link DirtyMarkTransfer} 的监听指令及其后代只能调用允许安全重放的桥。 */
    boolean readOnly();
}
