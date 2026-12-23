package org.blackhuhu.commandsystem.api.database.cache;

/**
 * 烘焙注册和提交共用的函数。存储可选择直接实现此接口，也可用 @Bake 登记独立入口。
 * 登记的入口检查静态成品，只有需要生成时才调用 port.submit(this::generate)。
 * 生成函数收到同一端口，成品统一写到 build.BAKE 定位的 cache 目录。
 * 各注册项独立检查，不重复调用已登记的子模块入口。
 */
@FunctionalInterface
public interface BakeFunction {
    void bake(BakePort port);
}
