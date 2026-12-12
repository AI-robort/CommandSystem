package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Set;

/**
 * 独立文件任务。按入口提交计划，在后台核对文件与其他成品的依赖，再烘焙到缓存。
 * 基础层只理解文件和成品键。自带输入解析、依赖跟踪和调度的模块可直接使用
 * {@link ResourceCacheStore}，无需兼任文件任务或声明第二套入口规则。
 */
public interface ResourceCacheType {
    /** 稳定的非空白类型名和正整数格式版本。格式版本与 Java 实现版本分别比较。 */
    record Definition(String type, int formatVersion) {}

    /**
     * 一份烘焙计划。集合在提交时复制，重复的任务键和直接、间接依赖环使相关任务失败。
     *
     * @param id 类型内唯一的非空白实例标识
     * @param entryFile 本次匹配的入口文件，自动计入输入
     * @param files 烘焙所需的其他本地文件，含可选文件
     * @param dependencies 本次烘焙需要的其他成品键，均须在源端可用
     */
    record Entry(String id, String entryFile, Set<String> files, Set<Key> dependencies) {}

    /** 仅在装配时取得类型声明，不访问文件或创建业务对象。 */
    Definition definition();

    /**
     * 为匹配的入口准备任务。入口、调用期间读取的文件及计划中声明的文件均参与复核。
     * 原计划与依赖均有效时，重启直接复用磁盘记录，无需再次提交。
     *
     * @param sourcePath 相对于配置根的规范入口，使用正斜线
     * @param sources 仅在本次提交期间有效的受限源文件读取口
     * @return 一份完整的任务计划
     * @throws IOException 入口无法解释或依赖非法
     */
    Entry submit(String sourcePath, SourceFiles sources) throws IOException;

    /**
     * 在源端工作线程生成一份完整成品。输入绑定本次计划，输出由缓存层限额、关闭及提交。
     * 失败时不替换上次成功版本，不允许把本次输入或输出交给其他线程继续使用。
     *
     * @param entry 已通过注册和依赖检查的任务
     * @param inputs 已固定的本次输入
     * @param output 缓存层持有的临时输出
     * @throws IOException 读取、校验或生成失败
     */
    void bake(Entry entry, Inputs inputs, OutputStream output) throws IOException;

    /** 拒绝绝对路径、越界链接和缓存目录。缺失文件也记录为依赖，打开的流由调用方关闭。 */
    @FunctionalInterface
    interface SourceFiles {
        InputStream open(String relativePath) throws IOException;
    }

    /** 仅允许打开本次入口及已登记的依赖，未声明的输入读取失败。返回的流均由调用方关闭。 */
    interface Inputs {
        InputStream openFile(String relativePath) throws IOException;
        InputStream openDependency(Key key) throws IOException;

        /** 与本次打开的依赖正文严格对应，包含格式、摘要和长度。 */
        ResourceCache.Artifact dependency(Key key) throws IOException;
    }

    /** 目标端后台解码结果。业务对象与字段快照都须非空且可安全跨线程共享。 */
    record Loaded<T>(T value, DataObject fields) {}

    /** 同端交付、重启命中和远端补传共用同一个读取器。 */
    @FunctionalInterface
    interface Reader<T> {
        /**
         * 在目标端工作线程解码已核对长度和摘要的完整成品，仍须检查业务格式及展开规模。
         * 成功后由宿主在目标端主线程一起发布对象和字段。旧任务和过期授权不得重新发布。
         *
         * @param key 实际发布键，由宿主确定来源范围
         * @param baked 宿主负责关闭的成品流
         * @return 已验证的只读对象及其字段
         * @throws IOException 成品内容非法或不兼容
         */
        Loaded<T> load(Key key, InputStream baked) throws IOException;
    }
}
