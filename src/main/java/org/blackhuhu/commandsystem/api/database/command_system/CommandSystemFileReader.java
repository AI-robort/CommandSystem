package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;

import java.io.IOException;

/**
 * {@link CommandSystemData} 的通用文件读取方法。宿主在数据库启动时为每个逻辑端装配一次，
 * 在账号和业务注册表就绪前即可读取源文件。文件网、控制包、缓存和存档在各自权限范围内
 * 共用同一套底层读取操作。读文件无需先为每个文件登记业务键。
 *
 * <p>{@link FileWeb} 原有的 readBytes、readText、首次建图、import 以及热重载均经这里读取。
 * 路径解析、节点身份、依赖、监听和解析工厂仍由文件网管理。Lua、HTML 和 CSS 无需更换
 * 文件格式、引用方式或执行周期。原始读取只取源文件本身，不返回同名的烘焙数据。
 * 缓存优先的规则由 {@link CommandSystemData#READ} 在读取业务快照时执行。
 *
 * <p>宿主内部的受限读取也由本方法统一提供。控制包保留选包、来源顺序、包根和同批 ZIP 视图。
 * 烘焙器复核原始输入时必须能观察到文件新增、变化和缺失，不能递归查询业务缓存。
 * 缓存索引、正文、临时文件和客户端 Lua 存档只由宿主按已绑定的存储范围打开，
 * 保留各自的限额、流式校验、锁和存档位置。公共文件名不能指定这些私有来源。
 * 目录枚举与文件状态检查沿用各来源的可见范围。文件监听、烘焙、写入和发布仍归原模块。
 *
 * <p>以下接口仅供本端 Java 方法同步使用，不导出为网络请求、脚本方法或数据获取键。
 * 不在文件图锁内等待异步业务读取。返回时由宿主关闭本次打开的流。运行时关闭后拒绝新读取。
 */
public interface CommandSystemFileReader {
    /**
     * 一次性读取原始字节，不建图、不增加持有次数、不创建缺失文件。对公共文件沿用
     * {@link FileWeb} 的路径和单文件限制，ZIP 按解压后的条目大小限制。每次返回独立副本。
     *
     * @param path 本端配置根内的文件、ZIP 条目或本端资源标识，沿用文件网的路径格式
     * @return 完整内容，允许空文件
     * @throws IllegalArgumentException 路径为空白或格式错误
     * @throws SecurityException 来源未授权、路径越界或指向私有存储
     * @throws IOException 文件缺失、超限或读取失败，不能用空字节代替失败
     * @throws IllegalStateException 运行时已关闭
     */
    byte[] readBytes(String path) throws IOException;

    /**
     * 按 {@link #readBytes(String)} 的规则读取并严格解码 UTF-8。保留 import 声明和原始换行。
     *
     * @param path 与字节读取相同的文件标识
     * @return 未经模板、脚本或业务解析的原文
     * @throws IOException 读取失败或内容不是合法 UTF-8
     */
    String readText(String path) throws IOException;
}
