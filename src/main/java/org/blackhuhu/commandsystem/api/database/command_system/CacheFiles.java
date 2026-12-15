package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * {@link CommandSystemFiles} 下的私有缓存文件模块。只接收 {@link Cache} 已确定的成品标识与字节。
 * 不提供文件来源、业务查询或 import 入口。两种操作都由缓存的后台任务调用，
 * 不得回调通用缓存、烘焙或文件网。模块绑定本端当前存储范围，不能跨账号、存档或服务器复用。
 *
 * <p>标识由通用缓存依据稳定来源、依赖指纹、成品类型和格式版本计算，
 * 使用现有 SHA-256 小写十六进制摘要。拒绝非法标识，不接受调用方指定路径。
 * 文件层沿用现有成品校验和原子替换格式。调用者将读取失败视为未命中，
 * 写入失败不影响已完成的内存结果。
 */
@ApiStatus.Internal
public interface CacheFiles extends Module {
    /** 文件系统内的注册键，独立于数据库的通用缓存。 */
    String KEY = "cache";

    /**
     * 返回已校验的独立内容副本。缺失或校验失败时返回空。
     * @throws IOException 存储不可用
     */
    Optional<byte[]> read(String id) throws IOException;

    /**
     * 将内容写入临时文件，原子替换前检查绑定和当前版本。失效时放弃本次写入并清理临时文件。
     * @param current 由通用缓存提供的版本和授权复核，返回 false 时不得发布
     * @throws IOException 写入或替换失败
     */
    void write(String id, byte[] content, BooleanSupplier current) throws IOException;
}
