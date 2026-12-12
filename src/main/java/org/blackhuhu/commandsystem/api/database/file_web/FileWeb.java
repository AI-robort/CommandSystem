package org.blackhuhu.commandsystem.api.database.file_web;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;

import java.io.IOException;
import java.util.Optional;

/**
 * 文件网是通过 {@code database.get(FileWeb.KEY, FileWeb.class)} 取得的本端数据库方法。
 * 实现类以 {@link RegisterDatabase} 登记在两端。同一服务端的所有账号入口共用一张静态文件网，
 * 同一文件只建一个节点、监听一次。客户端、内置服务端和不同服务器运行时彼此独立。
 * 单个账号入口的释放不能清空共享图。文件网不保存账号状态。
 *
 * <p>入口路径采用 {@code 注册键:内部键}，例如 {@code controlPack:pages/main.html}
 * 或 {@code command_system:pages/main.html}。读盘统一通过 {@link DatabaseRegistry#readFile}，
 * 由数据库按注册键选择来源。import 路径相对于引用文件解析，继承其来源和实际包根，
 * 不得切换来源或越出包根。以下方法不作为跨端文件读取入口。
 * 路径为空白或格式非法时抛出 {@link IllegalArgumentException}，越界时抛出 {@link SecurityException}。
 *
 * <p>按来源、实际包根和规范化路径确定文件身份。后台读取保留发起时的绑定，
 * 交付前复核账号和选包。旧绑定失效后不得交付旧结果，也不影响其他账号仍可访问的节点。
 */
public interface FileWeb extends Module {
    /** 数据库存储键。 */
    String KEY = "file_web";

    /** 只查已发布的节点，包含普通依赖。未命中时返回空，不读文件、不增加持有次数。 */
    Optional<WebNode<?>> getNode(String path);

    /**
     * 持有一次入口。首次访问按后缀解析文件并构建可达的依赖图，已有节点直接复用。
     * 同一实际文件并发首次访问共享一次成功构建。普通依赖也可以同时成为入口。
     * 每次成功调用都须用返回的节点配对调用 {@link #releaseRoot(WebNode)}。
     *
     * @throws IOException 文件或依赖读取、解析失败。保留旧图，不增加持有次数，不遗留新监听
     * @throws IllegalArgumentException 文件后缀没有登记对应的工厂
     */
    WebNode<?> retainRoot(String path) throws IOException;

    /**
     * 按工厂声明的快照数据类型持有入口。与无类型入口共用同一节点和持有计数。
     *
     * @throws IllegalArgumentException 工厂不存在或数据类型不匹配，不增加持有次数
     * @throws IOException 文件或依赖读取、解析失败
     */
    <T> WebNode<T> retainRoot(String path, Class<T> type) throws IOException;

    /**
     * 按节点身份归还一次持有，旧节点不能释放同路径的新节点。
     * 最后一次归还时撤销根身份并回收不可达节点。其他根仍能到达的依赖保持可用。
     */
    void releaseRoot(WebNode<?> root);

    /**
     * 从所有仍被持有的入口沿直接依赖标记可达节点，回收其余节点并注销文件监听。
     * 无根可达的循环引用也会回收。返回本次回收的节点数。
     */
    int collect();

    /** 一次性读取 UTF-8 原文，保留 import 声明。无需后缀工厂，不建图、不登记监听。 */
    String readText(String path) throws IOException;

    /** 一次性读取文件字节的独立副本。与 {@link #readText(String)} 使用相同的路径和大小限制。 */
    byte[] readBytes(String path) throws IOException;
}
