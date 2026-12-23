package org.blackhuhu.commandsystem.api.subsystem.file_save;

/**
 * 默认文件构建入口。存储可选择直接实现此接口，也可用 @RegisterDefaultFile 登记独立入口。
 * 事件为本端每个注册入口单独提供写入头。只准备本模块的默认文件，不向子模块重复转发。
 * 与其他下属方法共用本端首次调用时初始化的对象，不依赖账号，不保留本轮写入头。
 */
@FunctionalInterface
public interface Config {
    void create(ConfigWriter writer);
}
