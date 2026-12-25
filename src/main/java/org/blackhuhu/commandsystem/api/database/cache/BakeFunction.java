package org.blackhuhu.commandsystem.api.database.cache;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * 数据保存方法声明生成函数及其文件依赖，烘焙后端决定何时执行。
 * 只有 {@link #bake(BakePort)} 是抽象方法，可以直接提交 Lambda 或方法引用。
 * 后端在本端读取描述，负责依赖监听、成品检查及相同工作的合并。
 */
@FunctionalInterface
public interface BakeFunction {
    /**
     * 返回本次生成依赖的本端文件，包含原文件和额外依赖。
     * 空列表表示没有磁盘来源，例如直接使用已取得的动态快照。
     */
    default List<Path> getSources() { return List.of(); }

    /**
     * 返回直接位于 {@code build.BAKE} 或本端一级子目录 {@code client}、{@code server} 下的成品路径。
     * 未指定目标时，后端按本次文件描述解析。两者都没有目标时，每次提交都执行。
     */
    default Optional<Path> getTarget() { return Optional.empty(); }

    /**
     * 后端确认成品存在且依赖未变化后，在烘焙线程上调用的附加校验。
     * 返回 {@code false} 要求重新生成。默认只使用后端的检查结果。
     */
    default boolean isValid() { return true; }

    /** 在本端烘焙线程执行一次生成。返回前完成写入，失败时抛出异常。 */
    void bake(BakePort port);
}
