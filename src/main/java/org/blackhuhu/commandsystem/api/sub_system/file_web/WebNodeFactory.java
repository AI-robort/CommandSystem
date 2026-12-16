package org.blackhuhu.commandsystem.api.sub_system.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.io.IOException;
import java.util.List;

/**
 * 按后缀登记的节点工厂。工厂负责产生单个文件的候选数据，文件网负责读取、节点复用、
 * 依赖装配和监听生命周期。普通工厂产生 {@link WebNode} 叶子节点。
 * 工厂可由同端多个文件共用，不持有账号、运行中的脚本或某个文件的可变状态。
 *
 * @param <T> 节点快照中的数据类型
 */
public interface WebNodeFactory<T> {
    /** 用于 {@link FileWeb#retainRoot(String, Class, DirtyMarkTransfer)} 的类型校验，无需预读文件。 */
    Class<T> type();

    /**
     * 从数据库交付的本次文件快照生成候选数据。只在首次构建或文件戳不同时解析。
     * 解析期间不自行读取文件、置净标记或改变已发布的快照和文件图。
     *
     * @param path 本文件的规范化身份路径，用于定位解析错误
     * @param bytes 本次读取的文件内容
     * @return 非空的解析结果。快照对数组做防御性复制，其他对象和数组中的对象元素应由工厂
     *         提供不可变值。解析结果相等也不能代替文件戳比较
     * @throws IOException 文件内容无法解析
     */
    T parse(String path, byte[] bytes) throws IOException;

    /**
     * 仅提取一个文件中的直接 import，供服务端验证客户端依赖和生成公开文件清单。
     * 通过 {@link RegisterWebNodeFactory#importReader()} 与后缀工厂一同选版。
     * 实现类须能独立在专用服务端加载，具有可访问的无参构造器，不依赖渲染类、GuiVM 或 Lua 核心。
     * 不读其他文件，不执行脚本，不构建业务实例。与 {@link WithImports#imports} 共用导入语法。
     */
    @FunctionalInterface
    interface ImportReader {
        /**
         * @param path 当前文件的规范文件键，仅用于解析和定位错误
         * @param bytes 本次已核验的文件内容
         * @return 按声明顺序提取的原始直接引用，含内嵌脚本的导入，无依赖时为空列表
         * @throws IOException 文件格式错误或无法完整确定依赖，不能将解析失败当作空依赖
         */
        List<String> imports(String path, byte[] bytes) throws IOException;
    }

    /**
     * 支持 import 的工厂，产生 {@link ImportWebNode}。
     * 文件网按每次解析结果装配依赖，工厂无需再次读文件或自行创建子节点。
     */
    interface WithImports<T> extends WebNodeFactory<T> {
        /**
         * 从本次 {@link #parse} 的结果提取直接引用的原始路径（相对路径或带来源的完整键），按声明顺序返回。
         * 无引用时返回空列表。文件网对同一声明路径去重，保留首次出现的顺序。
         */
        List<String> imports(T data);
    }
}
